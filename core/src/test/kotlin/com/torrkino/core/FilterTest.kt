package com.torrkino.core

import com.torrkino.core.search.Facet
import com.torrkino.core.search.ResultFilter
import com.torrkino.core.search.TorrentResult
import com.torrkino.core.search.applyFilter
import com.torrkino.core.search.facetCounts
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Фильтр: язык озвучки, студии, счётчики вариантов. */
class FilterTest {
    private fun result(title: String, seeds: Int): TorrentResult = TorrentResult(
        trackerId = "t", trackerName = "T", title = title, detailsUrl = null,
        magnet = "magnet:?xt=urn:btih:" + title.hashCode().toUInt().toString(16).padStart(40, '0'),
        torrentUrl = null, sizeBytes = seeds * 1_000_000L, seeders = seeds, leechers = 0,
        date = null, category = null, info = TestConfigs.parser.parse(title, unmarkedVoiceLanguage = "ru"),
    )

    private val all = listOf(
        result("Дюна (2021) BDRip 1080p | D, UKR", 500),
        result("Дюна (2021) WEB-DL 1080p | MVO (Ukr) + Original", 300),
        result("Дюна (2021) WEB-DL 720p | MVO (LostFilm)", 200),
        result("Дюна (2021) BDRip 2160p Dub + Sub (Rus, Ukr)", 100),
        result("Дюна (2021) BDRip 1080p", 0),
    )
    private val order = TestConfigs.parser.qualityOrder

    @Test
    fun languageFilter() {
        val uk = applyFilter(all, ResultFilter(languageIds = setOf("uk")), order).map { it.seeders }
        assertEquals(listOf(500, 300), uk)
        val ru = applyFilter(all, ResultFilter(languageIds = setOf("ru")), order).map { it.seeders }
        assertEquals(listOf(500, 200, 100), ru)
    }

    @Test
    fun studioFilter() {
        val lf = applyFilter(all, ResultFilter(studios = setOf("LostFilm")), order).map { it.seeders }
        assertEquals(listOf(200), lf)
    }

    @Test
    fun countsIgnoreOwnGroup() {
        // Выбран украинский язык: счётчики языков считаются без него, качества — с ним
        val f = ResultFilter(languageIds = setOf("uk"))
        val c = facetCounts(all, f)
        assertEquals(2, c.count(Facet.LANGUAGE, "uk"))
        assertEquals(3, c.count(Facet.LANGUAGE, "ru"))
        assertEquals(4, c.total(Facet.LANGUAGE)) // без сидов скрыта
        assertEquals(2, c.count(Facet.QUALITY, "1080p"))
        assertEquals(0, c.count(Facet.QUALITY, "720p"))
        assertEquals(listOf("LostFilm"), facetCounts(all, ResultFilter()).ranked(Facet.STUDIO))
    }

    @Test
    fun narrowed() {
        assertFalse(ResultFilter().isNarrowed)
        assertTrue(ResultFilter(languageIds = setOf("uk")).isNarrowed)
        assertTrue(ResultFilter(studios = setOf("LostFilm")).isNarrowed)
    }
}
