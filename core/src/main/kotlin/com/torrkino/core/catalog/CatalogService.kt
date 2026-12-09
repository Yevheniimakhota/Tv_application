package com.torrkino.core.catalog

import com.torrkino.core.util.tr
import com.torrkino.core.search.TrackerClient
import com.torrkino.core.util.guessKind
import com.torrkino.core.util.normalizeTitle
import com.torrkino.core.util.splitReleaseTitle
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
import java.io.File
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

private val CacheJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = false
}

/** Витрина: ряды и время, когда они получены. */
@Serializable
data class CatalogSnapshot(
    val rows: List<CatalogRow>,
    val fetchedAt: Long,
    /** Не удалось обновить — показан сохранённый вариант. */
    val error: String? = null,
    /** Версия catalog.json, по которой собраны ряды: правила поменялись — списки собираются заново. */
    val configVersion: Int = 0,
)

/**
 * Списки популярного с трекера и описания фильмов. Всё кэшируется на диске:
 * списки — на несколько часов, описания — на неделю. Если сайт недоступен, показывается сохранённое.
 */
class CatalogService(
    private val config: () -> CatalogConfig,
    /** Клиент трекера config.tracker (берётся из trackers.json). */
    private val client: () -> TrackerClient?,
    private val qualityOrder: () -> Map<String, Int>,
    private val cacheDir: File?,
    private val now: () -> Long = System::currentTimeMillis,
    private val listTtlMs: Long = 6 * 3600_000L,
    private val detailsTtlMs: Long = 7 * 24 * 3600_000L,
    private val maxDetailsCached: Int = 600,
) {
    private val rowsFile get() = cacheDir?.let { File(it, "catalog_rows.json") }
    private val detailsFile get() = cacheDir?.let { File(it, "catalog_details.json") }
    private val rowsMutex = Mutex()
    private val fileMutex = Mutex()

    @Volatile
    private var snapshot: CatalogSnapshot? = null
    private val details = ConcurrentHashMap<String, MovieDetails>()
    @Volatile
    private var detailsLoaded = false

    /** Сохранённая витрина без обращения к сети (может быть null). */
    fun cached(): CatalogSnapshot? {
        snapshot?.let { return it }
        val f = rowsFile ?: return null
        val s = runCatching { CacheJson.decodeFromString(CatalogSnapshot.serializer(), f.readText()) }.getOrNull()
        snapshot = s
        return s
    }

    /** Витрина: из кэша, если он свежий, иначе с сайта. */
    suspend fun rows(force: Boolean = false): CatalogSnapshot = rowsMutex.withLock {
        val cached = withContext(Dispatchers.IO) { cached() }
        if (!force && cached != null && cached.rows.isNotEmpty() && now() - cached.fetchedAt < listTtlMs &&
            cached.configVersion == config().version
        ) {
            return cached
        }
        try {
            val fresh = fetchRows()
            if (fresh.rows.isEmpty()) error(tr("на странице не нашлось списков", "на сторінці не знайшлося списків"))
            snapshot = fresh
            withContext(Dispatchers.IO) { rowsFile?.let { writeAtomic(it, CacheJson.encodeToString(CatalogSnapshot.serializer(), fresh)) } }
            fresh
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            cached?.copy(error = msg) ?: CatalogSnapshot(emptyList(), 0, msg)
        }
    }

    private suspend fun fetchRows(): CatalogSnapshot = coroutineScope {
        val cfg = config()
        val c = client() ?: error("трекер ${cfg.tracker} не найден в trackers.json")
        val parser = CatalogParser(cfg)
        // Не больше 4 страниц сайта одновременно — чтобы трекер не счёл это нагрузкой
        val gate = Semaphore(4)
        val pages = cfg.sections.flatMap { listOf(it.path) + it.morePaths }.distinct().associateWith { path ->
            async { gate.withPermit { runCatching { c.fetchDocument(path) } } }
        }.mapValues { it.value.await() }
        val firstError = pages.values.firstNotNullOfOrNull { it.exceptionOrNull() }
        val thisYear = Calendar.getInstance().apply { timeInMillis = now() }.get(Calendar.YEAR)
        val shown = HashSet<String>()
        val rows = cfg.sections.mapNotNull { s ->
            val results = (listOf(s.path) + s.morePaths).flatMap { path ->
                val doc = pages[path]?.getOrNull() ?: return@flatMap emptyList()
                val root = parser.sectionRoot(doc, s.header) ?: return@flatMap emptyList()
                c.parseRows(root, cfg.rows)
            }.filter { !s.skipSeries || guessKind(it.title) != "series" }
            if (results.isEmpty()) return@mapNotNull null
            val items = parser.group(results, s.kind, qualityOrder())
                .filter { !s.skipShown || it.key !in shown }
                .filter { s.recentYears == null || (it.year != null && it.year >= thisYear - s.recentYears) }
                .take(s.maxItems ?: cfg.maxItemsPerRow)
            val home = s.home && s.tab == null
            if (home) items.forEach { shown += it.key }
            if (items.isEmpty()) null else CatalogRow(s.id, s.title, s.kind, home, items, s.tab, titleUk = s.titleUk)
        }
        if (rows.isEmpty() && firstError != null) throw firstError
        CatalogSnapshot(rows, now(), configVersion = cfg.version)
    }

    // ------------------------------------------------------------------ описания

    private fun loadDetails() {
        if (detailsLoaded) return
        detailsLoaded = true
        val f = detailsFile ?: return
        runCatching {
            val m = CacheJson.decodeFromString(MapSerializer(String.serializer(), MovieDetails.serializer()), f.readText())
            details.putAll(m)
        }
    }

    /** Описание из кэша (без сети). */
    fun cachedDetails(url: String?): MovieDetails? {
        if (url == null) return null
        loadDetails()
        return details[url]
    }

    /**
     * Описания для списка карточек: недостающие загружаются по [parallel] за раз.
     * onEach вызывается для каждого полученного описания (чтобы показывать постеры по мере загрузки).
     */
    suspend fun loadDetails(
        items: List<CatalogItem>,
        parallel: Int = 3,
        onEach: (CatalogItem, MovieDetails) -> Unit = { _, _ -> },
    ) = coroutineScope {
        withContext(Dispatchers.IO) { loadDetails() }
        val c = client() ?: return@coroutineScope
        val parser = CatalogParser(config())
        val sem = Semaphore(parallel)
        var added = 0
        items.distinctBy { it.detailsUrl }.map { item ->
            async {
                val url = item.detailsUrl ?: return@async
                val have = details[url]
                if (have != null && now() - have.fetchedAt < detailsTtlMs) {
                    onEach(item, have)
                    return@async
                }
                val d = sem.withPermit {
                    try {
                        parser.parseDetails(c.fetchDocument(url), now())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                } ?: return@async
                details[url] = d
                synchronized(this@CatalogService) { added++ }
                onEach(item, d)
            }
        }.awaitAll()
        if (added > 0) saveDetails()
    }

    /** Описание одной карточки. */
    suspend fun details(item: CatalogItem): MovieDetails? {
        loadDetails(listOf(item), 1)
        return cachedDetails(item.detailsUrl)
    }

    /**
     * Описание фильма по названию раздачи с любого трекера (для истории просмотров):
     * ищем фильм на трекере витрины и берём описание самой живой подходящей раздачи.
     */
    suspend fun detailsForTitle(releaseTitle: String): Pair<CatalogItem, MovieDetails>? {
        val c = client() ?: return null
        val parts = splitReleaseTitle(releaseTitle)
        val norm = normalizeTitle(parts.main)
        if (norm.isEmpty()) return null
        val query = listOfNotNull(parts.main, parts.year?.toString()).joinToString(" ")
        val found = try {
            c.search(query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        val same = found.filter {
            val p = splitReleaseTitle(it.title)
            normalizeTitle(p.main) == norm && (parts.year == null || p.year == null || kotlin.math.abs(p.year - parts.year) <= 1)
        }
        val kind = guessKind(releaseTitle)
        val item = CatalogParser(config()).group(same, kind, qualityOrder()).firstOrNull() ?: return null
        val d = details(item) ?: return null
        return item to d
    }

    private suspend fun saveDetails() = fileMutex.withLock {
        val f = detailsFile ?: return@withLock
        withContext(Dispatchers.IO) {
            // Самые старые описания выбрасываем, чтобы файл не рос бесконечно
            val keep = details.entries.sortedByDescending { it.value.fetchedAt }.take(maxDetailsCached)
                .associate { it.key to it.value }
            if (keep.size < details.size) details.keys.retainAll(keep.keys)
            writeAtomic(f, CacheJson.encodeToString(MapSerializer(String.serializer(), MovieDetails.serializer()), keep))
        }
    }

    private fun writeAtomic(f: File, text: String) {
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }
    }
}
