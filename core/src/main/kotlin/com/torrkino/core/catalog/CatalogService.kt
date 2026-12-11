package com.torrkino.core.catalog

import com.torrkino.core.util.tr
import com.torrkino.core.search.TrackerClient
import com.torrkino.core.util.guessKind
import com.torrkino.core.util.normalizeTitle
import com.torrkino.core.util.parseTrackerDate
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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

/** Ряды одной категории вкладки «Категории». */
@Serializable
data class CategorySnapshot(
    val rows: List<CatalogRow>,
    val fetchedAt: Long,
    val error: String? = null,
    val configVersion: Int = 0,
)

/** Фильм из подборки, найденный на трекере. detailsUrl = null — раздач не нашлось. */
@Serializable
data class ResolvedFilm(
    val detailsUrl: String? = null,
    val originalTitle: String? = null,
    val bestQuality: String? = null,
    val seeders: Int = 0,
    val releases: Int = 0,
    val camOnly: Boolean = false,
    val fetchedAt: Long = 0,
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
    private val maxDetailsCached: Int = 900,
    /** Фильм подборки найден на трекере — месяц не ищем снова; не найден — 3 дня. */
    private val resolvedTtlMs: Long = 30L * 24 * 3600_000L,
    private val missingTtlMs: Long = 3L * 24 * 3600_000L,
) {
    private val rowsFile get() = cacheDir?.let { File(it, "catalog_rows.json") }
    private val detailsFile get() = cacheDir?.let { File(it, "catalog_details.json") }
    private val categoriesFile get() = cacheDir?.let { File(it, "catalog_categories.json") }
    private val resolvedFile get() = cacheDir?.let { File(it, "catalog_best.json") }
    private val rowsMutex = Mutex()
    private val fileMutex = Mutex()
    private val categoryMutex = Mutex()
    private val resolvedMutex = Mutex()

    private val categories = ConcurrentHashMap<String, CategorySnapshot>()
    @Volatile
    private var categoriesLoaded = false
    private val resolved = ConcurrentHashMap<String, ResolvedFilm>()
    @Volatile
    private var resolvedLoaded = false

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

    private suspend fun fetchRows(): CatalogSnapshot {
        val cfg = config()
        val (rows, firstError) = fetchSections(cfg, cfg.sections, tab = null, trackShown = true)
        if (rows.isEmpty() && firstError != null) throw firstError
        return CatalogSnapshot(rows, now(), configVersion = cfg.version)
    }

    /**
     * Ряды по описаниям разделов: страницы скачиваются (не больше 4 одновременно, чтобы трекер не счёл это нагрузкой),
     * раздачи объединяются в фильмы. trackShown — для skipShown: не повторять фильмы рядов Главной выше.
     */
    private suspend fun fetchSections(
        cfg: CatalogConfig,
        sections: List<CatalogSection>,
        tab: String?,
        trackShown: Boolean,
    ): Pair<List<CatalogRow>, Throwable?> = coroutineScope {
        val c = client() ?: error("трекер ${cfg.tracker} не найден в trackers.json")
        val parser = CatalogParser(cfg)
        val gate = Semaphore(4)
        val pages = sections.flatMap { listOf(it.path) + it.morePaths }.distinct().associateWith { path ->
            async { gate.withPermit { runCatching { c.fetchDocument(path) } } }
        }.mapValues { it.value.await() }
        val firstError = pages.values.firstNotNullOfOrNull { it.exceptionOrNull() }
        val thisYear = Calendar.getInstance().apply { timeInMillis = now() }.get(Calendar.YEAR)
        val shown = HashSet<String>()
        val rows = sections.mapNotNull { s ->
            val results = (listOf(s.path) + s.morePaths).flatMap { path ->
                val doc = pages[path]?.getOrNull() ?: return@flatMap emptyList()
                val root = parser.sectionRoot(doc, s.header) ?: return@flatMap emptyList()
                c.parseRows(root, cfg.rows)
            }.filter { !s.skipSeries || guessKind(it.title) != "series" }
            if (results.isEmpty()) return@mapNotNull null
            val grouped = parser.group(results, s.kind, qualityOrder())
            val ordered = when {
                s.sortBySeeders -> grouped.sortedByDescending { it.seeders }
                // Свежие раздачи из разных разделов — вперемешку по дате (в пределах дня — как на сайте)
                s.sortByDate -> grouped.sortedByDescending { parseTrackerDate(it.addedAt)?.toEpochDay() ?: Long.MIN_VALUE }
                else -> grouped
            }
            val items = ordered
                .filter { !s.skipShown || it.key !in shown }
                .filter { s.recentYears == null || (it.year != null && it.year >= thisYear - s.recentYears) }
                .take(s.maxItems ?: cfg.maxItemsPerRow)
            val home = trackShown && s.home && s.tab == null
            if (home) items.forEach { shown += it.key }
            if (items.isEmpty()) null else CatalogRow(s.id, s.title, s.kind, home, items, tab ?: s.tab, titleUk = s.titleUk, newReleases = s.newReleases)
        }
        rows to firstError
    }

    // ------------------------------------------------------------------ категории

    private fun loadCategories() {
        if (categoriesLoaded) return
        categoriesLoaded = true
        val f = categoriesFile ?: return
        runCatching {
            categories.putAll(CacheJson.decodeFromString(MapSerializer(String.serializer(), CategorySnapshot.serializer()), f.readText()))
        }
    }

    /** Сохранённые ряды категории без обращения к сети. */
    fun cachedCategory(id: String): CategorySnapshot? {
        loadCategories()
        return categories[id]
    }

    /** Ряды популярного категории: из кэша, если он свежий, иначе с сайта. */
    suspend fun category(id: String, force: Boolean = false): CategorySnapshot = categoryMutex.withLock {
        val cfg = config()
        val def = cfg.categories.firstOrNull { it.id == id } ?: return CategorySnapshot(emptyList(), 0)
        if (def.rows.isEmpty()) return CategorySnapshot(emptyList(), now(), configVersion = cfg.version)
        val cached = withContext(Dispatchers.IO) { cachedCategory(id) }
        if (!force && cached != null && cached.rows.isNotEmpty() && now() - cached.fetchedAt < listTtlMs &&
            cached.configVersion == cfg.version
        ) {
            return cached
        }
        try {
            val (rows, firstError) = fetchSections(cfg, def.rows, tab = "category:$id", trackShown = false)
            if (rows.isEmpty()) throw firstError ?: IllegalStateException(tr("на странице не нашлось раздач", "на сторінці не знайшлося роздач"))
            val fresh = CategorySnapshot(rows, now(), configVersion = cfg.version)
            categories[id] = fresh
            saveCategories()
            fresh
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            cached?.copy(error = msg) ?: CategorySnapshot(emptyList(), 0, msg)
        }
    }

    private suspend fun saveCategories() = fileMutex.withLock {
        val f = categoriesFile ?: return@withLock
        withContext(Dispatchers.IO) {
            val ids = config().categories.map { it.id }.toSet()
            categories.keys.retainAll(ids)
            writeAtomic(f, CacheJson.encodeToString(MapSerializer(String.serializer(), CategorySnapshot.serializer()), HashMap(categories)))
        }
    }

    private fun loadResolved() {
        if (resolvedLoaded) return
        resolvedLoaded = true
        val f = resolvedFile ?: return
        runCatching {
            resolved.putAll(CacheJson.decodeFromString(MapSerializer(String.serializer(), ResolvedFilm.serializer()), f.readText()))
        }
    }

    /** Подборка лучших фильмов категории; у уже найденных на трекере — страница раздачи и качество. */
    fun bestItems(def: CategoryDef): List<CatalogItem> {
        loadResolved()
        return def.best.map { b ->
            val key = CatalogParser.itemKey(def.kind, b.title, b.year)
            val r = resolved[key]
            CatalogItem(
                key = key,
                title = b.title,
                originalTitle = b.original ?: r?.originalTitle,
                year = b.year,
                kind = def.kind,
                seeders = r?.seeders ?: 0,
                releases = r?.releases ?: 0,
                detailsUrl = r?.detailsUrl,
                bestQuality = r?.bestQuality,
                camOnly = r?.camOnly ?: false,
            )
        }
    }

    private fun freshResolved(r: ResolvedFilm?): Boolean =
        r != null && now() - r.fetchedAt < if (r.detailsUrl != null) resolvedTtlMs else missingTtlMs

    /**
     * Найти фильмы подборки на трекере (по [parallel] за раз). Найденное запоминается на месяц,
     * «не нашлось» — на 3 дня. onEach — для каждого найденного фильма (карточка с адресом раздачи).
     */
    suspend fun resolveBest(
        items: List<CatalogItem>,
        parallel: Int = 3,
        onEach: (CatalogItem) -> Unit = {},
    ) = coroutineScope {
        withContext(Dispatchers.IO) { loadResolved() }
        val c = client() ?: return@coroutineScope
        val sem = Semaphore(parallel)
        var added = 0
        items.distinctBy { it.key }.map { item ->
            async {
                if (freshResolved(resolved[item.key])) return@async
                val found = sem.withPermit {
                    try {
                        Result.success(findOnTracker(c, item.title, item.originalTitle, item.year, item.kind))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }.getOrElse { return@async } // сеть: попробуем в другой раз
                val r = if (found == null) {
                    ResolvedFilm(fetchedAt = now())
                } else {
                    ResolvedFilm(found.detailsUrl, found.originalTitle, found.bestQuality, found.seeders, found.releases, found.camOnly, now())
                }
                resolved[item.key] = r
                synchronized(this@CatalogService) { added++ }
                if (found != null) {
                    onEach(
                        item.copy(
                            originalTitle = item.originalTitle ?: found.originalTitle,
                            detailsUrl = found.detailsUrl,
                            bestQuality = found.bestQuality,
                            seeders = found.seeders,
                            releases = found.releases,
                            camOnly = found.camOnly,
                        ),
                    )
                }
            }
        }.awaitAll()
        if (added > 0) saveResolved()
    }

    private suspend fun saveResolved() = resolvedMutex.withLock {
        val f = resolvedFile ?: return@withLock
        withContext(Dispatchers.IO) {
            // Фильмы, которых больше нет в подборках, не храним
            val keys = config().categories.flatMap { d -> d.best.map { CatalogParser.itemKey(d.kind, it.title, it.year) } }.toSet()
            resolved.keys.retainAll(keys)
            writeAtomic(f, CacheJson.encodeToString(MapSerializer(String.serializer(), ResolvedFilm.serializer()), HashMap(resolved)))
        }
    }

    /**
     * Фильм на трекере по названию и году: раздачи с тем же русским или оригинальным названием,
     * объединённые в карточку (самая популярная). null — не нашлось. Ошибка сети — исключение.
     * Сериалы ищутся без года: у раздач сезонов год свой.
     */
    private suspend fun findOnTracker(
        c: TrackerClient,
        title: String,
        original: String?,
        year: Int?,
        kind: String,
        withYear: Int? = if (kind == "series") null else year,
    ): CatalogItem? {
        val queries = listOfNotNull(title, original).map { listOfNotNull(it, withYear?.toString()).joinToString(" ") }.distinct()
        val norm = normalizeTitle(title)
        val normOrig = original?.let(::normalizeTitle)?.takeIf { it.isNotEmpty() }
        val parser = CatalogParser(config())
        for (q in queries) {
            val same = c.search(q).filter {
                val p = splitReleaseTitle(it.title)
                val titleOk = normalizeTitle(p.main) == norm || (normOrig != null && p.original?.let(::normalizeTitle) == normOrig)
                val yearOk = withYear == null || p.year == null || kotlin.math.abs(p.year - withYear) <= 1
                titleOk && yearOk
            }
            val item = parser.group(same, kind, qualityOrder()).maxByOrNull { it.seeders }
            if (item != null && item.detailsUrl != null) return item
        }
        return null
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
     * Сайты, с которых берутся постеры (по описаниям из кэша): самые частые первыми,
     * по одному адресу картинки на сайт. Для «Проверки связи».
     */
    fun posterSamples(max: Int): List<Pair<String, String>> {
        loadDetails()
        // Сайт — без поддомена картинок: i127.fastpic.org и i128.fastpic.org — один fastpic.org
        fun site(host: String) = host.split('.').takeLast(2).joinToString(".")
        return details.values.mapNotNull { d -> d.posterUrl?.let { u -> u.toHttpUrlOrNull()?.host?.let { site(it) to u } } }
            .groupBy({ it.first }, { it.second })
            .entries.sortedByDescending { it.value.size }
            .take(max)
            .map { it.key to it.value.first() }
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
        if (normalizeTitle(parts.main).isEmpty()) return null
        val item = try {
            findOnTracker(c, parts.main, parts.original, parts.year, guessKind(releaseTitle), withYear = parts.year)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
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
