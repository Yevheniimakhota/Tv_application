package com.torrkino.core

import com.torrkino.core.catalog.CatalogItem
import com.torrkino.core.catalog.CatalogParser
import com.torrkino.core.catalog.CatalogSection
import com.torrkino.core.catalog.CatalogService
import com.torrkino.core.catalog.MovieDetails
import com.torrkino.core.catalog.Recommender
import com.torrkino.core.catalog.WatchedTitle
import com.torrkino.core.catalog.parseCatalogConfig
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.search.TorrentResult
import com.torrkino.core.util.addedLabel
import com.torrkino.core.util.parseTrackerDate
import java.time.LocalDate
import java.time.ZoneId
import com.torrkino.core.search.TrackerClient
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.jsoup.Jsoup
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Витрина «Главной» по сохранённым страницам Rutor и рекомендации. */
class CatalogTest {
    private val config = parseCatalogConfig(
        File(System.getProperty("torrkino.configDir") ?: "../config", "catalog.json").readText(),
    )
    private val parser = CatalogParser(config)
    private val rutor = run {
        val jar = PersistentCookieJar()
        TrackerClient(TestConfigs.tracker(config.tracker), defaultHttpClient(jar), jar, { TestConfigs.parser }, { null })
    }

    private fun doc(name: String, url: String) =
        Jsoup.parse(requireNotNull(javaClass.getResourceAsStream("/samples/$name")), "UTF-8", url)

    @Test
    fun topSections() {
        val page = doc("rutor_top.html", "https://rutor.info/top")
        val section = config.sections.first { it.id == "top_foreign" }
        val root = assertNotNull(parser.sectionRoot(page, section.header))
        val rows = rutor.parseRows(root, config.rows)
        assertEquals(15, rows.size)
        val items = parser.group(rows, section.kind, TestConfigs.parser.qualityOrder)
        // 15 раздач — 11 разных фильмов (у некоторых по две раздачи: 1080p и 2160p)
        assertEquals(11, items.size)
        val first = items[0]
        assertEquals("Человек с мешком", first.title)
        assertEquals("The Man with the Bag", first.originalTitle)
        assertEquals(2026, first.year)
        assertEquals(2, first.releases)
        assertEquals("2160p", first.bestQuality)
        assertTrue(first.detailsUrl!!.startsWith("https://rutor.info/torrent/"))
        assertEquals("movie:человек с мешком:2026", first.key)
        assertTrue(items.all { it.seeders > 0 })

        // Разбор раздела сериалов страницы /top (ряда на Главной нет, но раздел на странице есть)
        val series = CatalogSection(id = "series", title = "Сериалы", path = "/top", header = "Наши сериалы", kind = "series")
        val sItems = parser.group(
            rutor.parseRows(parser.sectionRoot(page, series.header)!!, config.rows),
            series.kind, TestConfigs.parser.qualityOrder,
        )
        assertEquals("Сталин", sItems[0].title)
        assertEquals(2, sItems[0].releases)
        assertTrue(sItems.none { it.title.contains("[") })

        // Каждый ряд Главной со страницы /top находится
        config.sections.filter { it.path == "/top" }.forEach { s ->
            val r = parser.sectionRoot(page, s.header)
            assertNotNull(r, "нет раздела «${s.header}»")
            assertTrue(rutor.parseRows(r, config.rows).isNotEmpty(), "пустой раздел «${s.header}»")
        }
        // Раздела нет на странице — null, а не чужая таблица
        assertNull(parser.sectionRoot(page, "Такого раздела нет"))
    }

