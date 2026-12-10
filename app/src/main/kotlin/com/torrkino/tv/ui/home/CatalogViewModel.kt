package com.torrkino.tv.ui.home

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.torrkino.core.catalog.CatalogItem
import com.torrkino.core.catalog.CatalogRow
import com.torrkino.core.catalog.CategoryDef
import com.torrkino.core.catalog.MovieDetails
import com.torrkino.core.catalog.RecommendationRow
import com.torrkino.core.catalog.ReleaseDate
import com.torrkino.core.catalog.releaseKey
import com.torrkino.tv.data.CardInfo
import com.torrkino.tv.data.WatchEntry
import com.torrkino.tv.graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class CatalogUiState(
    val loading: Boolean = true,
    val rows: List<CatalogRow> = emptyList(),
    val error: String? = null,
    val fetchedAt: Long = 0,
)

/** Открытая категория на вкладке «Категории». */
data class CategoryUiState(
    val id: String? = null,
    /** Подборка лучших (карточки появляются сразу, постеры — когда фильм найден на трекере). */
    val best: List<CatalogItem> = emptyList(),
    /** Ряды популярного с трекера. */
    val rows: List<CatalogRow> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val fetchedAt: Long = 0,
)

/**
 * Данные для «Главной», «Для вас» и карточки фильма: ряды популярного, описания (постеры, жанры),
 * история просмотров и рекомендации.
 */
class CatalogViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph

    private val _state = MutableStateFlow(CatalogUiState())
    val state: StateFlow<CatalogUiState> = _state

    /** Описания фильмов по адресу страницы раздачи. Карточки перерисовываются по мере загрузки. */
    val details = mutableStateMapOf<String, MovieDetails>()

    /** Даты выхода фильмов по IMDb ID / ID Кинопоиска (для «Новых фильмов» и карточки фильма). */
    val releaseDates = mutableStateMapOf<String, ReleaseDate>()

    private val _category = MutableStateFlow(CategoryUiState())
    val category: StateFlow<CategoryUiState> = _category

    val history: StateFlow<List<WatchEntry>> = graph.history.entries

    private val _recommendations = MutableStateFlow<List<RecommendationRow>>(emptyList())
    val recommendations: StateFlow<List<RecommendationRow>> = _recommendations

    /** Позиции прокрутки сохраняются, пока открыты другие экраны. */
    val homeList = LazyListState()
    val forYouList = LazyListState()
    val newList = LazyListState()
    val categoryList = LazyListState()
    val categoryChips = LazyListState()

    /** «Новые фильмы»: скрывать фильмы, у которых есть только экранки. */
    private val _hideCam = MutableStateFlow(graph.prefs.hideCamNew)
    val hideCam: StateFlow<Boolean> = _hideCam

    fun toggleHideCam() {
        val v = !_hideCam.value
        graph.prefs.hideCamNew = v
        _hideCam.value = v
    }
    private val rowStates = HashMap<String, LazyListState>()
    fun rowState(id: String): LazyListState = rowStates.getOrPut(id) { LazyListState() }

    /** Карточка, открытая последней на каждом экране, — чтобы вернуть на неё фокус. */
    val lastOpened = HashMap<String, String>()

    private var loadJob: Job? = null
    private var detailsJob: Job? = null
    private var extraJob: Job? = null
    private var recoJob: Job? = null
    private var tabJob: Job? = null
    private var categoryJob: Job? = null

    /** Открытая вкладка со своими рядами ("new") — её описания грузятся в первую очередь. */
    private var activeTab: String? = null

    init {
        viewModelScope.launch {
            // Сразу показываем сохранённое, потом обновляем
            val cached = withContext(Dispatchers.IO) { graph.catalog.cached() }
            if (cached != null && _state.value.rows.isEmpty()) {
                _state.update { it.copy(rows = cached.rows, fetchedAt = cached.fetchedAt) }
                val known = withContext(Dispatchers.IO) {
                    cached.rows.flatMap { it.items }.mapNotNull { i -> i.detailsUrl?.let { u -> graph.catalog.cachedDetails(u)?.let { u to it } } }
                }
                details.putAll(known)
                val dates = withContext(Dispatchers.IO) {
                    known.mapNotNull { (_, d) -> d.releaseKey()?.let { k -> graph.releaseDates.cached(k)?.let { k to it } } }
                }
                releaseDates.putAll(dates)
                recompute()
            }
            load(force = false)
        }
        viewModelScope.launch {
            graph.history.entries.collect {
                recompute()
                // Пока грузятся ряды Главной, дополнительные дойдут в конце сами
                if (detailsJob?.isActive != true) loadExtraDetails()
            }
        }
    }

    fun load(force: Boolean) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val snap = withContext(Dispatchers.Default) { graph.catalog.rows(force) }
                _state.update {
                    CatalogUiState(
                        loading = false,
                        rows = snap.rows.ifEmpty { it.rows },
                        error = snap.error,
                        fetchedAt = if (snap.rows.isEmpty()) it.fetchedAt else snap.fetchedAt,
                    )
                }
                loadDetails(_state.value.rows)
                activeTab?.let { loadTabDetails(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    /**
     * Описания: сначала первые карточки рядов Главной (их видно сразу), остальные — чуть позже.
     * Карточки обновляются пачками, а не по одной: на слабом ТВ каждая перерисовка рядов заметна.
     */
    private fun loadDetails(rows: List<CatalogRow>) {
        detailsJob?.cancel()
        extraJob?.cancel()
        extraJob = null
        detailsJob = viewModelScope.launch {
            val home = rows.filter { it.home }
            loadWave(home.flatMap { it.items.take(7) }, parallel = 3)
            recompute()
            // Остальное — когда первые минуты навигации позади
            delay(15_000)
            loadWave(home.flatMap { it.items.drop(7) }, parallel = 2)
            recompute()
            loadExtraDetails()
        }
    }

    /**
     * Открыли вкладку со своими рядами («Новые фильмы»): списки старше часа обновляются,
     * постеры видимых карточек грузятся сразу.
     */
    fun openTab(tab: String) {
        activeTab = tab
        val s = _state.value
        if (!s.loading && s.fetchedAt > 0 && System.currentTimeMillis() - s.fetchedAt > TAB_REFRESH_MS) {
            load(force = true)
        } else {
            loadTabDetails(tab)
        }
    }

    fun closeTab(tab: String) {
        if (activeTab == tab) activeTab = null
    }

    private fun loadTabDetails(tab: String) {
        tabJob?.cancel()
        val rows = _state.value.rows.filter { it.tab == tab }
        if (rows.isEmpty()) return
        // «Новые фильмы»: на карточках — дата выхода фильма
        val dates = tab == "new"
        tabJob = viewModelScope.launch {
            loadWave(rows.flatMap { it.items.take(8) }, parallel = 3, dates = dates)
            delay(5_000)
            loadWave(rows.flatMap { it.items.drop(8) }, parallel = 2, dates = dates)
        }
    }

    /** Ряды не для Главной нужны только рекомендациям: грузим их, когда есть история просмотров. */
    private fun loadExtraDetails() {
        if (extraJob != null || history.value.isEmpty()) return
        val items = _state.value.rows.filter { !it.home && it.tab == null }.flatMap { it.items }
        if (items.isEmpty()) return
        extraJob = viewModelScope.launch {
            loadWave(items, parallel = 2)
            recompute()
        }
    }

    private suspend fun loadWave(items: List<CatalogItem>, parallel: Int, dates: Boolean = false) {
        val pending = ConcurrentHashMap<String, MovieDetails>()
        fun flush() {
            if (pending.isEmpty()) return
            val batch = HashMap(pending)
            batch.keys.forEach { pending.remove(it) }
            val changed = batch.filter { (u, d) -> details[u] != d }
            if (changed.isNotEmpty()) details.putAll(changed)
        }
        val flusher = viewModelScope.launch {
            while (true) {
                delay(1500)
                flush()
            }
        }
        try {
            withContext(Dispatchers.Default) {
                graph.catalog.loadDetails(items, parallel) { item, d ->
                    item.detailsUrl?.let { url -> pending[url] = d }
                }
            }
        } finally {
            flusher.cancel()
            flush()
        }
        if (dates) loadDates(items)
    }

    /** Даты выхода для карточек с загруженным описанием (одним запросом на десятки фильмов). */
    private suspend fun loadDates(items: List<CatalogItem>) {
        val keys = items.mapNotNull { detailsOf(it)?.releaseKey() }.filter { it !in releaseDates }
        if (keys.isEmpty()) return
        val found = withContext(Dispatchers.Default) { graph.releaseDates.load(keys) }
        if (found.isNotEmpty()) releaseDates.putAll(found)
    }

    /** Дата выхода фильма, если известна. */
    fun releaseOf(item: CatalogItem): ReleaseDate? = detailsOf(item)?.releaseKey()?.let { releaseDates[it] }

    /** Все фильмы витрины — кандидаты для рекомендаций и «похожих». */
    fun candidates(): List<CatalogItem> = _state.value.rows.flatMap { it.items }.distinctBy { it.key }

    private fun detailsKey(item: CatalogItem): String = item.detailsUrl ?: "key:${item.key}"

    fun detailsOf(item: CatalogItem): MovieDetails? = details[detailsKey(item)]

    private fun recompute() {
        recoJob?.cancel()
        recoJob = viewModelScope.launch(Dispatchers.Default) {
            val hist = graph.history.entries.value.map { it.toWatched() }
            val rows = graph.recommender.recommend(hist, candidates(), { c -> graph.catalog.cachedDetails(c.detailsUrl) })
            _recommendations.value = rows
        }
    }

    /** Похожие фильмы для карточки. */
    suspend fun similar(item: CatalogItem, genres: List<String>): List<CatalogItem> = withContext(Dispatchers.Default) {
        val watched = graph.history.entries.value.map { it.key }.toSet()
        graph.recommender.similar(item.key, item.title, genres, candidates(), { c -> graph.catalog.cachedDetails(c.detailsUrl) }, watched)
    }

    /**
     * Описание одной карточки (если ещё не загружено). У фильмов из истории, открытых через поиск,
     * страницы раздачи нет — тогда фильм ищется на трекере витрины по названию.
     */
    fun ensureDetails(item: CatalogItem) {
        val k = detailsKey(item)
        if (details[k] != null) {
            if (releaseOf(item) == null) viewModelScope.launch { loadDates(listOf(item)) }
            return
        }
        viewModelScope.launch {
            val d = withContext(Dispatchers.Default) {
                if (item.detailsUrl != null) {
                    graph.catalog.details(item)
                } else {
                    val name = listOfNotNull(item.title, item.originalTitle).joinToString(" / ") +
                        (item.year?.let { " ($it)" } ?: "")
                    graph.catalog.detailsForTitle(name)?.second
                }
            } ?: return@launch
            details[k] = d
            if (item.detailsUrl == null) graph.history.enrich(item.key, d.genres, d.posterUrl)
            loadDates(listOf(item))
        }
    }

    // ------------------------------------------------------------------ «Категории»

    /** Категории из catalog.json. */
    val categories: List<CategoryDef> get() = graph.configs.configs.value.catalog.categories

    /** Категория, открытая в прошлый раз (или первая). */
    fun initialCategory(): String? {
        val all = categories
        val last = graph.prefs.lastCategory
        return (all.firstOrNull { it.id == last } ?: all.firstOrNull())?.id
    }

    /**
     * Открыть категорию: подборка лучших видна сразу (фильмы ищутся на трекере, постеры появляются по мере загрузки),
     * ряды популярного грузятся с трекера (или из кэша, если свежий).
     */
    fun openCategory(id: String, force: Boolean = false) {
        val def = categories.firstOrNull { it.id == id } ?: return
        val cur = _category.value
        if (!force && cur.id == id && (cur.loading || cur.rows.isNotEmpty() || cur.best.isNotEmpty() && def.rows.isEmpty())) return
        graph.prefs.lastCategory = id
        categoryJob?.cancel()
        if (cur.id != id) viewModelScope.launch { runCatching { categoryList.scrollToItem(0) } }
        categoryJob = viewModelScope.launch {
            val (best, cached) = withContext(Dispatchers.IO) { graph.catalog.bestItems(def) to graph.catalog.cachedCategory(id) }
            _category.value = CategoryUiState(
                id = id,
                best = best,
                rows = cached?.rows.orEmpty(),
                loading = def.rows.isNotEmpty(),
                fetchedAt = cached?.fetchedAt ?: 0,
            )
            // Уже известные описания — сразу (без сети)
            val known = withContext(Dispatchers.IO) {
                (best + cached?.rows.orEmpty().flatMap { it.items }).mapNotNull { i ->
                    i.detailsUrl?.let { u -> graph.catalog.cachedDetails(u)?.let { u to it } }
                }
            }
            details.putAll(known.filter { (u, d) -> details[u] != d })
            coroutineScope {
                launch { loadCategoryRows(id, force) }
                launch { loadBest(id, best) }
            }
        }
    }

    private suspend fun loadCategoryRows(id: String, force: Boolean) {
        val def = categories.firstOrNull { it.id == id } ?: return
        if (def.rows.isEmpty()) return
        val snap = withContext(Dispatchers.Default) { graph.catalog.category(id, force) }
        _category.update {
            if (it.id != id) {
                it
            } else {
                it.copy(
                    rows = snap.rows.ifEmpty { it.rows },
                    loading = false,
                    error = snap.error,
                    fetchedAt = if (snap.rows.isEmpty()) it.fetchedAt else snap.fetchedAt,
                )
            }
        }
        val rows = _category.value.rows
        loadWave(rows.flatMap { it.items.take(8) }, parallel = 3)
        delay(3_000)
        loadWave(rows.flatMap { it.items.drop(8) }, parallel = 2)
    }

    /** Подборка: сначала первые 8 фильмов (их видно), потом остальные. */
    private suspend fun loadBest(id: String, best: List<CatalogItem>) {
        for (part in listOf(best.take(8), best.drop(8))) {
            if (part.isEmpty()) continue
            val found = ConcurrentHashMap<String, CatalogItem>()
            withContext(Dispatchers.Default) {
                graph.catalog.resolveBest(part, parallel = 3) { found[it.key] = it }
            }
            if (found.isNotEmpty()) {
                _category.update { s ->
                    if (s.id != id) s else s.copy(best = s.best.map { found[it.key] ?: it })
                }
            }
            loadWave(_category.value.best.filter { b -> part.any { it.key == b.key } && b.detailsUrl != null }, parallel = 3)
        }
    }

    fun cardInfo(item: CatalogItem): CardInfo {
        val d = detailsOf(item)
        return CardInfo(item.key, item.title, item.originalTitle, item.year, item.kind, d?.genres.orEmpty(), d?.posterUrl)
    }

    fun removeFromHistory(key: String) = graph.history.remove(key)

    companion object {
        /** Новинки появляются каждый час: при открытии вкладки списки старше часа обновляются. */
        private const val TAB_REFRESH_MS = 60 * 60_000L
    }
}

/** Карточка фильма из записи истории (для «Продолжить просмотр» и «Вы смотрели»). */
fun WatchEntry.toCatalogItem(): CatalogItem = CatalogItem(
    key = key,
    title = title,
    originalTitle = originalTitle,
    year = year,
    kind = kind,
)

fun WatchEntry.toCardInfo(): CardInfo = CardInfo(key, title, originalTitle, year, kind, genres, posterUrl)
