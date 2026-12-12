package com.torrkino.tv.ui.search

import com.torrkino.core.util.tr
import android.app.Application
import android.util.Log
import androidx.compose.foundation.lazy.LazyListState
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.torrkino.core.search.ResultFilter
import com.torrkino.core.search.SearchOutcome
import com.torrkino.core.search.SortOrder
import com.torrkino.core.search.TorrentResult
import com.torrkino.core.search.FacetCounts
import com.torrkino.core.search.applyFilter
import com.torrkino.core.search.facetCounts
import com.torrkino.tv.graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.torrkino.core.util.normalizeTitle
import com.torrkino.tv.data.CardInfo
import com.torrkino.core.suggest.TitleSuggestion
import com.torrkino.core.suggest.localSuggestions
import com.torrkino.core.suggest.mergeSuggestions
import kotlinx.coroutines.delay
import kotlin.math.abs

data class SearchUiState(
    val query: String = "",
    /**
     * Растёт, когда строку поиска меняет само приложение (карточка фильма, подсказка, голос, «Очистить»).
     * Набранное вручную его не меняет: иначе запоздалое эхо прошлого значения стирало бы только что набранные буквы.
     */
    val queryEdit: Int = 0,
    val loading: Boolean = false,
    val outcome: SearchOutcome? = null,
    val filter: ResultFilter = ResultFilter(),
    val visible: List<TorrentResult> = emptyList(),
    /** Сколько раздач даст каждый вариант фильтра. */
    val counts: FacetCounts = FacetCounts.EMPTY,
    /** Сколько раздач всего (по фильму с карточки, если поиск с карточки) — до фильтров. */
    val total: Int = 0,
    val error: String? = null,
    /** Счётчик выполненных поисков — чтобы перевести фокус на результаты после нового поиска. */
    val searchSerial: Int = 0,
    /** Поиск начат с карточки фильма: показываем только его раздачи (название и год ±1). */
    val card: CardInfo? = null,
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
                languageIds = prefs.filterLanguages,
                sort = prefs.sortOrder,
            ),
        ),
    )
    val state: StateFlow<SearchUiState> = _state

    /** Позиция прокрутки списка сохраняется при переходе на другие экраны. */
    val listState = LazyListState()

    /** Ключ раздачи, которую открыли последней, — чтобы вернуть на неё фокус. */
    var lastOpenedKey: String? = null

    /** Номер поиска, после которого фокус уже переведён на результаты. */
    var focusedSerial: Int = 0

    private var job: Job? = null
    private var suggestJob: Job? = null

    /** Подсказки названий под строкой поиска, пока человек набирает текст. */
    private val _suggestions = MutableStateFlow<List<TitleSuggestion>>(emptyList())
    val suggestions: StateFlow<List<TitleSuggestion>> = _suggestions

    /** Ответы Wikidata на недавние запросы — чтобы при стирании букв не спрашивать снова. */
    private val onlineCache = object : LinkedHashMap<String, List<TitleSuggestion>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<TitleSuggestion>>?) = size > 40
    }

    val qualityLabels: List<Pair<String, String>>
        get() = graph.configs.configs.value.tags.qualities.map { it.id to it.displayLabel }

    val voiceLabels: List<Pair<String, String>>
        get() = graph.configs.configs.value.tags.voices.map { it.id to it.displayLabel }

    val languageLabels: List<Pair<String, String>>
        get() = graph.configs.configs.value.tags.languages.map { it.id to it.displayLabel }

    private fun setQuery(q: String) = _state.update { it.copy(query = q, queryEdit = it.queryEdit + 1) }

    /** Текст набирают вручную: обновить подсказки (с паузой, чтобы не спрашивать на каждую букву). */
    fun onType(q: String) {
        if (q == _state.value.query) return
        _state.update { it.copy(query = q) }
        suggestJob?.cancel()
        val text = q.trim()
        if (text.length < 2) {
            _suggestions.value = emptyList()
            return
        }
        suggestJob = viewModelScope.launch {
            delay(350)
            val local = withContext(Dispatchers.Default) { localSuggestions(text, knownTitles()) }
            _suggestions.value = local
            val key = text.lowercase()
            val online = onlineCache[key] ?: graph.suggester.online(text).also { if (it.isNotEmpty()) onlineCache[key] = it }
            _suggestions.value = mergeSuggestions(local, online, limit = 10)
        }
    }

    /** Названия, которые приложение уже знает: витрина Главной и история просмотров. */
    private fun knownTitles(): List<TitleSuggestion> {
        val out = ArrayList<TitleSuggestion>()
        fun add(title: String?, year: Int?, kind: String) {
            if (!title.isNullOrBlank()) out += TitleSuggestion(title, year, if (kind == "series") tr("сериал", "серіал") else null)
        }
        graph.history.entries.value.forEach { add(it.title, it.year, it.kind); add(it.originalTitle, it.year, it.kind) }
        graph.catalog.cached()?.rows?.forEach { row ->
            row.items.forEach { add(it.title, it.year, it.kind); add(it.originalTitle, it.year, it.kind) }
        }
        return out
    }

    private fun hideSuggestions() {
        suggestJob?.cancel()
        _suggestions.value = emptyList()
    }

    /** Кнопка «Очистить»: пустая строка, без результатов и фильтра по фильму. */
    fun clear() {
        job?.cancel()
        hideSuggestions()
        prefs.lastQuery = ""
        lastOpenedKey = null
        _state.update {
            it.copy(
                query = "", queryEdit = it.queryEdit + 1, loading = false, outcome = null, error = null, visible = emptyList(),
                counts = FacetCounts.EMPTY, total = 0, card = null,
            )
        }
    }

    /** Поиск, набранный вручную: фильтр по карточке фильма снимается. */
    fun search(text: String? = null) {
        if (text != null) setQuery(text)
        _state.update { it.copy(card = null) }
        runSearch(null)
    }

    /** Поиск раздач фильма с карточки: по названию, на зарубежных трекерах — по оригинальному. */
    fun searchFor(card: CardInfo) {
        setQuery(card.title)
        _state.update { it.copy(card = card) }
        runSearch(card.originalTitle)
    }

    /** Показать все найденные раздачи, а не только выбранного фильма. */
    fun clearCard() {
        _state.update { it.copy(card = null) }
        recompute()
    }

    private fun runSearch(altQuery: String?) {
        hideSuggestions()
        val q = _state.value.query.trim()
        if (q.isEmpty()) return
        Log.i("TorrKinoSearch", "search \"$q\"")
        prefs.lastQuery = q
        job?.cancel()
        _state.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            try {
                // Разбор страниц трекеров — не в главном потоке, чтобы интерфейс не подтормаживал
                val out = withContext(Dispatchers.Default) { graph.search.search(q, graph.enabledTrackerIds(), altQuery) }
                val err = if (out.results.isEmpty()) {
                    val problems = out.statuses.mapNotNull { it.error }
                    if (problems.isEmpty()) tr("Ничего не найдено по запросу «$q»", "Нічого не знайдено за запитом «$q»") else problems.joinToString("\n")
                } else {
                    null
                }
                lastOpenedKey = null
                // Студии — из прошлых результатов, в новых их может не быть
                _state.update {
                    it.copy(
                        loading = false, outcome = out, error = err, searchSerial = it.searchSerial + 1,
                        filter = it.filter.copy(studios = emptySet()),
                    )
                }
                recompute()
                runCatching { listState.scrollToItem(0) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = tr("Ошибка поиска: ", "Помилка пошуку: ") + e.message) }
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

    fun toggleLanguage(id: String?) = updateFilter { f ->
        val set = if (id == null) emptySet() else f.languageIds.toggle(id)
        prefs.filterLanguages = set
        f.copy(languageIds = set)
    }

    /** Студии не запоминаются: в следующем поиске их может не быть. */
    fun toggleStudio(name: String?) = updateFilter { f ->
        f.copy(studios = if (name == null) emptySet() else f.studios.toggle(name))
    }

    /** «Сбросить»: снять качество, озвучку, язык и студии (сортировка и «без сидов» остаются). */
    fun resetFilters() = updateFilter { f ->
        prefs.filterQualities = emptySet()
        prefs.filterVoices = emptySet()
        prefs.filterLanguages = emptySet()
        f.copy(qualityIds = emptySet(), voiceIds = emptySet(), languageIds = emptySet(), studios = emptySet())
    }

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
        val all = s.outcome?.results ?: return
        val results = s.card?.let { c -> all.filter { matchesCard(it, c) } } ?: all
        val order = graph.configs.configs.value.parser.qualityOrder
        _state.update {
            it.copy(
                visible = applyFilter(results, it.filter, order),
                counts = facetCounts(results, it.filter),
                total = results.size,
            )
        }
    }

    /** Раздача относится к фильму с карточки: в названии есть его название, год совпадает (±1). */
    private fun matchesCard(r: TorrentResult, c: CardInfo): Boolean {
        val t = normalizeTitle(r.title)
        val names = listOfNotNull(c.title, c.originalTitle).map(::normalizeTitle).filter { it.isNotEmpty() }
        if (names.isNotEmpty() && names.none { t.contains(it) }) return false
        if (c.kind == "series") return true
        val y = c.year ?: return true
        val ry = r.info.year ?: return true
        return abs(ry - y) <= 1
    }
}
