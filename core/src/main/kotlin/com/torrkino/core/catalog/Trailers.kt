package com.torrkino.core.catalog

import com.torrkino.core.net.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** Видео YouTube: id, название, длительность в секундах, канал. */
@Serializable
data class Trailer(val videoId: String, val title: String, val seconds: Int? = null, val channel: String? = null)

/** Где искать трейлеры. */
@Serializable
data class TrailersConfig(
    val enabled: Boolean = true,
    /** Страница результатов поиска YouTube ({q} — запрос); sp=EgIQAQ== — только видео. */
    val searchUrl: String = "https://www.youtube.com/results?search_query={q}&sp=EgIQAQ%253D%253D",
    /** Слова в запросе: «трейлер» по-русски и по-украински. */
    val wordRu: String = "трейлер",
    val wordUk: String = "трейлер українською",
)

@Serializable
private data class TrailerCacheEntry(val list: List<Trailer>, val fetchedAt: Long)

/**
 * Трейлер фильма на YouTube: поиск «название год трейлер» (по-украински — «… трейлер українською»,
 * если не нашлось — по-русски). Из результатов берутся настоящие трейлеры: короткие (до 6 минут),
 * с названием фильма и словом «трейлер»/«тизер»; обзоры, реакции и фанатские ролики — нет.
 * Найденное хранится 30 дней, «не найдено» — 3 дня.
 */
