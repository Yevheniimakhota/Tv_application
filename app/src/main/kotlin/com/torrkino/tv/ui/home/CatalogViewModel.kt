package com.torrkino.tv.ui.home

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.torrkino.core.catalog.CatalogItem
import com.torrkino.core.catalog.CatalogRow
import com.torrkino.core.catalog.MovieDetails
import com.torrkino.core.catalog.RecommendationRow
import com.torrkino.tv.data.CardInfo
import com.torrkino.tv.data.WatchEntry
import com.torrkino.tv.graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class CatalogUiState(
    val loading: Boolean = true,
    val rows: List<CatalogRow> = emptyList(),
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

    val history: StateFlow<List<WatchEntry>> = graph.history.entries

    private val _recommendations = MutableStateFlow<List<RecommendationRow>>(emptyList())
    val recommendations: StateFlow<List<RecommendationRow>> = _recommendations

    /** Позиции прокрутки сохраняются, пока открыты другие экраны. */
    val homeList = LazyListState()
    val forYouList = LazyListState()
    private val rowStates = HashMap<String, LazyListState>()
    fun rowState(id: String): LazyListState = rowStates.getOrPut(id) { LazyListState() }

    /** Карточка, открытая последней на каждом экране, — чтобы вернуть на неё фокус. */
    val lastOpened = HashMap<String, String>()

    private var loadJob: Job? = null
    private var detailsJob: Job? = null
    private var recoJob: Job? = null

    init {
        viewModelScope.launch {
            // Сразу показываем сохранённое, потом обновляем
            val cached = withContext(Dispatchers.IO) { graph.catalog.cached() }
            if (cached != null && _state.value.rows.isEmpty()) {
                _state.update { it.copy(rows = cached.rows, fetchedAt = cached.fetchedAt) }
                val known = withContext(Dispatchers.IO) {
                    cached.rows.flatMap { it.items }.mapNotNull { i -> i.detailsUrl?.let { u -> graph.catalog.cachedDetails(u)?.let { u to it } } }
                }
                known.forEach { (u, d) -> details[u] = d }
                recompute()
            }
            load(force = false)
        }
        viewModelScope.launch { graph.history.entries.collect { recompute() } }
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
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    /** Описания: сначала первые карточки рядов Главной (их видно сразу), потом остальные. */
    private fun loadDetails(rows: List<CatalogRow>) {
        detailsJob?.cancel()
        detailsJob = viewModelScope.launch {
            val home = rows.filter { it.home }
            val waves = listOf(
                home.flatMap { it.items.take(7) },
                home.flatMap { it.items.drop(7) } + rows.filter { !it.home }.flatMap { it.items },
            )
            for (wave in waves) {
                withContext(Dispatchers.Default) {
                    graph.catalog.loadDetails(wave, parallel = 3) { item, d ->
                        item.detailsUrl?.let { url ->
                            viewModelScope.launch { if (details[url] != d) details[url] = d }
                        }
                    }
                }
                recompute()
            }
        }
    }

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
        if (details[k] != null) return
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
        }
    }

    fun cardInfo(item: CatalogItem): CardInfo {
        val d = detailsOf(item)
        return CardInfo(item.key, item.title, item.originalTitle, item.year, item.kind, d?.genres.orEmpty(), d?.posterUrl)
    }

    fun removeFromHistory(key: String) = graph.history.remove(key)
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
