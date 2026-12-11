package com.torrkino.core

import com.torrkino.core.catalog.Trailer
import com.torrkino.core.catalog.TrailerFinder
import com.torrkino.core.catalog.TrailersConfig
import com.torrkino.core.catalog.parseCatalogConfig
import com.torrkino.core.net.defaultHttpClient
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Трейлеры с YouTube: разбор страницы поиска и отбор настоящих трейлеров. */
class TrailersTest {
    private fun video(id: String, title: String, length: String?, channel: String = "Кинокомпания") =
        """{"videoRenderer":{"videoId":"$id","title":{"runs":[{"text":${jsonStr(title)}}]},""" +
            (length?.let { """"lengthText":{"accessibility":{"accessibilityData":{"label":"x"}},"simpleText":"$it"},""" } ?: "") +
            """"ownerText":{"runs":[{"text":${jsonStr(channel)}}]}}}"""

    private fun jsonStr(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun page(vararg videos: String) =
        """<html><script>var ytInitialData = {"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[""" +
            """{"itemSectionRenderer":{"contents":[${videos.joinToString(",")}]}}]}}}}};</script><script>var other = 1;</script></html>"""

    @Test
    fun parsePage() {
        val html = page(
            video("aaaaaaaaaa1", "Дюна 2 — Русский трейлер (2024)", "2:31"),
            """{"shelfRenderer":{"content":{"verticalListRenderer":{"items":[${video("bbbbbbbbbb2", "Дюна: Часть вторая — тизер", "1:05")}]}}}}""",
            video("cccccccccc3", "Live", null),
        )
        val list = TrailerFinder.parseSearchResults(html)
        assertEquals(listOf("aaaaaaaaaa1", "bbbbbbbbbb2", "cccccccccc3"), list.map { it.videoId })
        assertEquals(151, list[0].seconds)
        assertEquals("Кинокомпания", list[0].channel)
        assertNull(list[2].seconds)
        assertTrue(TrailerFinder.parseSearchResults("<html>нет данных</html>").isEmpty())
        assertEquals(3723, TrailerFinder.parseDuration("1:02:03"))
        assertNull(TrailerFinder.parseDuration("LIVE"))
    }

    @Test
    fun rankRealTrailers() {
        val videos = listOf(
            Trailer("v0000000001", "Дюна: Часть вторая — Обзор фильма", 900),
            Trailer("v0000000002", "Дюна 2 | Реакция на трейлер", 420),
            Trailer("v0000000003", "Дюна: Часть вторая (2024) — Русский трейлер #2", 160),
            Trailer("v0000000004", "Dune: Part Two | Official Trailer 3", 190),
            Trailer("v0000000005", "Дюна: Часть вторая — фильм целиком", 9000),
            Trailer("v0000000006", "Оппенгеймер — трейлер", 150),
            Trailer("v0000000007", "Дюна 2: Частина друга — трейлер українською", 150),
            Trailer("v0000000008", "Дюна: Часть вторая — тизер", 60),
            Trailer("v0000000009", "Дюна: часть вторая (fan made trailer)", 120),
            Trailer("v0000000010", "Чесний трейлер - Дюна: Частина друга [Українська мова]", 260),
        )
        val names = listOf("Дюна: Часть вторая", "Dune: Part Two")
        val ru = TrailerFinder.rank(videos, names, 2024, uk = false)
        assertEquals("v0000000003", ru.first().videoId)
        assertTrue(ru.map { it.videoId }.containsAll(listOf("v0000000004", "v0000000008")), ru.toString())
        // Обзоры, реакции, фильм целиком, другой фильм, фанатские — нет
        assertTrue(ru.none { it.videoId in setOf("v0000000001", "v0000000002", "v0000000005", "v0000000006", "v0000000009") }, ru.toString())
        // По-украински — украинский трейлер первым, пародийный «чесний трейлер» отброшен
        val uk = TrailerFinder.rank(videos, names, 2024, uk = true)
        assertEquals("v0000000007", uk.first().videoId, uk.toString())
        assertTrue(uk.none { it.videoId == "v0000000010" }, uk.toString())
        // «Часть вторая» = «2»: ролик «Дюна 2 — трейлер» подходит
        val short = TrailerFinder.rank(listOf(Trailer("v0000000011", "Дюна 2 — Русский трейлер", 150), Trailer("v0000000012", "Dune 2 Trailer", 150)), names, 2024, uk = false)
        assertEquals(listOf("v0000000011", "v0000000012"), short.map { it.videoId })
        // Немецкий трейлер — ниже английского официального
        val en = TrailerFinder.rank(listOf(Trailer("v0000000013", "DUNE 2 Neuer Trailer German Deutsch (2024)", 172), Trailer("v0000000014", "Dune: Part Two | Official Trailer 3", 160)), names, 2024, uk = false)
        assertEquals(listOf("v0000000014", "v0000000013"), en.map { it.videoId })
        // Трейлер продолжения («Часть третья», 2026) к «Части второй» не подходит, трейлер 2023 года — подходит
        val other = TrailerFinder.rank(
            listOf(
                Trailer("v0000000015", "Дюна: Часть третья — Русский трейлер #2 (Дубляж, 2026)", 178),
                Trailer("v0000000016", "Дюна 2 | Русский трейлер (Дубляж) | 2023 | Dune: Part Two", 164),
            ),
            names, 2024, uk = false,
        )
        assertEquals(listOf("v0000000016"), other.map { it.videoId })
        // У сериала трейлер позднего сезона с другим годом остаётся
        val seasons = TrailerFinder.rank(listOf(Trailer("v0000000017", "Во все тяжкие — 5 сезон, трейлер (2012)", 120)), listOf("Во все тяжкие", "Breaking Bad"), 2008, uk = false, series = true)
        assertEquals(listOf("v0000000017"), seasons.map { it.videoId })
        // Год в названии фильма — не повод отбросить ролик
        val br = TrailerFinder.rank(listOf(Trailer("v0000000018", "Бегущий по лезвию 2049 — Русский трейлер", 150)), listOf("Бегущий по лезвию 2049", "Blade Runner 2049"), 2017, uk = false)
        assertEquals(listOf("v0000000018"), br.map { it.videoId })
        assertEquals("дюна 2", TrailerFinder.sequel("дюна часть вторая"))
        assertEquals("dune 2", TrailerFinder.sequel("dune part two"))
        assertEquals("гарри поттер и дары смерти 1", TrailerFinder.sequel("гарри поттер и дары смерти часть 1"))
        assertEquals("часть", TrailerFinder.sequel("часть"))
    }

    @Test
    fun queries() {
        val cfg = TrailersConfig()
        assertEquals(listOf("Дюна 2024 трейлер", "Dune 2024 trailer"), TrailerFinder.buildQueries(cfg, "Дюна", "Dune", 2024, series = false, uk = false))
        assertEquals(listOf("Во все тяжкие 2008 сериал трейлер"), TrailerFinder.buildQueries(cfg, "Во все тяжкие", null, 2008, series = true, uk = false))
        assertEquals(
            listOf("Дюна 2024 трейлер українською", "Dune 2024 трейлер українською", "Дюна 2024 трейлер", "Dune 2024 trailer"),
            TrailerFinder.buildQueries(cfg, "Дюна", "Dune", 2024, series = false, uk = true),
        )
    }

    @Test
    fun findAndCache() {
        val asked = ConcurrentLinkedQueue<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val q = request.requestUrl?.queryParameter("search_query") ?: ""
                asked += q
                assertTrue(request.getHeader("Cookie")?.contains("CONSENT") == true)
                return when {
                    // Украинского трейлера нет — находится русский
                    "українською" in q -> MockResponse().setBody(page(video("x0000000001", "Обзор: Дюна", "15:00")))
                    "Дюна 2024 трейлер" == q -> MockResponse().setBody(page(video("t0000000001", "Дюна (2024) — трейлер", "2:10")))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val dir = Files.createTempDirectory("trailers").toFile()
        try {
            val cfg = TrailersConfig(searchUrl = server.url("/results").toString() + "?search_query={q}")
            val finder = TrailerFinder(defaultHttpClient(), { cfg }, dir)
            val found = runBlocking { finder.find("Дюна", "Dune", 2024, series = false, uk = true) }
            assertEquals(listOf("t0000000001"), found?.map { it.videoId })
            assertEquals(3, asked.size, asked.toString())
            // Второй раз — из кэша, и после перезапуска тоже
            asked.clear()
            val again = TrailerFinder(defaultHttpClient(), { cfg }, dir)
            assertEquals(listOf("t0000000001"), runBlocking { again.find("Дюна", "Dune", 2024, series = false, uk = true) }?.map { it.videoId })
            assertTrue(asked.isEmpty())
            // YouTube не отвечает — null (не «не найдено»)
            server.shutdown()
            assertNull(runBlocking { again.find("Другой", null, 2020, series = false, uk = false) })
        } finally {
            runCatching { server.shutdown() }
            dir.deleteRecursively()
        }
    }

    @Test
    fun configHasTrailers() {
        val cfg = parseCatalogConfig(File(System.getProperty("torrkino.configDir") ?: "../config", "catalog.json").readText())
        assertTrue(cfg.trailers.enabled && "{q}" in cfg.trailers.searchUrl)
    }
}
