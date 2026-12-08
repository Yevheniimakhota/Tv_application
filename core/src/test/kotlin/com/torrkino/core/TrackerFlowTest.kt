package com.torrkino.core

import com.torrkino.core.config.FieldRule
import com.torrkino.core.config.LoginDefinition
import com.torrkino.core.config.ResolveDefinition
import com.torrkino.core.config.ResultFields
import com.torrkino.core.config.SearchDefinition
import com.torrkino.core.config.TrackerDefinition
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.search.Credentials
import com.torrkino.core.search.LoginRequiredException
import com.torrkino.core.search.LoginResult
import com.torrkino.core.search.PlaySource
import com.torrkino.core.search.SearchService
import com.torrkino.core.search.TrackerClient
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import java.nio.charset.Charset
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Вход, истёкшая сессия, повторный вход, скачивание .torrent — на подставном сервере. */
class TrackerFlowTest {
    private val cp1251 = Charset.forName("windows-1251")
    private lateinit var server: MockWebServer
    private var logins = 0
    private var validSession = "s1"

    @BeforeTest
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: ""
                val loggedIn = request.getHeader("Cookie")?.contains("sess=$validSession") == true
                return when {
                    path.startsWith("/login.php") -> {
                        val body = request.body.readString(cp1251)
                        if (body.contains("user=tester") && body.contains("pass=secret") && body.contains("login=%E2%F5%EE%E4")) {
                            logins++
                            MockResponse().setResponseCode(302).setHeader("Location", "/index")
                                .addHeader("Set-Cookie", "sess=$validSession; Path=/")
                        } else {
                            MockResponse().setBody(html("<div class='err'>Неверный пароль</div><form id='login'></form>"))
                        }
                    }
                    path.startsWith("/index") -> MockResponse().setBody(html("главная"))
                    path.startsWith("/search") -> {
                        if (!loggedIn) MockResponse().setBody(html("<form id='login'></form>"))
                        else {
                            // запрос должен прийти в windows-1251: "дюна" = %E4%FE%ED%E0
                            assertTrue(path.contains("q=%E4%FE%ED%E0"), path)
                            MockResponse().setBody(
                                html(
                                    "<table><tr class='r'><td><a class='t' href='/topic?id=1'>Дюна (2021) BDRip 1080p Dub</a></td>" +
                                        "<td class='s'>10 GB</td><td class='se'>50</td><td><a class='dl' href='/dl?id=1'>dl</a></td></tr></table>",
                                ),
                            )
                        }
                    }
                    path.startsWith("/dl") -> {
                        if (loggedIn) MockResponse().setBody(Buffer().write("d8:announce4:test4:infod4:name4:testee".toByteArray()))
                        else MockResponse().setBody(html("<form id='login'></form>"))
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @AfterTest
    fun tearDown() = server.shutdown()

    private fun html(body: String) = Buffer().write("<html><body>$body</body></html>".toByteArray(cp1251))

    private fun def() = TrackerDefinition(
        id = "test",
        name = "Тест",
        requiresLogin = true,
        mirrors = listOf(server.url("/").toString().trimEnd('/')),
        encoding = "windows-1251",
        login = LoginDefinition(
            path = "/login.php",
            fields = mapOf("user" to "{username}", "pass" to "{password}", "login" to "вход"),
            successCookie = "sess",
            errorSelector = "div.err",
        ),
        search = SearchDefinition(
            path = "/search?q={query}",
            rows = "tr.r",
            loginRequiredSelector = "form#login",
            fields = ResultFields(
                title = FieldRule("a.t"),
                details = FieldRule("a.t", attr = "href"),
                torrentUrl = FieldRule("a.dl", attr = "href"),
                size = FieldRule("td.s"),
                seeders = FieldRule("td.se"),
            ),
        ),
        resolve = ResolveDefinition(preferTorrentFile = true),
    )

    private fun client(creds: Credentials?): TrackerClient {
        val jar = PersistentCookieJar()
        return TrackerClient(def(), defaultHttpClient(jar), jar, { TestConfigs.parser }, { creds })
    }

    @Test
    fun searchLogsInAndRelogsWhenSessionExpires() = runTest {
        val c = client(Credentials("tester", "secret"))
        val first = c.search("дюна")
        assertEquals(1, first.size)
        assertEquals(50, first[0].seeders)
        assertEquals(1, logins)

        // сессия «истекла» на сервере — клиент должен войти заново сам
        validSession = "s2"
        val second = c.search("дюна")
        assertEquals(1, second.size)
        assertEquals(2, logins)

        val src = c.resolve(second[0])
        assertIs<PlaySource.TorrentFile>(src)
        assertTrue(String(src.bytes).startsWith("d8:announce"))
    }

    @Test
    fun wrongPasswordShowsSiteMessage() = runTest {
        val r = client(null).login(Credentials("tester", "wrong"))
        assertIs<LoginResult.Failure>(r)
        assertEquals("Неверный пароль", r.message)
    }

    @Test
    fun noCredentialsMeansLoginRequired() = runTest {
        assertFailsWith<LoginRequiredException> { client(null).search("дюна") }
        val outcome = SearchService({ listOf(client(null)) }).search("дюна", null)
        assertEquals(0, outcome.results.size)
        assertTrue(outcome.statuses.single().needsLogin)
    }
}
