package com.torrkino.core

import com.torrkino.core.catalog.FilmRef
import com.torrkino.core.catalog.RatingService
import com.torrkino.core.catalog.RatingsConfig
import com.torrkino.core.catalog.parseCatalogConfig
import com.torrkino.core.catalog.ratingLabel
import com.torrkino.core.net.defaultHttpClient
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Оценки фильмов: Кинопоиск, IMDb, Rotten Tomatoes. */
class RatingsTest {
    @Test
    fun kinopoiskXml() {
        val r = assertNotNull(
            RatingService.parseKinopoiskXml(
                """<?xml version="1.0" encoding="utf-8"?><rating><kp_rating num_vote="804512">8.592</kp_rating><imdb_rating num_vote="2234567">8.70</imdb_rating></rating>""",
            ),
        )
        assertEquals(8.592, r.kp)
        assertEquals(804512, r.kpVotes)
        assertEquals(8.7, r.imdb)
        assertEquals(2234567, r.imdbVotes)
        assertEquals("8.6", ratingLabel(r.kp!!))
        // Оценок ещё нет / слишком мало голосов
        val fresh = assertNotNull(RatingService.parseKinopoiskXml("""<rating><kp_rating num_vote="0">0</kp_rating><imdb_rating num_vote="3">9.9</imdb_rating></rating>"""))
        assertTrue(fresh.isEmpty)
        // Нет фильма (404) — пусто; не XML (страница проверки) — не ответ
        assertTrue(RatingService.parseKinopoiskXml("")!!.isEmpty)
        assertNull(RatingService.parseKinopoiskXml("<html><body>captcha</body></html>"))
        // Только Кинопоиск
        val kpOnly = assertNotNull(RatingService.parseKinopoiskXml("<rating><kp_rating num_vote=\"120\">6,5</kp_rating></rating>"))
        assertEquals(6.5, kpOnly.kp)
        assertNull(kpOnly.imdb)
    }

    @Test
    fun cinemeta() {
        assertEquals(7.5, RatingService.parseCinemetaRating("""{"meta":{"id":"tt1","imdbRating":"7.5","name":"X"}}"""))
        assertNull(RatingService.parseCinemetaRating("""{"meta":{"id":"tt1","imdbRating":""}}"""))
        assertNull(RatingService.parseCinemetaRating("""{"meta":null}"""))
        assertNull(RatingService.parseCinemetaRating("""{}"""))
        assertNull(RatingService.parseCinemetaRating("oops"))
    }

    @Test
    fun wikidata() {
        val json = """
            {"results":{"bindings":[
              {"key":{"value":"tt0133093"},"imdb":{"value":"tt0133093"},"kp":{"value":"301"},
               "score":{"value":"83%"},"method":{"value":"Tomatometer score"},"rank":{"value":"http://wikiba.se/ontology#NormalRank"},"when":{"value":"2020-01-01T00:00:00Z"}},
              {"key":{"value":"tt0133093"},"imdb":{"value":"tt0133093"},"kp":{"value":"301"},
               "score":{"value":"88%"},"method":{"value":"Tomatometer score"},"rank":{"value":"http://wikiba.se/ontology#NormalRank"},"when":{"value":"2023-05-01T00:00:00Z"}},
              {"key":{"value":"tt0133093"},"imdb":{"value":"tt0133093"},"kp":{"value":"301"},
               "score":{"value":"85%"},"method":{"value":"audience score"},"rank":{"value":"http://wikiba.se/ontology#NormalRank"}},
              {"key":{"value":"tt0133093"},"imdb":{"value":"tt0133093"},"kp":{"value":"301"},
               "score":{"value":"7.7/10"},"method":{"value":"Rotten Tomatoes average rating"},"rank":{"value":"http://wikiba.se/ontology#NormalRank"}},
              {"key":{"value":"258687"},"imdb":{"value":"tt0816692"},"kp":{"value":"258687"},
               "score":{"value":"73%"},"rank":{"value":"http://wikiba.se/ontology#PreferredRank"}},
              {"key":{"value":"258687"},"imdb":{"value":"tt0816692"},"kp":{"value":"258687"},
               "score":{"value":"72%"},"rank":{"value":"http://wikiba.se/ontology#NormalRank"},"when":{"value":"2024-01-01T00:00:00Z"}},
              {"key":{"value":"tt9999999"},"kp":{"value":"5555"}}
            ]}}
        """.trimIndent()
        val w = RatingService.parseWikidata(json)
        // Самая свежая оценка критиков; зрители и средний балл — нет
        assertEquals(88, w["tt0133093"]?.rt)
        assertEquals("301", w["tt0133093"]?.kp)
        // Предпочтительная — важнее свежей
        assertEquals(73, w["258687"]?.rt)
        assertEquals("tt0816692", w["258687"]?.imdb)
        // Есть только ID Кинопоиска
        assertNull(w["tt9999999"]?.rt)
        assertEquals("5555", w["tt9999999"]?.kp)
        assertTrue(RatingService.parseWikidata("not json").isEmpty())

        val q = RatingService.buildWikidataQuery(listOf("tt0133093", "258687", "tt\" } DROP"))
        assertTrue(q.contains("VALUES ?key { \"tt0133093\" } ?film wdt:P345 ?key"), q)
        assertTrue(q.contains("VALUES ?key { \"258687\" } ?film wdt:P2603 ?key"), q)
        assertTrue(q.contains("pq:P447 wd:Q105584"), q)
        assertTrue("DROP" !in q, q)
        assertTrue("wd:Q1 ;" !in RatingService.buildWikidataQuery(listOf("tt0133093"), "Q1 } DROP"))
    }

