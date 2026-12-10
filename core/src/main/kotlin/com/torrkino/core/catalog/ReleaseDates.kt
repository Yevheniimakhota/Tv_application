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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Дата выхода фильма (премьера). date — «2026-02-12»; precision — точность, как в Wikidata:
 * 11 — день, 10 — месяц. date = null — дата не найдена (запоминается, чтобы не спрашивать каждый раз).
 */
@Serializable
data class ReleaseDate(
    val date: String? = null,
    val precision: Int = 0,
    val fetchedAt: Long = 0,
) {
    val year: Int? get() = date?.take(4)?.toIntOrNull()
    val month: Int? get() = date?.substring(5, 7)?.toIntOrNull()?.takeIf { precision >= 10 }
    val day: Int? get() = date?.substring(8, 10)?.toIntOrNull()?.takeIf { precision >= 11 }
}

/** Ключ фильма для поиска даты: IMDb ID (tt…) или ID Кинопоиска (цифры). */
fun MovieDetails.releaseKey(): String? = imdbId ?: kinopoiskId

/**
 * Даты выхода фильмов из Wikidata (открытая база Википедии, без ключей) по IMDb ID или ID Кинопоиска
 * со страницы раздачи. Берётся самая ранняя дата публикации (мировая премьера) с точностью до месяца или дня.
 * Один запрос — на десятки фильмов. Найденное хранится 60 дней, «не найдено» — 3 дня
 * (у свежих фильмов дата в Wikidata появляется не сразу).
 */
