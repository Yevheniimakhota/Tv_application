package com.torrkino.core.catalog

import com.torrkino.core.net.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Оценки фильма. kp и imdb — из 10, rt — Rotten Tomatoes (Tomatometer): доля положительных рецензий критиков, %.
 * Пустые оценки тоже запоминаются, чтобы не спрашивать каждый раз.
 */
@Serializable
data class FilmRatings(
    val kp: Double? = null,
    val kpVotes: Int? = null,
    val imdb: Double? = null,
    val imdbVotes: Int? = null,
    val rt: Int? = null,
    val fetchedAt: Long = 0,
) {
    val isEmpty: Boolean get() = kp == null && imdb == null && rt == null

    /** Оценка для значка на постере: по-русски — Кинопоиск, по-украински — IMDb (если есть). */
    fun main(preferImdb: Boolean): Double? = if (preferImdb) imdb ?: kp else kp ?: imdb
}

/** Фильм для поиска оценок: ID со страницы раздачи. */
data class FilmRef(val imdbId: String?, val kinopoiskId: String?, val series: Boolean = false) {
    /** Ключ, как у дат выхода: IMDb ID, иначе ID Кинопоиска. */
    val key: String? get() = imdbId ?: kinopoiskId
}

fun MovieDetails.filmRef(series: Boolean = false): FilmRef = FilmRef(imdbId, kinopoiskId, series)

/** Оценка «7.8» — одна цифра после точки. */
fun ratingLabel(v: Double): String = String.format(Locale.US, "%.1f", v)

/**
 * Оценки фильмов без ключей и регистрации:
 *  - Кинопоиск и IMDb — XML Кинопоиска по ID Кинопоиска (тот же, что у картинки-оценки на страницах раздач);
 *  - IMDb — открытые данные Cinemeta по IMDb ID, если Кинопоиск не ответил (в Украине он заблокирован);
 *  - Rotten Tomatoes и недостающие ID (IMDb ↔ Кинопоиск) — Wikidata, одним запросом на десятки фильмов.
 * Найденное хранится 3 дня (оценки свежих фильмов меняются), «не найдено» — сутки.
 * Сайт, который не отвечает, пропускается на полчаса, чтобы не ждать его на каждом фильме.
 */