    @Test
    fun details() {
        val d = parser.parseDetails(doc("rutor_details.html", "https://rutor.info/torrent/1113625"), now = 1)
        assertEquals("https://lostpix.com/img/2026-11/08/vszf0k8wjwqefrqc0c8jce5c8.jpg", d.posterUrl)
        assertEquals(listOf("приключения", "триллер", "драма"), d.genres)
        assertTrue(d.description!!.startsWith("Спецназовец в отставке Джеймс Белмонт"))
        assertTrue(d.description!!.endsWith("добраться до цивилизации."))
        assertEquals(6.8, d.rating)
        assertEquals(10, d.votes)
        assertEquals("tt7526136", d.imdbId)
        assertEquals("7077372", d.kinopoiskId)
        val facts = d.facts.associate { it.label to it.value }
        assertEquals("США, Новая Зеландия, Канада", facts["Страна"])
        assertEquals("Дэвид Эйр / David Ayer", facts["Режиссёр"])
        assertEquals("01:41:22", facts["Продолжительность"])
        assertTrue(facts["В ролях"]!!.startsWith("Брэд Питт"))
    }

    private fun item(title: String, seeds: Int, kind: String = "movie") =
        CatalogItem(key = "$kind:${title.lowercase()}:2026", title = title, kind = kind, seeders = seeds, detailsUrl = title)

    @Test
    fun recommendations() {
        val genres = mapOf(
            "Боевик 1" to listOf("боевик", "триллер"),
            "Боевик 2" to listOf("боевик", "триллер", "криминал"),
            "Боевик 3" to listOf("боевик", "фантастика"),
            "Комедия" to listOf("комедия", "мелодрама"),
            "Мультик" to listOf("мультфильм", "комедия", "семейный"),
            "Ужасы" to listOf("ужасы"),
            "Без описания" to emptyList(),
            "Уже видел" to listOf("боевик", "триллер"),
            "Боевик 4" to listOf("триллер", "боевик", "драма"),
        )
        val candidates = genres.keys.mapIndexed { i, t -> item(t, 100 + i * 10) }
        val details = { c: CatalogItem -> MovieDetails(genres = genres[c.title].orEmpty()) }
        val now = 100L * 86_400_000
        val history = listOf(
            WatchedTitle("movie:уже видел:2026", "Уже видел", "movie", listOf("боевик", "триллер"), now - 86_400_000),
            WatchedTitle("movie:старое:2020", "Старое", "movie", listOf("комедия"), now - 200L * 86_400_000),
        )
        val rows = Recommender().recommend(history, candidates, details, now)
        val main = rows.first { it.title == "Рекомендуем вам" }.items.map { it.title }
        // Просмотренное не предлагаем, боевики — выше комедий (комедия смотрелась давно)
        assertTrue("Уже видел" !in main)
        assertEquals(listOf("Боевик 1", "Боевик 2", "Боевик 4"), main.take(3).sorted())
        assertTrue(main.indexOf("Боевик 3") < main.indexOf("Комедия"))
        assertTrue("Без описания" !in main)
        val because = rows.first { it.title == "Потому что вы смотрели «Уже видел»" }.items.map { it.title }
        assertEquals(setOf("Боевик 1", "Боевик 2", "Боевик 4"), because.toSet())
        assertTrue("Боевик 3" !in because) // общий только один жанр из двух

        // Пустая история — пустые рекомендации
        assertTrue(Recommender().recommend(emptyList(), candidates, details, now).isEmpty())
    }

    @Test
    fun recommendationsWithoutRepeatedTitles() {
        val toon = listOf("мультфильм", "комедия")
        val candidates = listOf(
            CatalogItem(key = "series:рик и морти:2026", title = "Рик и Морти", kind = "series", seeders = 500, detailsUrl = "a"),
            CatalogItem(key = "series:рик и морти:2013", title = "Рик и Морти", kind = "series", seeders = 50, detailsUrl = "b"),
            item("Головоломка 2", 300),
            item("Гадкий я 4", 200),
        )
        val details = { _: CatalogItem -> MovieDetails(genres = toon) }
        val now = 100L * 86_400_000
        val history = listOf(WatchedTitle("movie:кролик:2008", "Кролик", "movie", toon, now))
        val rows = Recommender().recommend(history, candidates, details, now)
        assertTrue(rows.isNotEmpty())
        for (row in rows) {
            val titles = row.items.map { it.title }
            assertEquals(titles.distinct(), titles, row.title)
            assertEquals(500, row.items.first { it.title == "Рик и Морти" }.seeders, row.title)
        }
        val similar = Recommender().similar("movie:кролик:2008", "Кролик", toon, candidates, details)
        assertEquals(listOf("Рик и Морти", "Головоломка 2", "Гадкий я 4"), similar.map { it.title })
    }