class TrailerFinder(
    private val http: OkHttpClient,
    private val config: () -> TrailersConfig,
    private val cacheDir: File?,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val file get() = cacheDir?.let { File(it, "trailers.json") }
    private val cache = ConcurrentHashMap<String, TrailerCacheEntry>()
    private val mutex = Mutex()

    @Volatile
    private var loaded = false

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val f = file ?: return
        runCatching { cache.putAll(CacheJson.decodeFromString(CacheSerializer, f.readText())) }
    }

    /**
     * Трейлеры фильма, лучшие — первыми. Пустой список — не нашлось; null — YouTube не ответил.
     */
    suspend fun find(title: String, originalTitle: String?, year: Int?, series: Boolean, uk: Boolean): List<Trailer>? = mutex.withLock {
        val cfg = config()
        if (!cfg.enabled) return@withLock emptyList()
        withContext(Dispatchers.IO) { ensureLoaded() }
        val key = listOf(title, originalTitle.orEmpty(), year?.toString().orEmpty(), if (series) "s" else "m", if (uk) "uk" else "ru")
            .joinToString("|").lowercase(Locale.ROOT)
        cache[key]?.let { e ->
            val ttl = if (e.list.isEmpty()) 3L * DAY else 30L * DAY
            if (now() - e.fetchedAt < ttl) return@withLock e.list
        }
        val names = listOfNotNull(title, originalTitle).filter { it.isNotBlank() }.distinct()
        val queries = buildQueries(cfg, title, originalTitle, year, series, uk)
        var answered = false
        var found: List<Trailer> = emptyList()
        for (q in queries) {
            val page = fetch(cfg, q) ?: continue
            answered = true
            found = rank(parseSearchResults(page), names, year, uk, series)
            if (found.isNotEmpty()) break
        }
        if (!answered) return@withLock null
        cache[key] = TrailerCacheEntry(found, now())
        save()
        found
    }

    /** Ролики по запросу без отбора (для проверки разбора); null — YouTube не ответил. */
    suspend fun searchVideos(query: String): List<Trailer>? = fetch(config(), query)?.let(::parseSearchResults)

    private suspend fun fetch(cfg: TrailersConfig, query: String): String? = withContext(Dispatchers.IO) {
        val url = cfg.searchUrl.replace("{q}", java.net.URLEncoder.encode(query, "UTF-8")).toHttpUrlOrNull() ?: return@withContext null
        val req = Request.Builder().url(url)
            // Без согласия на cookie YouTube в Европе показывает страницу согласия вместо результатов
            .header("Cookie", "CONSENT=YES+cb; SOCS=CAI")
            .header("Accept-Language", "ru-RU,ru;q=0.9,uk;q=0.8,en;q=0.6")
            .header("User-Agent", DESKTOP_UA)
            .get().build()
        try {
            http.newCall(req).await().use { r -> if (r.isSuccessful) r.body?.string() else null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun save() {
        val f = file ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                // Старые записи (больше 60 дней) не храним
                val t = now()
                cache.entries.removeIf { t - it.value.fetchedAt > 60L * DAY }
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(CacheJson.encodeToString(CacheSerializer, HashMap(cache)))
                if (!tmp.renameTo(f)) {
                    f.delete()
                    tmp.renameTo(f)
                }
            }
        }
    }

    companion object {
        private const val DAY = 24 * 3600_000L
        private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private val CacheJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        private val CacheSerializer = MapSerializer(String.serializer(), TrailerCacheEntry.serializer())
        private val LooseJson = Json { ignoreUnknownKeys = true; isLenient = true }

        /** Не трейлеры: обзоры, реакции, разборы, фанатские ролики, игры, нарезки. */
        private val BAD_WORDS = listOf(
            "обзор", "реакция", "reaction", "review", "разбор", "fan made", "fanmade", "фанатск", "концепт", "concept",
            "пародия", "parody", "краткий пересказ", "пересказ", "смешные моменты", "прохождение", "gameplay", "game trailer",
            "#shorts", "shorts", "все о фильме", "всё о фильме", "что показали", "теории", "explained", "breakdown", "огляд",
            "реакція", "фанатськ", "интервью", "інтерв", "interview", "behind the scenes", "за кадром", "фильм целиком",
            "весь фильм", "full movie", "фільм повністю", "честный трейлер", "чесний трейлер", "honest trailer",
            "пародія", "переозвуч", "смешная озвучка", "смішна озвучка",
        )
        private val TRAILER_WORDS = listOf("трейлер", "trailer", "тизер", "teaser", "тізер")
        /** Трейлеры на других языках (немецкий, испанский и т. п.) — ниже английского оригинала. */
        private val FOREIGN_WORDS = listOf(
            "german", "deutsch", "español", "espanol", "castellano", "latino", "subtitulado", "doblado", "français", "francais",
            "vf ", "vostfr", "italiano", "dublado", "legendado", "türkçe", "turkce", "hindi", "tamil", "telugu", "polski", "lektor",
            "napisy", "dubbing pl", "nederlands", "magyar", "český", "česky", "日本", "한국", "中文",
        )

        /** Запросы по порядку: по-украински — сначала украинский трейлер, затем русский; у сериала — слово «сериал». */
        fun buildQueries(cfg: TrailersConfig, title: String, originalTitle: String?, year: Int?, series: Boolean, uk: Boolean): List<String> {
            val y = year?.let { " $it" }.orEmpty()
            val ru = "$title$y${if (series) " сериал" else ""} ${cfg.wordRu}"
            // Если по-русски/по-украински ничего — трейлер на языке оригинала
            val en = originalTitle?.takeIf { it.isNotBlank() && !it.equals(title, true) }?.let { "$it$y trailer" }
            return if (uk) {
                listOfNotNull(
                    "$title$y${if (series) " серіал" else ""} ${cfg.wordUk}",
                    originalTitle?.takeIf { it.isNotBlank() && !it.equals(title, true) }?.let { "$it$y ${cfg.wordUk}" },
                    ru,
                    en,
                ).distinct()
            } else {
                listOfNotNull(ru, en)
            }
        }

        /** Видео из страницы результатов поиска YouTube (данные ytInitialData). */
        fun parseSearchResults(html: String): List<Trailer> {
            val start = html.indexOf("ytInitialData")
            if (start < 0) return emptyList()
            val brace = html.indexOf('{', start)
            val end = html.indexOf(";</script>", brace)
            if (brace < 0 || end < 0) return emptyList()
            val root = runCatching { LooseJson.parseToJsonElement(html.substring(brace, end)) }.getOrNull() ?: return emptyList()
            val out = ArrayList<Trailer>()
            fun walk(e: JsonElement, depth: Int) {
                if (depth > 40 || out.size >= 30) return
                when (e) {
                    is JsonObject -> {
                        val v = e["videoRenderer"] as? JsonObject
                        if (v != null) videoOf(v)?.let { out += it }
                        for ((k, child) in e) if (k != "videoRenderer") walk(child, depth + 1)
                    }
                    is JsonArray -> e.forEach { walk(it, depth + 1) }
                    else -> Unit
                }
            }
            walk(root, 0)
            return out.distinctBy { it.videoId }
        }

        private fun videoOf(v: JsonObject): Trailer? {
            val id = (v["videoId"] as? JsonPrimitive)?.content?.takeIf { Regex("""[\w-]{11}""").matches(it) } ?: return null
            val title = text(v["title"]) ?: return null
            // Без длительности — трансляция или премьера, ещё не начавшаяся
            val length = text(v["lengthText"])?.let(::parseDuration)
            val channel = text(v["ownerText"]) ?: text(v["longBylineText"])
            return Trailer(id, title, length, channel)
        }

        /** Текст YouTube: {"simpleText": "…"} или {"runs": [{"text": "…"}, …]}. */
        private fun text(e: JsonElement?): String? {
            val o = e as? JsonObject ?: return null
            (o["simpleText"] as? JsonPrimitive)?.content?.let { return it }
            val runs = o["runs"] as? JsonArray ?: return null
            return runs.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.content }.joinToString("").takeIf { it.isNotBlank() }
        }

        /** «2:31» → 151, «1:02:03» → 3723. */
        fun parseDuration(s: String): Int? {
            val parts = s.trim().split(':').map { it.toIntOrNull() ?: return null }
            if (parts.isEmpty() || parts.size > 3) return null
            return parts.fold(0) { acc, p -> acc * 60 + p }
        }

        private fun norm(s: String): String =
            s.lowercase(Locale.ROOT).replace('ё', 'е').replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

        private val YEAR = Regex("""(?<!\d)(19|20)\d{2}(?!\d)""")
        private val PART_WORDS = setOf("часть", "частина", "part", "chapter", "глава", "розділ")
        private val ORDINALS = mapOf(
            "1" to listOf("первая", "первый", "перша", "перший", "one", "first", "i"),
            "2" to listOf("вторая", "второй", "друга", "другий", "two", "second", "ii"),
            "3" to listOf("третья", "третий", "третя", "третій", "three", "third", "iii"),
            "4" to listOf("четвертая", "четвертый", "четверта", "четвертий", "four", "fourth", "iv"),
            "5" to listOf("пятая", "пятый", "пʼята", "пята", "five", "fifth", "v"),
        ).flatMap { (n, words) -> words.map { it to n } }.toMap()

        /** «дюна часть вторая» и «dune part two» → «дюна 2» и «dune 2», как в названиях роликов «Дюна 2». */
        internal fun sequel(s: String): String {
            val w = s.split(' ')
            val out = ArrayList<String>(w.size)
            var i = 0
            while (i < w.size) {
                val next = w.getOrNull(i + 1)
                val n = next?.let { ORDINALS[it] ?: it.takeIf { x -> x.isNotEmpty() && x.all(Char::isDigit) } }
                if (w[i] in PART_WORDS && n != null) {
                    out += n
                    i += 2
                } else {
                    out += w[i]
                    i++
                }
            }
            return out.joinToString(" ")
        }

        /**
         * Отбор и порядок: в названии ролика — название фильма и слово «трейлер»/«тизер», ролик короткий;
         * по-украински — выше украинский трейлер, по-русски — русский.
         */
        fun rank(videos: List<Trailer>, names: List<String>, year: Int?, uk: Boolean, series: Boolean = false): List<Trailer> {
            val wanted = names.map { sequel(norm(it)) }.filter { it.length >= 2 }
            // Числа из самого названия («Бегущий по лезвию 2049», «1917») — не год ролика
            val nameNumbers = names.flatMap { n -> YEAR.findAll(n).map { it.value.toInt() } }.toSet()
            return videos.mapNotNull { v ->
                val t = sequel(norm(v.title))
                val raw = v.title.lowercase(Locale.ROOT)
                if (BAD_WORDS.any { it in raw }) return@mapNotNull null
                val secs = v.seconds ?: return@mapNotNull null
                if (secs < 20 || secs > 8 * 60) return@mapNotNull null
                // Название фильма — целиком, или его значимые слова
                val tokens = t.split(' ').toSet()
                val nameHit = wanted.any { n ->
                    n in t || n.split(' ').filter { it.length >= 3 || it.all(Char::isDigit) }
                        .let { w -> w.isNotEmpty() && w.all { x -> if (x.all(Char::isDigit)) x in tokens else x in t } }
                }
                if (!nameHit) return@mapNotNull null
                // В названии ролика только другие годы — это другой фильм или продолжение («Дюна: Часть третья 2026»).
                // У сериала год — начало показа, а трейлеры поздних сезонов с более поздним годом подходят.
                val years = YEAR.findAll(raw).map { it.value.toInt() }.filter { it !in nameNumbers }.toList()
                val otherYear = year != null && years.isNotEmpty() && years.none { abs(it - year) <= 1 }
                if (otherYear && !series) return@mapNotNull null
                var score = 0
                if (TRAILER_WORDS.any { it in raw }) score += 6 else score -= 4
                if (year != null && year.toString() in raw) score += 1
                if (secs <= 4 * 60) score += 2 else if (secs <= 6 * 60) score += 1
                val ukText = listOf("українською", "український", "українськ", " укр", "(укр", "ua ").any { it in raw } || Regex("[іїєґ]").containsMatchIn(raw)
                val ruText = listOf("на русском", "русский", "дублированный", "дубляж").any { it in raw }
                if (uk && ukText) score += 4
                if (!uk && ukText) score -= 2
                if (!uk && ruText) score += 2
                if (!uk && Regex("[а-я]").containsMatchIn(raw) && !ukText) score += 1
                if (FOREIGN_WORDS.any { it in raw }) score -= 3
                if (otherYear) score -= 3
                if ("official" in raw || "официальный" in raw || "офіційний" in raw) score += 1
                if (score <= 0) null else v to score
            }.sortedByDescending { it.second }.map { it.first }.take(5)
        }
    }
}
