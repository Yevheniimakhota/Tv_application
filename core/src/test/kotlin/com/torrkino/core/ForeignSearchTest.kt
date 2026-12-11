package com.torrkino.core

import com.torrkino.core.config.FieldRule
import com.torrkino.core.config.ResultFields
import com.torrkino.core.config.SearchDefinition
import com.torrkino.core.config.TrackerDefinition
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.search.SearchService
import com.torrkino.core.search.TrackerClient
import com.torrkino.core.util.deriveOriginalTitle
import com.torrkino.core.util.splitReleaseTitle
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Зарубежные трекеры ищут по оригинальному названию, которое находят русские. */
class ForeignSearchTest {
    private lateinit var server: MockWebServer
    private val foreignBodies = CopyOnWriteArrayList<String>()
    private val ukQueries = CopyOnWriteArrayList<String>()
    private var ruTitles = listOf(
        "Интерстеллар / Interstellar (2014) BDRip 1080p | D, P",
        "Интерстеллар / Interstellar (Кристофер Нолан / Christopher Nolan) [2014, США, фантастика, BDRip 720p] Dub",
        "Интерстеллар: Наука / The Science of Interstellar (2015) WEB-DL",
    )

    @BeforeTest
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                return when {
                    path.startsWith("/ru") -> {
                        val rows = ruTitles.mapIndexed { i, t ->
                            """{"name":"$t","hash":"${"%040x".format(i + 1)}","s":${10 + i}}"""
                        }
                        MockResponse().setBody("""{"list":[${rows.joinToString(",")}]}""")
                    }
                    path.startsWith("/uk") -> {
                        ukQueries += request.requestUrl!!.queryParameter("q")!!
                        MockResponse().setBody(
                            """{"list":[{"name":"Інтерстеллар / Interstellar (2014) 2160p Ukr/Eng","hash":"${"%040x".format(77)}","s":40}]}""",
                        )
                    }
                    path.startsWith("/en") && request.method == "POST" -> {
                        foreignBodies += request.body.readUtf8()
                        MockResponse().setBody(
                            """{"hits":[{"title":"Interstellar (2014) [2160p] [4K] [HDR]","hash":"${"%040x".format(99)}","s":900},""" +
                                """{"title":"Interstellar 2014 1080p BluRay RUS ENG","hash":"${"%040x".format(1)}","s":5}]}""",
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @AfterTest
    fun tearDown() = server.shutdown()

    private fun def(id: String, language: String, search: SearchDefinition) = TrackerDefinition(
        id = id, name = id.uppercase(), mirrors = listOf(server.url("/").toString()), language = language, search = search,
    )

    private val fields = ResultFields(
        title = FieldRule("name"),
        magnet = FieldRule("hash", format = "magnet:?xt=urn:btih:{value}"),
        seeders = FieldRule("s"),
    )

    private fun service(withUk: Boolean): SearchService {
        if (!withUk) return service()
        val jar = PersistentCookieJar()
        val http = defaultHttpClient(jar)
        val ru = def("ru", "ru", SearchDefinition(type = "json", path = "/ru?q={query}", rows = "list", fields = fields))
        val uk = def("toloka", "uk", SearchDefinition(type = "json", path = "/uk?q={query}", rows = "list", fields = fields))
        val clients = listOf(ru, uk).map { TrackerClient(it, http, jar, { TestConfigs.parser }, { null }) }
        return SearchService({ clients })
    }

    @Test
    fun ukrainianTrackerGetsUkrainianOrOriginalTitle() = runBlocking {
        // Украинский запрос — как есть
        val out = service(withUk = true).search("Інтерстеллар", null)
        assertEquals("Інтерстеллар", ukQueries.single())
        val r = out.results.first { it.trackerId == "toloka" }
        assertTrue("uk" in r.info.languages, "${r.info.languages}")
        assertTrue("original" !in r.info.voiceIds)
        // Русский запрос — по оригинальному названию из русских результатов
        ukQueries.clear()
        service(withUk = true).search("Интерстеллар", null)
        assertEquals("Interstellar", ukQueries.single())
        // Оригинального названия нет — ищем как есть, а не пропускаем
        ukQueries.clear()
        ruTitles = listOf("Мастер и Маргарита (2024) WEB-DL 1080p")
        service(withUk = true).search("Мастер и Маргарита", null)
        assertEquals("Мастер и Маргарита", ukQueries.single())
    }

    private fun service(): SearchService {
        val jar = PersistentCookieJar()
        val http = defaultHttpClient(jar)
        val ru = def("ru", "ru", SearchDefinition(type = "json", path = "/ru?q={query}", rows = "list", fields = fields))
        val en = def(
            "en", "en",
            SearchDefinition(
                type = "json", method = "POST", path = "/en",
                body = """{"query":"{query}","size":10}""",
                rows = "hits", fields = fields.copy(title = FieldRule("title")),
            ),
        )
        val clients = listOf(ru, en).map { TrackerClient(it, http, jar, { TestConfigs.parser }, { null }) }
        return SearchService({ clients })
    }

    @Test
    fun foreignTrackerGetsOriginalTitle() = runBlocking {
        val out = service().search("интерстеллар", null)
        assertEquals("Interstellar", out.foreignQuery)
        assertEquals(1, foreignBodies.size)
        assertEquals("""{"query":"Interstellar","size":10}""", foreignBodies[0])
        // одинаковый хеш с двух трекеров — одна строка, с бо́льшим числом сидов
        assertEquals(4, out.results.size)
        val en = out.results.first { it.trackerId == "en" }
        assertEquals("Interstellar (2014) [2160p] [4K] [HDR]", en.title)
        assertEquals(setOf("original"), en.info.voiceIds)
        assertTrue(out.statuses.all { it.error == null })
    }

    @Test
    fun altQueryFromCardIsUsedAndJsonEscaped() = runBlocking {
        service().search("Интерстеллар", null, altQuery = "Inter\"stellar")
        assertEquals("""{"query":"Inter\"stellar","size":10}""", foreignBodies.single())
    }

    @Test
    fun latinQueryGoesAsIs() = runBlocking {
        val out = service().search("Dune 2021", null)
        assertNull(out.foreignQuery)
        assertEquals("""{"query":"Dune 2021","size":10}""", foreignBodies.single())
    }

    @Test
    fun noOriginalTitleMeansForeignSkipped() = runBlocking {
        ruTitles = listOf("Мастер и Маргарита (2024) WEB-DL 1080p")
        val out = service().search("Мастер и Маргарита", null)
        assertTrue(foreignBodies.isEmpty())
        val st = out.statuses.first { it.trackerId == "en" }
        assertEquals("нет английского названия", st.note)
        assertEquals(1, out.results.size)
    }

    @Test
    fun titleParts() {
        val a = splitReleaseTitle("Дюна: Часть вторая / Dune: Part Two (2024) WEB-DL 2160p | HDR | D, P")
        assertEquals("Дюна: Часть вторая", a.main)
        assertEquals("Dune: Part Two", a.original)
        assertEquals(2024, a.year)

        val b = splitReleaseTitle("Интерстеллар / Interstellar (Кристофер Нолан / Christopher Nolan) [2014, США, BDRip]")
        assertEquals("Интерстеллар", b.main)
        assertEquals("Interstellar", b.original)
        assertEquals(2014, b.year)

        val c = splitReleaseTitle("Пингвин / The Penguin [S01] (2024) WEB-DL 1080p | LostFilm")
        assertEquals("Пингвин", c.main)
        assertEquals("The Penguin", c.original)
        assertEquals(2024, c.year)

        val d = splitReleaseTitle("Мастер и Маргарита (2024) WEB-DL 1080p")
        assertEquals("Мастер и Маргарита", d.main)
        assertNull(d.original)

        val e = splitReleaseTitle("Пингвин (1 сезон: 1-8 серии из 8) / The Penguin (2024) WEB-DL")
        assertEquals("Пингвин", e.main)
        assertEquals("The Penguin", e.original)

        // Несколько названий: берём последнее латиницей
        val f = splitReleaseTitle("Бойцовский клуб / Бойцовский клуб / Fight Club (1999) BDRip")
        assertEquals("Fight Club", f.original)
    }

    @Test
    fun kinds() {
        assertEquals("series", com.torrkino.core.util.guessKind("Пингвин / The Penguin [S01] (2024) WEB-DL"))
        assertEquals("series", com.torrkino.core.util.guessKind("Тяжелый люкс [01x01-04 из 08] (2026) WEBRip"))
        assertEquals("series", com.torrkino.core.util.guessKind("Пингвин (1 сезон: 1-8 серии из 8) / The Penguin (2024)"))
        assertEquals("series", com.torrkino.core.util.guessKind("The.Penguin.S01E03.1080p.WEB"))
        assertEquals("movie", com.torrkino.core.util.guessKind("Дюна / Dune (2021) BDRip 1080p"))
        assertEquals("movie", com.torrkino.core.util.guessKind("Серебряные коньки (2020) WEB-DL"))
    }

    @Test
    fun deriveOriginal() {
        val titles = listOf(
            "Дюна / Dune (2021) BDRip",
            "Дюна / Dune (2021) WEB-DL 2160p",
            "Дюна: Часть вторая / Dune: Part Two (2024) WEB-DL",
            "Дюна / Dune (1984) BDRip",
            "Чужой / Alien (1979)",
        )
        assertEquals("Dune", deriveOriginalTitle("Дюна", titles))
        assertEquals("Dune", deriveOriginalTitle("дюна 2021", titles))
        assertEquals("Dune: Part Two", deriveOriginalTitle("Дюна: часть вторая", titles))
        assertNull(deriveOriginalTitle("Терминатор", titles))
        // Чаще встречается «Dune: Part One», но «Dune» шире и найдёт обе части
        val many = listOf(
            "Дюна / Dune: Part One (2021) BDRip", "Дюна / Dune: Part One (2021) WEB-DL",
            "Дюна / Dune: Part One (2021) 2160p", "Дюна / Dune (1984) BDRip",
        )
        assertEquals("Dune", deriveOriginalTitle("Дюна", many))
    }
}