    @Test
    fun skipShownRows() {
        val html = requireNotNull(javaClass.getResourceAsStream("/samples/rutor_top.html")).readBytes().toString(Charsets.UTF_8)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(html)
        }
        server.start()
        try {
            val foreign = config.sections.first { it.id == "top_foreign" }.header
            val our = "Наши фильмы"
            val cfg = config.copy(
                sections = listOf(
                    CatalogSection(id = "a", title = "A", path = "/top", header = foreign),
                    // Те же фильмы, что в ряду выше: с skipShown ряд пустой и не показывается
                    CatalogSection(id = "dup", title = "Повтор", path = "/top", header = foreign, skipShown = true),
                    // Без skipShown повтор остаётся
                    CatalogSection(id = "same", title = "Тот же", path = "/top", header = foreign),
                    CatalogSection(id = "b", title = "B", path = "/top", header = our, skipShown = true),
                ),
            )
            val jar = PersistentCookieJar()
            val client = TrackerClient(
                TestConfigs.tracker(cfg.tracker).copy(mirrors = listOf(server.url("/").toString())),
                defaultHttpClient(jar), jar, { TestConfigs.parser }, { null },
            )
            val snapshot = runBlocking {
                CatalogService({ cfg }, { client }, { TestConfigs.parser.qualityOrder }, cacheDir = null).rows(force = true)
            }
            assertNull(snapshot.error)
            assertEquals(listOf("a", "same", "b"), snapshot.rows.map { it.id })
            assertEquals(snapshot.rows[0].items.map { it.key }, snapshot.rows[1].items.map { it.key })
            assertTrue(snapshot.rows[2].items.isNotEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun newFilmsRow() {
        val pages = mapOf(
            "/browse/0/1/0/0" to "rutor_new_foreign.html",
            "/browse/0/7/0/0" to "rutor_new_cartoons.html",
        ).mapValues { (_, f) -> requireNotNull(javaClass.getResourceAsStream("/samples/$f")).readBytes().toString(Charsets.UTF_8) }
        val asked = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.path ?: ""
                val html = pages[request.path] ?: return MockResponse().setResponseCode(404)
                return MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(html)
            }
        }
        server.start()
        try {
            // Новые фильмы и мультфильмы — один ряд, первый на Главной
            assertEquals("new_films", config.sections.first().id)
            assertTrue(config.sections.none { it.tab == "new" })
            assertTrue(config.sections.none { "зарубежн" in it.title.lowercase() || "зарубіжн" in (it.titleUk ?: "").lowercase() })
            val cfg = config.copy(sections = config.sections.filter { it.id == "new_films" })
            val jar = PersistentCookieJar()
            val client = TrackerClient(
                TestConfigs.tracker(cfg.tracker).copy(mirrors = listOf(server.url("/").toString())),
                defaultHttpClient(jar), jar, { TestConfigs.parser }, { null },
            )
            // «Сегодня» — день, когда сохранены страницы
            val today = LocalDate.of(2026, 12, 9)
            val now = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() + 12 * 3600_000L
            val snapshot = runBlocking {
                CatalogService({ cfg }, { client }, { TestConfigs.parser.qualityOrder }, cacheDir = null, now = { now }).rows(force = true)
            }
            // Вторая страница фильмов запрошена (здесь её нет — ряд собран из остальных)
            assertTrue("/browse/1/1/0/0" in asked)
            assertTrue("/browse/0/7/0/0" in asked)
            assertNull(snapshot.error)
            val row = snapshot.rows.single()
            assertEquals("new_films", row.id)
            assertTrue(row.home && row.tab == null && row.newReleases)

            val items = row.items
            // Старые фильмы в новых раздачах (1992, 1984...) — не новинки
            assertTrue(items.all { (it.year ?: 0) >= 2025 }, items.map { "${it.title} ${it.year}" }.toString())
            assertTrue(items.size in 25..50, "${items.size}")
            // Порядок — по дате раздачи, от самых свежих; при равной дате — как на сайте
            val days = items.map { parseTrackerDate(it.addedAt)?.toEpochDay() ?: Long.MIN_VALUE }
            assertEquals(days.sortedDescending(), days)
            assertEquals("Али Джи: Кто я?", items.first().title)
            assertEquals("сегодня", addedLabel(items.first().addedAt, today))
            assertTrue(items.none { it.title == "Стукач" })
            // И фильмы, и мультфильмы; мультсериалы — нет
            assertTrue(items.none { it.title.startsWith("Маша и медведь") }, items.map { it.title }.toString())
            assertTrue(items.any { it.title == "Ведьмин лес" })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun addedDates() {
        val today = LocalDate.of(2026, 12, 9)
        assertEquals(LocalDate.of(2026, 12, 9), parseTrackerDate("09\u00a0Дек\u00a026"))
        assertEquals("сегодня", addedLabel("09 Дек 26", today))
        assertEquals("вчера", addedLabel("08 Дек 26", today))
        assertEquals("6 дек", addedLabel("06 Дек 26", today))
        assertEquals("15 мая", addedLabel("15 Май 26", today))
        assertEquals("3 мар", addedLabel("2026-03-03", today))
        assertNull(addedLabel("вчера вечером", today))
        assertNull(addedLabel(null, today))
    }

    @Test
    fun camOnlyFilms() {
        fun r(title: String) = TorrentResult(
            trackerId = "rutor", trackerName = "Rutor", title = title, detailsUrl = "/torrent/${title.hashCode()}",
            magnet = null, torrentUrl = null, sizeBytes = null, seeders = 5, leechers = 0, date = "09 Дек 26", category = null,
            info = TestConfigs.parser.parse(title),
        )
        val items = parser.group(
            listOf(
                r("Новинка / Brand New (2026) CAMRip | Звук с TS"),
                r("Новинка / Brand New (2026) TS 1080p"),
                r("Другая / Other (2026) CAMRip"),
                r("Другая / Other (2026) WEB-DL 1080p"),
            ),
            "movie", TestConfigs.parser.qualityOrder,
        )
        assertEquals(listOf(true, false), items.map { it.camOnly })
        assertEquals("09 Дек 26", items[0].addedAt)
    }

    @Test
    fun cacheFromOlderRulesIsRefreshed() {
        val html = requireNotNull(javaClass.getResourceAsStream("/samples/rutor_top.html")).readBytes().toString(Charsets.UTF_8)
        var requests = 0
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests++
                return MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(html)
            }
        }
        server.start()
        val dir = kotlin.io.path.createTempDirectory("catalog").toFile()
        try {
            val cfg = config.copy(sections = config.sections.filter { it.id == "top_foreign" })
            val jar = PersistentCookieJar()
            val client = TrackerClient(
                TestConfigs.tracker(cfg.tracker).copy(mirrors = listOf(server.url("/").toString())),
                defaultHttpClient(jar), jar, { TestConfigs.parser }, { null },
            )
            // Сохранённая витрина свежая, но собрана по прошлой версии правил (в ней ещё нет новых рядов)
            File(dir, "catalog_rows.json").writeText(
                """{"rows":[{"id":"old","title":"Старый ряд","kind":"movie","home":true,"items":[{"key":"movie:x:2020","title":"X"}]}],""" +
                    """"fetchedAt":${System.currentTimeMillis()}}""",
            )
            val service = CatalogService({ cfg }, { client }, { TestConfigs.parser.qualityOrder }, cacheDir = dir)
            val snap = runBlocking { service.rows() }
            assertEquals(1, requests)
            assertEquals(listOf("top_foreign"), snap.rows.map { it.id })
            assertEquals(cfg.version, snap.configVersion)
            // Теперь кэш по текущим правилам — сеть не нужна
            runBlocking { service.rows() }
            assertEquals(1, requests)
        } finally {
            server.shutdown()
            dir.deleteRecursively()
        }
    }
}
