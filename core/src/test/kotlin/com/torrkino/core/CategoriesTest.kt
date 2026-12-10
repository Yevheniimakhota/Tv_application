package com.torrkino.core

import com.torrkino.core.catalog.BestFilm
import com.torrkino.core.catalog.CatalogService
import com.torrkino.core.catalog.ReleaseDateService
import com.torrkino.core.catalog.ReleaseDatesConfig
import com.torrkino.core.catalog.parseCatalogConfig
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.search.TrackerClient
import com.torrkino.core.util.Lang
import com.torrkino.core.util.releaseFullLabel
import com.torrkino.core.util.releaseShortLabel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.io.File
import java.net.URLDecoder
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Вкладка «Категории»: подборки лучших фильмов, ряды популярного по жанрам, даты выхода фильмов. */
class CategoriesTest {
    private val config = parseCatalogConfig(
        File(System.getProperty("torrkino.configDir") ?: "../config", "catalog.json").readText(),
    )

    private fun sample(name: String) =
        requireNotNull(javaClass.getResourceAsStream("/samples/$name")).readBytes().toString(Charsets.UTF_8)

    private fun html(body: String) = MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(body)

    private fun rutor(server: MockWebServer): TrackerClient {
        val jar = PersistentCookieJar()
        return TrackerClient(
            TestConfigs.tracker(config.tracker).copy(mirrors = listOf(server.url("/").toString())),
            defaultHttpClient(jar), jar, { TestConfigs.parser }, { null },
        )
    }

    @Test
    fun categoriesInConfig() {
        val cats = config.categories
        assertTrue(cats.size >= 12, "${cats.size}")
        assertEquals(cats.size, cats.map { it.id }.distinct().size, "id категорий повторяются")
        val rowIds = cats.flatMap { c -> c.rows.map { it.id } }
        assertEquals(rowIds.size, rowIds.distinct().size, "id рядов повторяются")
        for (c in cats) {
            assertTrue(c.rows.isNotEmpty() || c.best.isNotEmpty(), c.id)
            assertTrue(c.title.isNotBlank() && !c.titleUk.isNullOrBlank(), c.id)
            for (b in c.best) {
                assertTrue(b.title.isNotBlank(), c.id)
                assertNotNull(b.year, "${c.id}: ${b.title} без года")
                assertTrue(b.year in 1920..2030, "${c.id}: ${b.title} ${b.year}")
            }
            // Один фильм дважды в одной подборке — ошибка
            assertEquals(c.best.size, c.best.map { it.title.lowercase() to it.year }.distinct().size, c.id)
        }
        // Жанры — страницы тегов Rutor в категории «Зарубежные фильмы»
        val comedy = cats.first { it.id == "comedy" }
        assertEquals("/tag/1/комедия", comedy.rows.single().path)
        assertTrue(comedy.rows.single().sortBySeeders)
        assertTrue(comedy.best.size >= 10)
        assertEquals("Лучшие комедии", comedy.displayBestTitle)
        assertEquals("series", cats.first { it.id == "series" }.kind)
    }

