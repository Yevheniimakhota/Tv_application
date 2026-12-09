package com.torrkino.core

import com.torrkino.core.config.FieldRule
import com.torrkino.core.config.LoginDefinition
import com.torrkino.core.config.ResultFields
import com.torrkino.core.config.SearchDefinition
import com.torrkino.core.config.TrackerDefinition
import com.torrkino.core.net.BrowserPage
import com.torrkino.core.net.CLOUDFLARE_COOKIE
import com.torrkino.core.net.ChallengeSolver
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.search.CloudflareChallengeException
import com.torrkino.core.search.Credentials
import com.torrkino.core.search.LoginResult
import com.torrkino.core.search.TrackerClient
import kotlinx.coroutines.test.runTest
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Перегруженные зеркала и проверка браузера Cloudflare — на подставных серверах. */
class CloudflareTest {
    private lateinit var site: MockWebServer
    private lateinit var busy: MockWebServer
    private val browserUa = "Mozilla/5.0 (Linux; Android 12; wv) Chrome/140.0 TestBrowser"

    private val challenge = MockResponse().setResponseCode(403)
        .setHeader("cf-mitigated", "challenge")
        .setBody("<!DOCTYPE html><html><head><title>Just a moment...</title></head><body>" + "x".repeat(600) +
            "<script src='/cdn-cgi/challenge-platform/h/b/orchestrate/chl_page/v1'></script></body></html>")

    private val resultsHtml =
        "<html><body><table><tr class='r'><td><a class='t' href='/topic?id=7'>Дюна (2021) BDRip 1080p</a></td>" +
            "<td class='se'>12</td></tr></table></body></html>"

    @BeforeTest
    fun setUp() {
        busy = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(429).setBody("Too Many Requests")
            }
            start()
        }
        site = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path ?: ""
                    if (path.startsWith("/api")) {
                        return MockResponse().setHeader("Content-Type", "application/json")
                            .setBody("""{"Results":[{"Title":"Дюна (2021) 1080p","MagnetUri":"magnet:?xt=urn:btih:${"a".repeat(40)}","Seeders":5}]}""")
                    }
                    // Пропускает только с cookie проверки и User-Agent того же браузера
                    val passed = request.getHeader("Cookie")?.contains("$CLOUDFLARE_COOKIE=ok") == true &&
                        request.getHeader("User-Agent") == browserUa
                    if (!passed) return challenge
                    return when {
                        path.startsWith("/login.php") -> MockResponse().setResponseCode(200)
                            .addHeader("Set-Cookie", "sess=s1; Path=/").setBody("<html>ok</html>")
                        else -> MockResponse().setBody(resultsHtml)
                    }
                }
            }
            start()
        }
    }

    @AfterTest
    fun tearDown() {
        site.shutdown()
        busy.shutdown()
    }

    private fun mirror(s: MockWebServer) = s.url("/").toString().trimEnd('/')

    private fun htmlDef() = TrackerDefinition(
        id = "rt",
        name = "Трекер",
        requiresLogin = false,
        mirrors = listOf(mirror(site)),
        login = LoginDefinition(
            path = "/login.php",
            fields = mapOf("user" to "{username}", "pass" to "{password}"),
            successCookie = "sess",
        ),
        search = SearchDefinition(
            path = "/search?q={query}",
            rows = "tr.r",
            fields = ResultFields(title = FieldRule("a.t"), details = FieldRule("a.t", attr = "href"), seeders = FieldRule("td.se")),
        ),
    )

    /** Клиент как в приложении: с cookie cf_clearance запросы идут с User-Agent браузера. */
    private fun client(def: TrackerDefinition, solver: ChallengeSolver?): Pair<TrackerClient, PersistentCookieJar> {
        val jar = PersistentCookieJar()
        val http = defaultHttpClient(jar) { url -> if (jar.has(url, CLOUDFLARE_COOKIE)) browserUa else null }
        return TrackerClient(def, http, jar, { TestConfigs.parser }, { null }, solver) to jar
    }

    @Test
    fun overloadedMirrorIsSkipped() = runTest {
        val def = TrackerDefinition(
            id = "jr",
            name = "Jacred",
            mirrors = listOf(mirror(busy), mirror(site)),
            search = SearchDefinition(
                type = "json",
                path = "/api?Query={query}",
                rows = "Results",
                fields = ResultFields(title = FieldRule("Title"), magnet = FieldRule("MagnetUri"), seeders = FieldRule("Seeders")),
            ),
        )
        val found = client(def, null).first.search("дюна")
        assertEquals(1, found.size)
        assertEquals(5, found[0].seeders)
    }

    @Test
    fun challengeWithoutBrowserTellsWhatToDo() = runTest {
        val e = assertFailsWith<CloudflareChallengeException> { client(htmlDef(), null).first.search("дюна") }
        assertTrue(e.message!!.contains("Через браузер"), e.message)

        val login = client(htmlDef(), null).first.login(Credentials("u", "p"))
        assertIs<LoginResult.Failure>(login)
        assertTrue(login.needsBrowser)
    }

    @Test
    fun searchPageComesFromBrowser() = runTest {
        val asked = mutableListOf<String>()
        val solver = ChallengeSolver { url ->
            asked += url
            BrowserPage(url, resultsHtml)
        }
        val found = client(htmlDef(), solver).first.search("дюна")
        assertEquals(1, found.size)
        assertEquals(12, found[0].seeders)
        assertTrue(found[0].detailsUrl!!.endsWith("/topic?id=7"))
        assertTrue(asked.single().contains("/search?q="))
    }

    @Test
    fun loginRetriesWithBrowserCookie() = runTest {
        lateinit var jar: PersistentCookieJar
        val solver = ChallengeSolver { url ->
            val u = url.toHttpUrl()
            jar.putAll(u, listOf(Cookie.Builder().name(CLOUDFLARE_COOKIE).value("ok").domain(u.host).build()))
            BrowserPage(url, "<html>форма входа</html>")
        }
        val (c, j) = client(htmlDef(), solver)
        jar = j
        assertEquals(LoginResult.Success, c.login(Credentials("u", "p")))
        assertTrue(c.hasSession())
        // Дальше поиск идёт без браузера: cookie проверки и тот же User-Agent
        assertEquals(1, c.search("дюна").size)
    }

    @Test
    fun failedBrowserCheckIsReported() = runTest {
        val e = assertFailsWith<CloudflareChallengeException> {
            client(htmlDef(), ChallengeSolver { null }).first.search("дюна")
        }
        assertTrue(e.message!!.contains("проверку браузера"))
    }
}