    @Test
    fun loadAndCache() {
        val asked = ConcurrentLinkedQueue<String>()
        val queries = ConcurrentLinkedQueue<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                asked += path.substringBefore('?')
                return when {
                    path.startsWith("/sparql") -> {
                        queries += request.requestUrl?.queryParameter("query") ?: ""
                        MockResponse().setBody(
                            """{"results":{"bindings":[
                              {"key":{"value":"tt0133093"},"imdb":{"value":"tt0133093"},"kp":{"value":"301"},"score":{"value":"83%"}},
                              {"key":{"value":"tt0816692"},"imdb":{"value":"tt0816692"}}
                            ]}}""",
                        )
                    }
                    path == "/kp/301.xml" -> MockResponse().setBody("""<rating><kp_rating num_vote="900000">8.5</kp_rating><imdb_rating num_vote="2000000">8.7</imdb_rating></rating>""")
                    path == "/kp/4444.xml" -> MockResponse().setBody("""<rating><kp_rating num_vote="50">6.1</kp_rating></rating>""")
                    path == "/meta/movie/tt0816692.json" -> MockResponse().setBody("""{"meta":{"imdbRating":"8.7"}}""")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        val dir = Files.createTempDirectory("ratings").toFile()
        try {
            val cfg = RatingsConfig(
                kinopoiskUrl = server.url("/kp/{id}.xml").toString().replace("%7B", "{").replace("%7D", "}"),
                imdbUrl = server.url("/meta/{type}/{id}.json").toString().replace("%7B", "{").replace("%7D", "}"),
            )
            var t = 1_000_000L
            val service = RatingService(defaultHttpClient(), { cfg }, { server.url("/sparql").toString() }, dir, now = { t })
            val films = listOf(
                // Только IMDb на странице раздачи: ID Кинопоиска — из Wikidata
                FilmRef("tt0133093", null),
                // Только Кинопоиск
                FilmRef(null, "4444"),
                // Нет на Кинопоиске: IMDb — из Cinemeta
                FilmRef("tt0816692", null),
                FilmRef("bad\"id", null),
            )
            val r = runBlocking { service.load(films) }
            assertEquals(8.5, r["tt0133093"]?.kp)
            assertEquals(8.7, r["tt0133093"]?.imdb)
            assertEquals(83, r["tt0133093"]?.rt)
            assertEquals(6.1, r["4444"]?.kp)
            assertEquals(50, r["4444"]?.kpVotes)
            assertNull(r["4444"]?.imdb) // IMDb ID неизвестен
            assertEquals(8.7, r["tt0816692"]?.imdb)
            assertNull(r["tt0816692"]?.kp)
            assertEquals(3, r.size)
            assertEquals(8.5, r["tt0133093"]?.main(preferImdb = false))
            assertEquals(8.7, r["tt0133093"]?.main(preferImdb = true))
            // Одним запросом в Wikidata на все фильмы
            assertEquals(1, queries.size)
            assertTrue(queries.first().contains("tt0133093") && queries.first().contains("4444"), queries.first())

            // Второй раз — из кэша, и после перезапуска тоже
            asked.clear()
            runBlocking { service.load(films) }
            val again = RatingService(defaultHttpClient(), { cfg }, { server.url("/sparql").toString() }, dir, now = { t })
            assertEquals(8.5, again.cached("tt0133093")?.kp)
            assertEquals(8.7, runBlocking { again.load(films) }["tt0816692"]?.imdb)
            assertTrue(asked.isEmpty(), asked.toString())

            // Через 4 дня — спрашиваем снова
            t += 4L * 24 * 3600_000L
            runBlocking { again.load(films.take(1)) }
            assertTrue("/kp/301.xml" in asked)
        } finally {
            server.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun unreachableSiteSkipped() {
        val asked = ConcurrentLinkedQueue<String>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                asked += path
                return when {
                    // Кинопоиск заблокирован: соединение обрывается
                    path.startsWith("/kp/") -> MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                    path.startsWith("/meta/") -> MockResponse().setBody("""{"meta":{"imdbRating":"7.1"}}""")
                    else -> MockResponse().setResponseCode(500)
                }
            }
        }
        server.start()
        try {
            val cfg = RatingsConfig(
                kinopoiskUrl = server.url("/kp/{id}.xml").toString().replace("%7B", "{").replace("%7D", "}"),
                imdbUrl = server.url("/meta/{type}/{id}.json").toString().replace("%7B", "{").replace("%7D", "}"),
                wikidata = false,
                parallel = 1,
            )
            val service = RatingService(defaultHttpClient(), { cfg }, { "" }, null)
            val films = (1..6).map { FilmRef("tt100000$it", "${700 + it}") }
            val r = runBlocking { service.load(films) }
            // IMDb есть у всех, Кинопоиск после двух отказов больше не спрашивается
            assertEquals(6, r.size)
            assertTrue(r.values.all { it.imdb == 7.1 && it.kp == null })
            // (обрыв соединения OkHttp повторяет сам — считаем разные адреса)
            assertEquals(2, asked.filter { it.startsWith("/kp/") }.distinct().size, asked.toString())
            // Сериал — свой тип в адресе
            runBlocking { service.load(listOf(FilmRef("tt2000001", null, series = true))) }
            assertTrue("/meta/series/tt2000001.json" in asked, asked.toString())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun configHasRatings() {
        val cfg = parseCatalogConfig(File(System.getProperty("torrkino.configDir") ?: "../config", "catalog.json").readText())
        assertTrue(cfg.ratings.enabled)
        assertTrue("{id}" in cfg.ratings.kinopoiskUrl && "{id}" in cfg.ratings.imdbUrl)
    }
}