    @Test
    fun categoryRowsLoadedOnDemandAndSortedBySeeders() {
        val asked = ConcurrentLinkedQueue<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = URLDecoder.decode(request.path ?: "", "UTF-8")
                asked += path
                // Страница тега устроена как обычный список раздач
                return if (path == "/tag/1/комедия") html(sample("rutor_new_foreign.html")) else MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val dir = Files.createTempDirectory("cat").toFile()
        try {
            val client = rutor(server)
            var now = 1_000_000L
            val service = CatalogService({ config }, { client }, { TestConfigs.parser.qualityOrder }, cacheDir = dir, now = { now })
            val snap = runBlocking { service.category("comedy") }
            assertNull(snap.error)
            val row = snap.rows.single()
            assertEquals("cat_comedy_popular", row.id)
            assertEquals("category:comedy", row.tab)
            assertTrue(row.items.size in 5..20, "${row.items.size}")
            val seeds = row.items.map { it.seeders }
            assertEquals(seeds.sortedDescending(), seeds, "по сидам")
            assertEquals(listOf("/tag/1/комедия"), asked.toList())

            // Второй раз — из кэша, и после перезапуска (новый объект) тоже
            runBlocking { service.category("comedy") }
            val again = CatalogService({ config }, { client }, { TestConfigs.parser.qualityOrder }, cacheDir = dir, now = { now })
            assertEquals(row.items.map { it.key }, again.cachedCategory("comedy")?.rows?.single()?.items?.map { it.key })
            runBlocking { again.category("comedy") }
            assertEquals(1, asked.size)

            // Через 7 часов списки обновляются
            now += 7 * 3600_000L
            runBlocking { again.category("comedy") }
            assertEquals(2, asked.size)
        } finally {
            server.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun bestFilmsFoundOnTracker() {
        val asked = ConcurrentLinkedQueue<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = URLDecoder.decode(request.path ?: "", "UTF-8")
                asked += path
                // Поиск отвечает страницей списка: среди раздач есть «Стукач / The Hit (1984)»
                return if (path.startsWith("/search/")) html(sample("rutor_new_foreign.html")) else MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val dir = Files.createTempDirectory("best").toFile()
        try {
            val cat = config.categories.first { it.id == "crime" }.copy(
                best = listOf(
                    BestFilm("Стукач", "The Hit", 1984),
                    BestFilm("Фильм, которого нет", "No Such Film", 1999),
                ),
            )
            val cfg = config.copy(categories = listOf(cat))
            val client = rutor(server)
            val service = CatalogService({ cfg }, { client }, { TestConfigs.parser.qualityOrder }, cacheDir = dir)
            val before = service.bestItems(cat)
            assertEquals(listOf("Стукач", "Фильм, которого нет"), before.map { it.title })
            assertTrue(before.all { it.detailsUrl == null })

            val found = ConcurrentLinkedQueue<String>()
            runBlocking { service.resolveBest(before) { found += it.title } }
            assertEquals(listOf("Стукач"), found.toList())
            val after = service.bestItems(cat)
            val hit = after.first()
            assertNotNull(hit.detailsUrl)
            // Страница самой живой раздачи (BDRip-AVC, 32 сида), лучшее качество среди трёх раздач — 1080p
            assertTrue(hit.detailsUrl!!.contains("/torrent/1118250"), hit.detailsUrl)
            assertEquals("1080p", hit.bestQuality)
            assertEquals(3, hit.releases)
            assertNull(after[1].detailsUrl)
            // Ищется по русскому названию с годом; ненайденный — ещё и по оригинальному
            assertTrue(asked.any { it.contains("Стукач 1984") }, asked.toString())
            assertTrue(asked.any { it.contains("No Such Film 1999") }, asked.toString())

            // Повторно не ищем: ни найденный, ни ненайденный (запомнено и на диске)
            val n = asked.size
            val again = CatalogService({ cfg }, { client }, { TestConfigs.parser.qualityOrder }, cacheDir = dir)
            runBlocking { again.resolveBest(again.bestItems(cat)) }
            assertEquals(n, asked.size)
            assertEquals(hit.detailsUrl, again.bestItems(cat).first().detailsUrl)
        } finally {
            server.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun releaseDatesFromWikidata() {
        val json = """
            {"head":{"vars":["key","date","prec"]},"results":{"bindings":[
              {"key":{"type":"literal","value":"tt15239678"},"date":{"type":"literal","value":"2024-02-28T00:00:00Z"},"prec":{"type":"literal","value":"11"}},
              {"key":{"type":"literal","value":"tt15239678"},"date":{"type":"literal","value":"2024-02-06T00:00:00Z"},"prec":{"type":"literal","value":"11"}},
              {"key":{"type":"literal","value":"tt15239678"},"date":{"type":"literal","value":"2024-01-01T00:00:00Z"},"prec":{"type":"literal","value":"9"}},
              {"key":{"type":"literal","value":"tt0000001"},"date":{"type":"literal","value":"2025-05-01T00:00:00Z"},"prec":{"type":"literal","value":"10"}},
              {"key":{"type":"literal","value":"tt0000001"},"date":{"type":"literal","value":"2025-11-20T00:00:00Z"},"prec":{"type":"literal","value":"11"}},
              {"key":{"type":"literal","value":"1234567"},"date":{"type":"literal","value":"2026-03-12T00:00:00Z"},"prec":{"type":"literal","value":"11"}},
              {"key":{"type":"literal","value":"tt0000002"},"date":{"type":"literal","value":"2020-01-01T00:00:00Z"},"prec":{"type":"literal","value":"9"}}
            ]}}
        """.trimIndent()
        val dates = ReleaseDateService.parseResponse(json)
        // Самая ранняя дата с точностью до дня; только год — не считается
        assertEquals("2024-02-06", dates["tt15239678"]?.date)
        assertEquals(2, dates["tt15239678"]?.month)
        assertEquals(6, dates["tt15239678"]?.day)
        // Раньше всего — фестиваль (известен только месяц)
        assertEquals("2025-05-01", dates["tt0000001"]?.date)
        assertEquals(10, dates["tt0000001"]?.precision)
        assertNull(dates["tt0000001"]?.day)
        assertEquals("2026-03-12", dates["1234567"]?.date)
        assertNull(dates["tt0000002"])
        assertTrue(ReleaseDateService.parseResponse("not json").isEmpty())

        val q = ReleaseDateService.buildQuery(listOf("tt15239678", "1234567"))
        assertTrue(q.contains("VALUES ?key { \"tt15239678\" } ?film wdt:P345 ?key"), q)
        assertTrue(q.contains("VALUES ?key { \"1234567\" } ?film wdt:P2603 ?key"), q)
        // Сериалы: начало показа
        assertTrue(q.contains("p:P577|p:P580") && q.contains("psv:P577|psv:P580"), q)
        assertTrue(ReleaseDateService.isValidKey("tt0816692"))
        assertTrue(!ReleaseDateService.isValidKey("tt\" } DROP"))
    }

    @Test
    fun releaseDatesCachedAndBatched() {
        val asked = ConcurrentLinkedQueue<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val q = request.requestUrl?.queryParameter("query") ?: ""
                asked += q
                val rows = Regex("\"(tt\\d+)\"").findAll(q).map { it.groupValues[1] }.filter { it != "tt0000009" }.joinToString(",") {
                    """{"key":{"value":"$it"},"date":{"value":"2026-0${it.last()}-15T00:00:00Z"},"prec":{"value":"11"}}"""
                }
                return MockResponse().setBody("""{"results":{"bindings":[$rows]}}""")
            }
        }
        server.start()
        val dir = Files.createTempDirectory("dates").toFile()
        try {
            var now = 5_000_000L
            val cfg = ReleaseDatesConfig(sparqlUrl = server.url("/sparql").toString(), batchSize = 2)
            val service = ReleaseDateService(defaultHttpClient(), { cfg }, dir, now = { now })
            val keys = listOf("tt0000001", "tt0000002", "tt0000009", "bad key")
            val got = runBlocking { service.load(keys) }
            assertEquals(setOf("tt0000001", "tt0000002"), got.keys)
            assertEquals("2026-01-15", got["tt0000001"]?.date)
            // Три ключа по два за запрос — два запроса; неверный ключ не отправляется
            assertEquals(2, asked.size)
            assertTrue(asked.none { it.contains("bad") })

            // Повторно — из кэша (и после перезапуска), в том числе «не найдено»
            val again = ReleaseDateService(defaultHttpClient(), { cfg }, dir, now = { now })
            assertEquals("2026-02-15", again.cached("tt0000002")?.date)
            runBlocking { again.load(keys) }
            assertEquals(2, asked.size)
            // «Не найдено» спрашиваем снова через 3 дня
            now += 4L * 24 * 3600_000L
            runBlocking { again.load(keys) }
            assertEquals(3, asked.size)
            assertTrue(asked.last().contains("tt0000009") && !asked.last().contains("tt0000001"))

            // Выключено в конфиге — в сеть не ходим
            val off = ReleaseDateService(defaultHttpClient(), { cfg.copy(enabled = false) }, null, now = { now })
            runBlocking { off.load(listOf("tt0000005")) }
            assertEquals(3, asked.size)
        } finally {
            server.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun releaseLabels() {
        val saved = Lang.code
        try {
            Lang.code = "ru"
            assertEquals("фев 2026", releaseShortLabel(2026, 2))
            assertEquals("май 2025", releaseShortLabel(2025, 5))
            assertEquals("2024", releaseShortLabel(2024, null))
            assertNull(releaseShortLabel(null, null))
            assertEquals("12 февраля 2026", releaseFullLabel(2026, 2, 12))
            assertEquals("май 2025", releaseFullLabel(2025, 5, null))
            assertEquals("2024", releaseFullLabel(2024, null, null))
            Lang.code = "uk"
            assertEquals("лют 2026", releaseShortLabel(2026, 2))
            assertEquals("12 лютого 2026", releaseFullLabel(2026, 2, 12))
            assertEquals("травень 2025", releaseFullLabel(2025, 5, null))
        } finally {
            Lang.code = saved
        }
    }
}
