package com.torrkino.core.search

import com.torrkino.core.util.tr

/** Порядок сортировки результатов. */
enum class SortOrder(private val ru: String, private val uk: String) {
    SEEDERS("По сидам", "За сідами"),
    QUALITY("По качеству", "За якістю"),
    SIZE_DESC("Сначала большие", "Спершу великі"),
    SIZE_ASC("Сначала маленькие", "Спершу малі"),
    ;

    val label: String get() = tr(ru, uk)
}

/**
 * Фильтры списка раздач. Пустое множество — «все».
 */
data class ResultFilter(
    val qualityIds: Set<String> = emptySet(),
    val voiceIds: Set<String> = emptySet(),
    /** Язык озвучки: uk, ru. */
    val languageIds: Set<String> = emptySet(),
    /** Студии озвучки (как в словаре release_tags.json). */
    val studios: Set<String> = emptySet(),
    /** Скрывать раздачи, которые точно не видео (музыка, книги, игры). */
    val onlyVideo: Boolean = true,
    /** Скрывать раздачи без сидов. */
    val hideDead: Boolean = true,
    val sort: SortOrder = SortOrder.SEEDERS,
) {
    /** Выбрано что-то, что сужает список: качество, озвучка, язык или студия. */
    val isNarrowed: Boolean
        get() = qualityIds.isNotEmpty() || voiceIds.isNotEmpty() || languageIds.isNotEmpty() || studios.isNotEmpty()
}

/** Группа фильтра — для подсчёта, сколько раздач даст каждый вариант. */
enum class Facet { QUALITY, VOICE, LANGUAGE, STUDIO }

/** Раздача подходит под фильтр. skip — группа, которую не учитывать (для подсчёта вариантов этой группы). */
fun TorrentResult.matches(filter: ResultFilter, skip: Facet? = null): Boolean =
    (skip == Facet.QUALITY || filter.qualityIds.isEmpty() || info.qualityId in filter.qualityIds) &&
        (skip == Facet.VOICE || filter.voiceIds.isEmpty() || info.voiceIds.any { it in filter.voiceIds }) &&
        (skip == Facet.LANGUAGE || filter.languageIds.isEmpty() || info.languages.any { it in filter.languageIds }) &&
        (skip == Facet.STUDIO || filter.studios.isEmpty() || info.studios.any { it in filter.studios }) &&
        (!filter.onlyVideo || info.isVideo != false) &&
        (!filter.hideDead || seeders == null || seeders > 0)

/**
 * Сколько раздач покажется, если выбрать вариант: с учётом остальных групп фильтра.
 * total — сколько раздач при «любом» варианте этой группы.
 */
class FacetCounts(
    private val byFacet: Map<Facet, Map<String, Int>>,
    private val totals: Map<Facet, Int>,
) {
    fun count(facet: Facet, id: String): Int = byFacet[facet]?.get(id) ?: 0
    fun total(facet: Facet): Int = totals[facet] ?: 0

    /** Варианты группы по убыванию числа раздач (для студий: какие встречаются в результатах). */
    fun ranked(facet: Facet): List<String> =
        byFacet[facet].orEmpty().entries.sortedByDescending { it.value }.map { it.key }

    companion object {
        val EMPTY = FacetCounts(emptyMap(), emptyMap())
    }
}

fun facetCounts(results: List<TorrentResult>, filter: ResultFilter): FacetCounts {
    val keys: Map<Facet, (TorrentResult) -> Collection<String>> = mapOf(
        Facet.QUALITY to { r -> listOfNotNull(r.info.qualityId) },
        Facet.VOICE to { r -> r.info.voiceIds },
        Facet.LANGUAGE to { r -> r.info.languages },
        Facet.STUDIO to { r -> r.info.studios },
    )
    val byFacet = HashMap<Facet, Map<String, Int>>()
    val totals = HashMap<Facet, Int>()
    for ((facet, of) in keys) {
        val counts = HashMap<String, Int>()
        var total = 0
        for (r in results) {
            if (!r.matches(filter, skip = facet)) continue
            total++
            of(r).toSet().forEach { counts[it] = (counts[it] ?: 0) + 1 }
        }
        byFacet[facet] = counts
        totals[facet] = total
    }
    return FacetCounts(byFacet, totals)
}

/** Применить фильтры и сортировку. qualityOrder — порядок качеств из release_tags.json (0 = лучшее). */
fun applyFilter(
    results: List<TorrentResult>,
    filter: ResultFilter,
    qualityOrder: Map<String, Int>,
): List<TorrentResult> {
    val filtered = results.filter { it.matches(filter) }
    val bySeeders = compareByDescending<TorrentResult> { it.seeders ?: -1 }
    val order: Comparator<TorrentResult> = when (filter.sort) {
        SortOrder.SEEDERS -> bySeeders
        SortOrder.QUALITY -> compareBy<TorrentResult> { qualityOrder[it.info.qualityId] ?: Int.MAX_VALUE }
            .then(bySeeders)
        SortOrder.SIZE_DESC -> compareByDescending<TorrentResult> { it.sizeBytes ?: -1 }
        SortOrder.SIZE_ASC -> compareBy<TorrentResult> { it.sizeBytes ?: Long.MAX_VALUE }
    }
    // Раздачи только с оригинальной дорожкой (зарубежные трекеры) — после раздач с русской озвучкой,
    // даже если сидов у них больше. Кто выбрал в фильтре «Оригинал», получает обычный порядок.
    val originalLast = ORIGINAL_VOICE !in filter.voiceIds
    val comparator = if (originalLast) compareBy<TorrentResult> { it.isOriginalOnly() }.then(order) else order
    return filtered.sortedWith(comparator)
}

const val ORIGINAL_VOICE = "original"

/** В раздаче только оригинальная дорожка, без перевода. */
fun TorrentResult.isOriginalOnly(): Boolean = info.voiceIds.isNotEmpty() && info.voiceIds.all { it == ORIGINAL_VOICE }
