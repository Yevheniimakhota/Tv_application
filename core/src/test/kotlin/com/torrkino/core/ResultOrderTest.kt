package com.torrkino.core

import com.torrkino.core.search.ResultFilter
import com.torrkino.core.search.SortOrder
import com.torrkino.core.search.TorrentResult
import com.torrkino.core.search.applyFilter
import kotlin.test.Test
import kotlin.test.assertEquals

/** Порядок результатов: раздачи без перевода — после раздач с озвучкой. */
class ResultOrderTest {
    private fun result(title: String, seeds: Int, original: Boolean = false): TorrentResult {
        var info = TestConfigs.parser.parse(title)
        if (original) info = info.copy(voiceIds = setOf("original"))
        return TorrentResult(
            trackerId = "t", trackerName = "T", title = title, detailsUrl = null,
            magnet = "magnet:?xt=urn:btih:" + title.hashCode().toUInt().toString(16).padStart(40, '0'),
            torrentUrl = null, sizeBytes = seeds * 1_000_000L, seeders = seeds, leechers = 0,
            date = null, category = null, info = info,
        )
    }

    private val all = listOf(
        result("Dune 2021 1080p WEB-DL", 3000, original = true),
        result("Дюна / Dune (2021) WEB-DL 1080p | Дубляж", 500),
        result("Дюна / Dune (2021) BDRip 720p", 120),
        result("Dune 2021 2160p UHD", 900, original = true),
    )

    @Test
    fun originalOnlyGoesAfterTranslated() {
        val bySeeds = applyFilter(all, ResultFilter(), TestConfigs.parser.qualityOrder).map { it.seeders }
        assertEquals(listOf(500, 120, 3000, 900), bySeeds)

        val bySize = applyFilter(all, ResultFilter(sort = SortOrder.SIZE_DESC), TestConfigs.parser.qualityOrder).map { it.seeders }
        assertEquals(listOf(500, 120, 3000, 900), bySize)

        // Выбран «Оригинал» — обычный порядок по сидам
        val originals = applyFilter(all, ResultFilter(voiceIds = setOf("original")), TestConfigs.parser.qualityOrder).map { it.seeders }
        assertEquals(listOf(3000, 900), originals)
    }
}