class RatingService(
    private val http: OkHttpClient,
    private val config: () -> RatingsConfig,
    private val sparqlUrl: () -> String,
    private val cacheDir: File?,
    private val now: () -> Long = System::currentTimeMillis,
    private val foundTtlMs: Long = 3L * 24 * 3600_000L,
    private val missingTtlMs: Long = 24 * 3600_000L,
) {
    private val file get() = cacheDir?.let { File(it, "ratings.json") }
    private val cache = ConcurrentHashMap<String, FilmRatings>()
    private val mutex = Mutex()
    private val downUntil = ConcurrentHashMap<String, Long>()
    private val failures = ConcurrentHashMap<String, Int>()

    @Volatile
    private var loaded = false

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val f = file ?: return
        runCatching { cache.putAll(CacheJson.decodeFromString(MapSerializer(String.serializer(), FilmRatings.serializer()), f.readText())) }
    }

    /** Оценки из кэша без сети (null — ещё не искали или ничего нет). */
    fun cached(key: String?): FilmRatings? {
        if (key == null) return null
        ensureLoaded()
        return cache[key]?.takeIf { !it.isEmpty }
    }

    private fun fresh(r: FilmRatings?): Boolean =
        r != null && now() - r.fetchedAt < if (r.isEmpty) missingTtlMs else foundTtlMs

    /** Оценки этих фильмов: недостающие запрашиваются. Ошибка сети не страшна — вернётся то, что уже известно. */
    suspend fun load(films: Collection<FilmRef>): Map<String, FilmRatings> = mutex.withLock {
        val cfg = config()
        withContext(Dispatchers.IO) { ensureLoaded() }
        val wanted = films.filter { f -> f.key?.let { ReleaseDateService.isValidKey(it) } == true }.distinctBy { it.key }
        val missing = wanted.filter { !fresh(cache[it.key]) }
        if (cfg.enabled && missing.isNotEmpty()) {
            val wiki = HashMap<String, WikiFilm>()
            var wikiAnswered = false
            if (cfg.wikidata) {
                for (batch in missing.chunked(40)) {
                    val found = runCatchingIo { queryWikidata(cfg, batch.mapNotNull { it.key }) } ?: break
                    wiki.putAll(found)
                    wikiAnswered = true
                }
            }
            val sem = Semaphore(cfg.parallel.coerceIn(1, 8))
            val results = coroutineScope {
                missing.map { f ->
                    async { sem.withPermit { f.key!! to fetchOne(cfg, f, wiki[f.key], wikiAnswered) } }
                }.awaitAll()
            }
            val t = now()
            var changed = false
            for ((k, r) in results) {
                if (r != null) {
                    cache[k] = r.copy(fetchedAt = t)
                    changed = true
                }
            }
            if (changed) save()
        }
        wanted.mapNotNull { f -> cache[f.key]?.takeIf { !it.isEmpty }?.let { f.key!! to it } }.toMap()
    }

    /** Оценки одного фильма; null — ни один сайт не ответил (спросим в другой раз). */
    private suspend fun fetchOne(cfg: RatingsConfig, f: FilmRef, wiki: WikiFilm?, wikiAnswered: Boolean): FilmRatings? {
        val kpId = f.kinopoiskId ?: wiki?.kp
        val imdbId = f.imdbId ?: wiki?.imdb
        // Запоминаем результат, только если ответил хоть один сайт с оценками (или спрашивать было некого)
        var tried = false
        var answered = false
        var r = FilmRatings(rt = wiki?.rt)
        if (kpId != null && cfg.kinopoiskUrl.isNotBlank()) {
            tried = true
            val text = get(SITE_KP, cfg.kinopoiskUrl.replace("{id}", kpId).replace("{type}", type(f)))
            val kp = text?.let { parseKinopoiskXml(it) }
            if (kp != null) {
                answered = true
                r = r.copy(kp = kp.kp, kpVotes = kp.kpVotes, imdb = kp.imdb, imdbVotes = kp.imdbVotes)
            }
        }
        if (r.imdb == null && imdbId != null && cfg.imdbUrl.isNotBlank()) {
            tried = true
            val text = get(SITE_IMDB, cfg.imdbUrl.replace("{id}", imdbId).replace("{type}", type(f)))
            if (text != null) {
                answered = true
                parseCinemetaRating(text)?.let { r = r.copy(imdb = it) }
            }
        }
        return r.takeIf { answered || !tried && wikiAnswered }
    }

    private fun type(f: FilmRef) = if (f.series) "series" else "movie"

    /** Текст ответа; null — сайт не ответил. «Не найдено» (404) — пустая строка. */
    private suspend fun get(site: String, url: String): String? {
        if ((downUntil[site] ?: 0) > now()) return null
        val u = url.toHttpUrlOrNull() ?: return null
        return try {
            val text = withContext(Dispatchers.IO) {
                http.newCall(Request.Builder().url(u).get().build()).await().use { r ->
                    when {
                        r.code == 404 -> ""
                        r.isSuccessful -> r.body?.string() ?: ""
                        else -> throw IOException("HTTP ${r.code}")
                    }
                }
            }
            failures.remove(site)
            text
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Два отказа подряд — сайт недоступен (заблокирован, лежит): не ждём его полчаса
            if (failures.merge(site, 1, Int::plus)!! >= 2) {
                downUntil[site] = now() + 30 * 60_000L
                failures.remove(site)
            }
            null
        }
    }

    private suspend fun queryWikidata(cfg: RatingsConfig, keys: List<String>): Map<String, WikiFilm>? {
        val url = sparqlUrl().toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("query", buildWikidataQuery(keys, cfg.rottenTomatoesItem))
            ?.addQueryParameter("format", "json")
            ?.build() ?: return null
        val req = Request.Builder().url(url)
            .header("Accept", "application/sparql-results+json")
            // Правила Wikimedia: понятное имя программы в User-Agent
            .header("User-Agent", "TorrKino-TV/1.0 (Android TV media app)")
            .get().build()
        return withContext(Dispatchers.IO) {
            http.newCall(req).await().use { r ->
                if (!r.isSuccessful) null else parseWikidata(r.body?.string() ?: return@use null)
            }
        }
    }

    private suspend fun <T> runCatchingIo(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun save() {
        val f = file ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(CacheJson.encodeToString(MapSerializer(String.serializer(), FilmRatings.serializer()), HashMap(cache)))
                if (!tmp.renameTo(f)) {
                    f.delete()
                    tmp.renameTo(f)
                }
            }
        }
    }

    /** Что нашлось в Wikidata: ID на других сайтах и Rotten Tomatoes. */
    data class WikiFilm(val imdb: String?, val kp: String?, val rt: Int?)

    companion object {
        private const val SITE_KP = "kinopoisk"
        private const val SITE_IMDB = "imdb"
        private val CacheJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        private val LooseJson = Json { ignoreUnknownKeys = true; isLenient = true }
        private val IMDB = Regex("""tt\d{5,10}""")
        private val KINOPOISK = Regex("""\d{1,9}""")
        private val PERCENT = Regex("""^\s*(\d{1,3})\s*%\s*$""")

        /**
         * XML Кинопоиска: `<rating><kp_rating num_vote="5045">7.064</kp_rating><imdb_rating num_vote="2930">6.90</imdb_rating></rating>`.
         * Нулевая оценка — оценок ещё нет. null — это не ответ Кинопоиска (например, страница проверки).
         */
        fun parseKinopoiskXml(text: String): FilmRatings? {
            if (text.isEmpty()) return FilmRatings()
            if (!Regex("""<rating[\s>]""").containsMatchIn(text)) return null
            fun one(tag: String): Pair<Double?, Int?> {
                val m = Regex("""<$tag\b([^>]*)>\s*([\d.,]+)\s*</$tag>""").find(text) ?: return null to null
                val v = m.groupValues[2].replace(',', '.').toDoubleOrNull()?.takeIf { it > 0.0 && it <= 10.0 }
                val votes = Regex("""num_vote\s*=\s*["'](\d+)""").find(m.groupValues[1])?.groupValues?.get(1)?.toIntOrNull()
                // Пара голосов — ещё не оценка
                if (v == null || votes != null && votes < 10) return null to null
                return v to votes
            }
            val (kp, kpVotes) = one("kp_rating")
            val (imdb, imdbVotes) = one("imdb_rating")
            return FilmRatings(kp = kp, kpVotes = kpVotes, imdb = imdb, imdbVotes = imdbVotes)
        }

        /** Cinemeta: `{"meta":{"imdbRating":"7.5",...}}`. */
        fun parseCinemetaRating(text: String): Double? {
            if (text.isBlank()) return null
            val meta = runCatching { LooseJson.parseToJsonElement(text).jsonObject["meta"] as? JsonObject }.getOrNull() ?: return null
            val v = runCatching { meta["imdbRating"]?.jsonPrimitive?.content }.getOrNull() ?: return null
            return v.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0.0 && it <= 10.0 }
        }

        /**
         * Запрос SPARQL: для фильмов с этими IMDb ID (P345) или ID Кинопоиска (P2603) — оба ID
         * и оценки (P444) от Rotten Tomatoes (квалификатор P447) с методом (P459) и датой (P585).
         */
        fun buildWikidataQuery(keys: List<String>, rtItem: String = "Q105584"): String {
            val imdb = keys.filter { IMDB.matches(it) }.joinToString(" ") { "\"$it\"" }
            val kp = keys.filter { KINOPOISK.matches(it) }.joinToString(" ") { "\"$it\"" }
            val parts = buildList {
                if (imdb.isNotEmpty()) add("{ VALUES ?key { $imdb } ?film wdt:P345 ?key . }")
                if (kp.isNotEmpty()) add("{ VALUES ?key { $kp } ?film wdt:P2603 ?key . }")
            }
            val item = rtItem.takeIf { Regex("""Q\d+""").matches(it) } ?: "Q105584"
            return "SELECT ?key ?imdb ?kp ?score ?method ?rank ?when WHERE { " + parts.joinToString(" UNION ") +
                " OPTIONAL { ?film wdt:P345 ?imdb . } OPTIONAL { ?film wdt:P2603 ?kp . }" +
                " OPTIONAL { ?film p:P444 ?rs . ?rs pq:P447 wd:$item ; ps:P444 ?score ; wikibase:rank ?rank ." +
                " FILTER(?rank != wikibase:DeprecatedRank)" +
                " OPTIONAL { ?rs pq:P459 ?m . ?m rdfs:label ?method . FILTER(LANG(?method) = \"en\") }" +
                " OPTIONAL { ?rs pq:P585 ?when . } } }"
        }

        /**
         * Ответ SPARQL → для каждого ключа: ID и Tomatometer. Оценка зрителей (audience, Popcornmeter)
         * и средний балл («7.6/10») не берутся; из нескольких — предпочтительная, потом самая свежая.
         */
        fun parseWikidata(text: String): Map<String, WikiFilm> {
            val root = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyMap()
            val bindings = runCatching { root["results"]!!.jsonObject["bindings"]!!.jsonArray }.getOrNull() ?: return emptyMap()
            class Acc {
                var imdb: String? = null
                var kp: String? = null
                val scores = mutableListOf<Triple<Int, Boolean, String>>() // %, предпочтительная, дата
            }
            val byKey = LinkedHashMap<String, Acc>()
            for (b in bindings) {
                val o = b as? JsonObject ?: continue
                fun v(name: String) = runCatching { o[name]?.jsonObject?.get("value")?.jsonPrimitive?.content }.getOrNull()
                val key = v("key") ?: continue
                val acc = byKey.getOrPut(key) { Acc() }
                v("imdb")?.takeIf { IMDB.matches(it) }?.let { if (acc.imdb == null) acc.imdb = it }
                v("kp")?.takeIf { KINOPOISK.matches(it) }?.let { if (acc.kp == null) acc.kp = it }
                val score = v("score")?.let { PERCENT.find(it)?.groupValues?.get(1)?.toIntOrNull() }?.takeIf { it in 0..100 } ?: continue
                val method = v("method")?.lowercase().orEmpty()
                if ("audience" in method || "popcorn" in method) continue
                val preferred = v("rank")?.endsWith("PreferredRank") == true
                acc.scores += Triple(score, preferred, v("when").orEmpty())
            }
            return byKey.mapValues { (_, a) ->
                val best = a.scores.maxWithOrNull(compareBy<Triple<Int, Boolean, String>> { it.second }.thenBy { it.third })
                WikiFilm(a.imdb, a.kp, best?.first)
            }
        }
    }
}
