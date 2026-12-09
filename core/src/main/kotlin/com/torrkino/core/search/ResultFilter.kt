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

/** Студии, встречающиеся в результатах, по частоте — для выпадающего списка. */
fun studiosIn(results: List<TorrentResult>): List<String> =
    results.flatMap { it.info.studios }.groupingBy { it }.eachCount()
        .entries.sortedByDescending { it.value }.map { it.key }
