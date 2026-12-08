package com.torrkino.core.search

/** Порядок сортировки результатов. */
enum class SortOrder(val label: String) {
    SEEDERS("По сидам"),
    QUALITY("По качеству"),
    SIZE_DESC("Сначала большие"),
    SIZE_ASC("Сначала маленькие"),
}

/**
 * Фильтры списка раздач. Пустое множество — «все».
 */
data class ResultFilter(
    val qualityIds: Set<String> = emptySet(),
    val voiceIds: Set<String> = emptySet(),
    val studio: String? = null,
    /** Скрывать раздачи, которые точно не видео (музыка, книги, игры). */
    val onlyVideo: Boolean = true,
    /** Скрывать раздачи без сидов. */
    val hideDead: Boolean = true,
    val sort: SortOrder = SortOrder.SEEDERS,
)

/** Применить фильтры и сортировку. qualityOrder — порядок качеств из release_tags.json (0 = лучшее). */
fun applyFilter(
    results: List<TorrentResult>,
    filter: ResultFilter,
    qualityOrder: Map<String, Int>,
): List<TorrentResult> {
    val filtered = results.filter { r ->
        (filter.qualityIds.isEmpty() || r.info.qualityId in filter.qualityIds) &&
            (filter.voiceIds.isEmpty() || r.info.voiceIds.any { it in filter.voiceIds }) &&
            (filter.studio == null || filter.studio in r.info.studios) &&
            (!filter.onlyVideo || r.info.isVideo != false) &&
            (!filter.hideDead || r.seeders == null || r.seeders > 0)
    }
    val bySeeders = compareByDescending<TorrentResult> { it.seeders ?: -1 }
    val comparator: Comparator<TorrentResult> = when (filter.sort) {
        SortOrder.SEEDERS -> bySeeders
        SortOrder.QUALITY -> compareBy<TorrentResult> { qualityOrder[it.info.qualityId] ?: Int.MAX_VALUE }
            .then(bySeeders)
        SortOrder.SIZE_DESC -> compareByDescending<TorrentResult> { it.sizeBytes ?: -1 }
        SortOrder.SIZE_ASC -> compareBy<TorrentResult> { it.sizeBytes ?: Long.MAX_VALUE }
    }
    return filtered.sortedWith(comparator)
}

/** Студии, встречающиеся в результатах, по частоте — для выпадающего списка. */
fun studiosIn(results: List<TorrentResult>): List<String> =
    results.flatMap { it.info.studios }.groupingBy { it }.eachCount()
        .entries.sortedByDescending { it.value }.map { it.key }
