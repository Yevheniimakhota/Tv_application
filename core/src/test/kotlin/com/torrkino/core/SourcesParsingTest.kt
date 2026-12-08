package com.torrkino.core

import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.search.TrackerClient
import org.jsoup.Jsoup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Источники, добавленные вторыми: сборник Jacred, The Pirate Bay (API) и MegaPeer. Образцы — настоящие ответы сайтов. */
class SourcesParsingTest {
    private fun client(id: String): TrackerClient {
        val jar = PersistentCookieJar()
        return TrackerClient(TestConfigs.tracker(id), defaultHttpClient(jar), jar, { TestConfigs.parser }, { null })
    }

    private fun sample(name: String): String =
        requireNotNull(javaClass.getResource("/samples/$name")) { "нет образца $name" }.readText()

    @Test
    fun jacred() {
        val res = client("jacred").parseJsonResults(sample("jacred.json"))
        assertEquals(2, res.size)
        val a = res[0]
        assertTrue(a.title.startsWith("Дюна / Dune (Дени Вильнев"))
        assertEquals("Jacred: rutracker", a.trackerName)
        assertEquals("284efe62c04044a0131dd43d5d68f5da83da4ed0", a.infoHash)
        assertEquals(2340757176L, a.sizeBytes)
        assertEquals(599, a.seeders)
        assertEquals(19, a.leechers)
        assertEquals("2022-05-29", a.date)
        assertEquals("https://rutracker.net/forum/viewtopic.php?t=6124753", a.detailsUrl)
        assertTrue("dub" in a.info.voiceIds)
        assertEquals(true, a.info.isVideo)

        val b = res[1]
        // Раздача есть на нескольких трекерах — показываем первый
        assertEquals("Jacred: kinozal", b.trackerName)
        assertEquals("1080p", b.info.qualityId)
        assertEquals(92, b.seeders)
        assertEquals(17888538787L, b.sizeBytes)
    }

    @Test
    fun pirateBay() {
        val res = client("tpb").parseJsonResults(sample("apibay.json"))
        // строка-заглушка «No results returned» с нулевым хешем отбрасывается
        assertEquals(2, res.size)
        val a = res[0]
        assertEquals("Dune Part Two (2024) [1080p] [WEBRip] 88", a.title)
        assertEquals("2770fe270845674966e184be60ed1be0fe494f3a", a.infoHash)
        assertTrue(a.magnet!!.startsWith("magnet:?xt=urn:btih:2770FE27"))
        assertEquals(1746, a.seeders)
        assertEquals(2968337547L, a.sizeBytes)
        assertEquals("https://thepiratebay.org/description.php?id=75005578", a.detailsUrl)
        assertEquals("1080p", a.info.qualityId)
        assertEquals(setOf("original"), a.info.voiceIds)
    }

    @Test
    fun pirateBayNothingFound() {
        val res = client("tpb").parseJsonResults(
            """[{"id":"0","name":"No results returned","info_hash":"0000000000000000000000000000000000000000","leechers":"0","seeders":"0","num_files":"0","size":"0","username":"","added":"0","status":"member","category":"0","imdb":"","total_found":"1"}]""",
        )
        assertTrue(res.isEmpty())
    }

    @Test
    fun megapeer() {
        val doc = Jsoup.parse(sample("megapeer.html"), "https://megapeer.vip/browse.php?search=test")
        val res = client("megapeer").parseResults(doc)
        assertEquals(3, res.size)
        val a = res[1]
        assertEquals("Дюна / Dune: Part One (2021) HDRip | D", a.title)
        assertEquals("https://megapeer.vip/torrent/209982/duna_dune-part-one-2021-hdrip", a.detailsUrl)
        assertEquals("https://megapeer.vip/download/209982", a.torrentUrl)
        assertEquals(3, a.seeders)
        assertEquals(0, a.leechers)
        assertNotNull(a.sizeBytes)
        assertEquals((2.91 * 1024 * 1024 * 1024).toLong(), a.sizeBytes)
        assertTrue("dub" in a.info.voiceIds)
        val c = res[2]
        assertEquals("2160p", c.info.qualityId)
        assertEquals(3, c.seeders)
        assertEquals(2, c.leechers)
        assertEquals(setOf("dub", "mvo", "amateur"), c.info.voiceIds)
    }

    @Test
    fun knaben() {
        val res = client("knaben").parseJsonResults(sample("knaben.json"))
        assertEquals(3, res.size)
        val a = res[0]
        assertEquals("Dune Part Two (2024) [1080p] [WEBRip] 88", a.title)
        assertEquals("Knaben: The Pirate Bay", a.trackerName)
        assertEquals("2770fe270845674966e184be60ed1be0fe494f3a", a.infoHash)
        assertEquals(1746, a.seeders)
        assertEquals(532, a.leechers)
        assertEquals(2968337547L, a.sizeBytes)
        assertEquals("2024-04-06", a.date)
        assertEquals(true, a.info.isVideo)
        assertEquals(setOf("original"), a.info.voiceIds)
        // «(proxy)» в названии источника не показываем
        assertEquals("Knaben: The Pirate Bay", res[1].trackerName)
        // без magnet — ссылка на .torrent
        val c = res[2]
        assertEquals("Knaben: 1337x", c.trackerName)
        assertEquals(null, c.magnet)
        assertEquals("https://example.org/get/abc.torrent", c.torrentUrl)
    }

    @Test
    fun torrentsCsv() {
        val res = client("torrentscsv").parseJsonResults(sample("torrentscsv.json"))
        assertEquals(2, res.size)
        val a = res[0]
        assertEquals("Dune Part Two (2024) [1080p] [WEBRip] 88", a.title)
        assertEquals("2770fe270845674966e184be60ed1be0fe494f3a", a.infoHash)
        assertEquals(1506, a.seeders)
        assertEquals(429, a.leechers)
        assertEquals(2968337547L, a.sizeBytes)
        assertEquals("Torrents-CSV", a.trackerName)
        assertEquals("Dune (2021) [1080p] [WEBRip]", res[1].title)
    }
}