class ReleaseDateService(
    private val http: OkHttpClient,
    private val config: () -> ReleaseDatesConfig,
    private val cacheDir: File?,
    private val now: () -> Long = System::currentTimeMillis,
    private val foundTtlMs: Long = 60L * 24 * 3600_000L,
    private val missingTtlMs: Long = 3L * 24 * 3600_000L,
) {
    private val file get() = cacheDir?.let { File(it, "release_dates.json") }
    private val cache = ConcurrentHashMap<String, ReleaseDate>()
    private val mutex = Mutex()

    @Volatile
    private var loaded = false

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val f = file ?: return
        runCatching { cache.putAll(CacheJson.decodeFromString(MapSerializer(String.serializer(), ReleaseDate.serializer()), f.readText())) }
    }

    /** Дата из кэша без сети (null — ещё не искали или не нашли). */
    fun cached(key: String?): ReleaseDate? {
        if (key == null) return null
        ensureLoaded()
        return cache[key]?.takeIf { it.date != null }
    }

    private fun fresh(d: ReleaseDate?): Boolean =
        d != null && now() - d.fetchedAt < if (d.date != null) foundTtlMs else missingTtlMs

    /**
     * Даты для этих ключей: недостающие запрашиваются в Wikidata пачками.
     * Ошибка сети не страшна — вернётся то, что уже известно.
     */
    suspend fun load(keys: Collection<String>): Map<String, ReleaseDate> = mutex.withLock {
        val cfg = config()
        withContext(Dispatchers.IO) { ensureLoaded() }
        val wanted = keys.filter { isValidKey(it) }.distinct()
        val missing = wanted.filter { !fresh(cache[it]) }
        if (cfg.enabled && missing.isNotEmpty()) {
            var changed = false
            for (batch in missing.chunked(cfg.batchSize.coerceIn(1, 80))) {
                val found = try {
                    query(cfg, batch)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                } ?: break // сервис недоступен — попробуем в другой раз
                val t = now()
                for (k in batch) cache[k] = (found[k] ?: ReleaseDate()).copy(fetchedAt = t)
                changed = true
            }
            if (changed) save()
        }
        wanted.mapNotNull { k -> cache[k]?.takeIf { it.date != null }?.let { k to it } }.toMap()
    }

    private suspend fun query(cfg: ReleaseDatesConfig, keys: List<String>): Map<String, ReleaseDate>? = withContext(Dispatchers.IO) {
        val url = cfg.sparqlUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("query", buildQuery(keys))
            ?.addQueryParameter("format", "json")
            ?.build() ?: return@withContext null
        val req = Request.Builder().url(url)
            .header("Accept", "application/sparql-results+json")
            // Правила Wikimedia: понятное имя программы в User-Agent
            .header("User-Agent", "TorrKino-TV/1.0 (Android TV media app)")
            .get().build()
        http.newCall(req).await().use { r ->
            if (!r.isSuccessful) return@withContext null
            parseResponse(r.body?.string() ?: return@withContext null)
        }
    }

    private suspend fun save() {
        val f = file ?: return
        withContext(Dispatchers.IO) {
            runCatching {
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(CacheJson.encodeToString(MapSerializer(String.serializer(), ReleaseDate.serializer()), HashMap(cache)))
                if (!tmp.renameTo(f)) {
                    f.delete()
                    tmp.renameTo(f)
                }
            }
        }
    }

    companion object {
        private val CacheJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }
        private val IMDB = Regex("""tt\d{5,10}""")
        private val KINOPOISK = Regex("""\d{1,9}""")

        fun isValidKey(k: String): Boolean = IMDB.matches(k) || KINOPOISK.matches(k)

        /**
         * Запрос SPARQL: даты публикации (P577) фильмов с этими IMDb ID (P345) или ID Кинопоиска (P2603),
         * у сериалов — ещё и начало показа (P580); без устаревших (deprecated) записей.
         */
        fun buildQuery(keys: List<String>): String {
            val imdb = keys.filter { IMDB.matches(it) }.joinToString(" ") { "\"$it\"" }
            val kp = keys.filter { KINOPOISK.matches(it) }.joinToString(" ") { "\"$it\"" }
            val parts = buildList {
                if (imdb.isNotEmpty()) add("{ VALUES ?key { $imdb } ?film wdt:P345 ?key . }")
                if (kp.isNotEmpty()) add("{ VALUES ?key { $kp } ?film wdt:P2603 ?key . }")
            }
            return "SELECT ?key ?date ?prec WHERE { " + parts.joinToString(" UNION ") +
                " ?film p:P577|p:P580 ?st . ?st wikibase:rank ?rank . FILTER(?rank != wikibase:DeprecatedRank) " +
                "?st psv:P577|psv:P580 ?v . ?v wikibase:timeValue ?date ; wikibase:timePrecision ?prec . }"
        }

        /**
         * Ответ SPARQL → дата для каждого ключа: самый ранний месяц выхода (мировая премьера),
         * в нём — дата с точностью до дня, если есть. Только год — не дата (год и так в названии).
         */
        fun parseResponse(text: String): Map<String, ReleaseDate> {
            val root = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyMap()
            val bindings = runCatching { root["results"]!!.jsonObject["bindings"]!!.jsonArray }.getOrNull() ?: return emptyMap()
            val byKey = HashMap<String, MutableList<ReleaseDate>>()
            for (b in bindings) {
                val o = b as? JsonObject ?: continue
                fun v(name: String) = runCatching { o[name]?.jsonObject?.get("value")?.jsonPrimitive?.content }.getOrNull()
                val key = v("key") ?: continue
                val prec = v("prec")?.toIntOrNull() ?: continue
                val date = v("date")?.let { Regex("""^\+?(\d{4}-\d{2}-\d{2})""").find(it)?.groupValues?.get(1) } ?: continue
                if (prec < 10) continue
                byKey.getOrPut(key) { mutableListOf() } += ReleaseDate(date, prec.coerceAtMost(11))
            }
            return byKey.mapValues { (_, list) ->
                val month = list.minOf { it.date!!.take(7) }
                val first = list.filter { it.date!!.startsWith(month) }
                first.filter { it.precision >= 11 }.minByOrNull { it.date!! } ?: first.first()
            }
        }
    }
}
