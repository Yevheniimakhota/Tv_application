package com.torrkino.tv.ui.search

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.torrkino.core.search.ResultFilter
import com.torrkino.core.search.SearchOutcome
import com.torrkino.core.search.SortOrder
import com.torrkino.core.search.TorrentResult
import com.torrkino.core.search.applyFilter
import com.torrkino.core.search.studiosIn
import com.torrkino.tv.graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchUiState(
    val query: String = "",
    val loading: Boolean = false,
    val outcome: SearchOutcome? = null,
    val filter: ResultFilter = ResultFilter(),
    val visible: List<TorrentResult> = emptyList(),
    val studios: List<String> = emptyList(),
    val error: String? = null,
    /** Счётчик выполненных поисков — чтобы перевести фокус на результаты после нового поиска. */
    val searchSerial: Int = 0,
)

class SearchViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph
    private val prefs = graph.prefs

    private val _state = MutableStateFlow(
        SearchUiState(
            query = prefs.lastQuery,
            filter = ResultFilter(
                qualityIds = prefs.filterQualities,
                voiceIds = prefs.filterVoices,
                sort = prefs.sortOrder,
            ),
        ),
    )
    val state: StateFlow<SearchUiState> = _state

    /** Позиция прокрутки списка сохраняется при переходе на другие экраны. */
    val listState = LazyListState()

    /** Ключ раздачи, которую открыли последней, — чтобы вернуть на неё фокус. */
    var lastOpenedKey: String? = null

    private var job: Job? = null

    val qualityLabels: List<Pair<String, String>>
        get() = graph.configs.configs.value.tags.qualities.map { it.id to it.label }

    val voiceLabels: List<Pair<String, String>>
        get() = graph.configs.configs.value.tags.voices.map { it.id to it.label }

    fun setQuery(q: String) = _state.update { it.copy(query = q) }

    fun search(text: String? = null) {
        if (text != null) setQuery(text)
        val q = _state.value.query.trim()
        if (q.isEmpty()) return
        prefs.lastQuery = q
        job?.cancel()
        _state.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            try {
                val out = graph.search.search(q, graph.enabledTrackerIds())
                val err = if (out.results.isEmpty()) {
                    val problems = out.statuses.mapNotNull { it.error }
                    if (problems.isEmpty()) "Ничего не найдено по запросу «$q»" else problems.joinToString("\n")
                } else {
                    null
                }
                lastOpenedKey = null
                _state.update { it.copy(loading = false, outcome = out, error = err, searchSerial = it.searchSerial + 1) }
                recompute()
                runCatching { listState.scrollToItem(0) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = "Ошибка поиска: ${e.message}") }
            }
        }
    }

    fun toggleQuality(id: String?) = updateFilter { f ->
        val set = if (id == null) emptySet() else f.qualityIds.toggle(id)
        prefs.filterQualities = set
        f.copy(qualityIds = set)
    }

    fun toggleVoice(id: String?) = updateFilter { f ->
        val set = if (id == null) emptySet() else f.voiceIds.toggle(id)
        prefs.filterVoices = set
        f.copy(voiceIds = set)
    }

    fun setStudio(studio: String?) = updateFilter { it.copy(studio = studio) }

    fun nextSort() = updateFilter { f ->
        val all = SortOrder.entries
        val next = all[(all.indexOf(f.sort) + 1) % all.size]
        prefs.sortOrder = next
        f.copy(sort = next)
    }

    fun toggleHideDead() = updateFilter { it.copy(hideDead = !it.hideDead) }

    private fun Set<String>.toggle(id: String) = if (id in this) this - id else this + id

    private fun updateFilter(change: (ResultFilter) -> ResultFilter) {
        _state.update { it.copy(filter = change(it.filter)) }
        recompute()
    }

    private fun recompute() {
        val s = _state.value
        val results = s.outcome?.results ?: return
        val order = graph.configs.configs.value.parser.qualityOrder
        _state.update {
            it.copy(visible = applyFilter(results, it.filter, order), studios = studiosIn(results))
        }
    }
}
