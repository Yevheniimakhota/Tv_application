package com.torrkino.core

import com.torrkino.core.net.CheckTarget
import com.torrkino.core.net.CheckVerdict
import com.torrkino.core.net.ConnectionChecker
import com.torrkino.core.net.DohDns
import com.torrkino.core.net.DohNoSuchHostException
import com.torrkino.core.net.DohProvider
import com.torrkino.core.net.DohUnavailableException
import com.torrkino.core.net.NetConfig
import com.torrkino.core.net.NetErrors
import com.torrkino.core.net.NetProblem
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.SwitchableDns
import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.net.stubPageHost
import com.torrkino.core.search.TrackerClient
import com.torrkino.core.search.UserFacingException
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.jsoup.Jsoup
import java.net.ConnectException
import java.net.InetAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun dnsOf(f: (String) -> List<InetAddress>): Dns = object : Dns {
    override fun lookup(hostname: String): List<InetAddress> = f(hostname)
}

/** Защищённый DNS, причины ошибок сети, «Проверка связи», заглушки операторов и трекер Toloka. */
class NetworkTest {
    private lateinit var server: MockWebServer
    private val dohRequests = AtomicInteger()

    @BeforeTest
    fun setUp() {
        NetConfig.secureDns = false
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when (url.encodedPath) {
                    "/dns-query" -> {
                        dohRequests.incrementAndGet()
                        val name = url.queryParameter("name")
                        val type = url.queryParameter("type")
                        when {
                            name == "nxdomain.test" -> MockResponse().setBody("""{"Status":3,"Answer":[]}""")
                            name == "v6only.test" && type == "A" -> MockResponse().setBody("""{"Status":0}""")
                            name == "v6only.test" -> MockResponse().setBody(
                                """{"Status":0,"Answer":[{"name":"v6only.test","type":28,"TTL":300,"data":"2001:db8::1"}]}""",
                            )
                            else -> MockResponse().setBody(
                                """{"Status":0,"Answer":[
                                   {"name":"$name","type":5,"TTL":300,"data":"cdn.$name."},
                                   {"name":"cdn.$name","type":1,"TTL":120,"data":"127.0.0.1"}]}""",
                            )
                        }
                    }
                    "/down/dns-query" -> MockResponse().setResponseCode(503)
                    "/stub" -> MockResponse().setBody("<html>Доступ обмежено відповідно до законодавства</html>")
                    else -> MockResponse().setBody("<html><title>open.test, blocked.test — сайт</title>ok</html>")
                }
            }
        }
        server.start()
    }

    @AfterTest
    fun tearDown() {
        NetConfig.secureDns = false
        server.shutdown()
    }

    private fun provider(path: String = "/dns-query", name: String = "Test") =
        DohProvider(name, server.url(path).toString(), listOf("127.0.0.1"))

    // ------------------------------------------------------------------ DNS-over-HTTPS

    @Test
    fun dohAnswerParsing() {
        val a = DohDns.parseDohAnswer(
            "rutor.info",
            """{"Status":0,"TC":false,"Answer":[{"name":"rutor.info","type":5,"TTL":60,"data":"x.rutor.info."},
               {"name":"x.rutor.info","type":1,"TTL":1726,"data":"193.46.255.29"},
               {"name":"x.rutor.info","type":1,"TTL":900,"data":"193.46.255.30"}]}""",
            1,
        )
        assertEquals(0, a.status)
        assertEquals(listOf("193.46.255.29", "193.46.255.30"), a.addresses.map { it.hostAddress })
        assertEquals("rutor.info", a.addresses.first().hostName)
        assertEquals(900, a.ttlSeconds)
        assertEquals(3, DohDns.parseDohAnswer("x", """{"Status":3}""", 1).status)
    }

    @Test
    fun dohLookupCachesAndHandlesMissingHosts() {
        val dns = DohDns(listOf(provider()))
        assertEquals(listOf("127.0.0.1"), dns.lookup("rutor.info").map { it.hostAddress })
        assertEquals(1, dohRequests.get())
        dns.lookup("RUTOR.info.")
        assertEquals(1, dohRequests.get(), "второй раз — из памяти")

        assertFailsWith<DohNoSuchHostException> { dns.lookup("nxdomain.test") }
        assertEquals("2001:db8:0:0:0:0:0:1", dns.lookup("v6only.test").single().hostAddress)
        // Адреса цифрами и свой компьютер — без запросов
        val before = dohRequests.get()
        assertEquals("10.1.2.3", dns.lookup("10.1.2.3").single().hostAddress)
        dns.lookup("localhost")
        assertEquals(before, dohRequests.get())
    }

    @Test
    fun dohFallsBackToSecondProviderThenGivesUp() {
        val dns = DohDns(listOf(provider("/down/dns-query", "Down"), provider()))
        assertEquals("127.0.0.1", dns.lookup("jacred.su").single().hostAddress)

        val dead = DohDns(listOf(provider("/down/dns-query", "Down")))
        assertFailsWith<DohUnavailableException> { dead.lookup("jacred.su") }
        val checks = dead.checkProviders()
        assertEquals(false, checks.single().ok)
    }

    @Test
    fun switchableDnsUsesSettingAndFallsBackToSystem() {
        val system = dnsOf { host -> listOf(InetAddress.getByAddress(host, byteArrayOf(10, 0, 0, 1))) }
        var on = false
        val dns = SwitchableDns(DohDns(listOf(provider())), system) { on }
        assertEquals("10.0.0.1", dns.lookup("rutor.info").single().hostAddress)
        on = true
        assertEquals("127.0.0.1", dns.lookup("rutor.info").single().hostAddress)
        // Защищённый DNS не отвечает — обычный
        val broken = SwitchableDns(DohDns(listOf(provider("/down/dns-query"))), system) { true }
        assertEquals("10.0.0.1", broken.lookup("rutor.info").single().hostAddress)
        // Защищённый DNS говорит «такого адреса нет» — верим ему
        assertFailsWith<DohNoSuchHostException> { dns.lookup("nxdomain.test") }
    }

    // ------------------------------------------------------------------ причины ошибок

    @Test
    fun errorClassification() {
        assertEquals(NetProblem.DNS, NetErrors.classify(UnknownHostException("Unable to resolve host \"rutor.info\"")))
        assertEquals(NetProblem.TIMEOUT, NetErrors.classify(SocketTimeoutException("timeout")))
        assertEquals(NetProblem.TIMEOUT, NetErrors.classify(ConnectException("Failed to connect to rutor.info/1.2.3.4:443").apply { initCause(SocketTimeoutException("connect timed out")) }))
        assertEquals(NetProblem.REFUSED, NetErrors.classify(ConnectException("Failed to connect to rutor.info/1.2.3.4:443")))
        assertEquals(NetProblem.RESET, NetErrors.classify(SocketException("Connection reset")))
        assertEquals(NetProblem.RESET, NetErrors.classify(SSLHandshakeException("Read error: ssl=0x7b: I/O error during system call, Connection reset by peer")))
        assertEquals(NetProblem.SUBSTITUTED, NetErrors.classify(SSLPeerUnverifiedException("Hostname rutor.info not verified")))
        assertEquals(
            NetProblem.SUBSTITUTED,
            NetErrors.classify(SSLHandshakeException("java.security.cert.CertPathValidatorException: Trust anchor for certification path not found.").apply { initCause(CertPathValidatorException("Trust anchor for certification path not found.")) }),
        )
        assertEquals(NetProblem.DOH_DOWN, NetErrors.classify(DohUnavailableException("rutor.info", null)))
    }

    @Test
    fun explanationsGiveAdvice() {
        val dns = NetErrors.explain(UnknownHostException("rutor.info"))
        assertTrue("заблокирован" in dns && "Защищённый DNS" in dns, dns)
        val reset = NetErrors.explain(SocketException("Connection reset"))
        assertTrue("Защищённый DNS" in reset && "VPN" in reset, reset)
        NetConfig.secureDns = true
        val withDoh = NetErrors.explain(SocketException("Connection reset"))
        assertTrue("VPN" in withDoh && "Защищённый" !in withDoh, withDoh)
        assertTrue("Выключите" in NetErrors.explain(DohUnavailableException("x", null)))
    }

    @Test
    fun stubPagesOnPlainHttpAreRecognised() {
        val rutor = listOf("https://rutor.info", "https://rutor.is", "http://rutor.info")
        // Перевели на страницу оператора
        assertEquals("blocked.kyivstar.ua", stubPageHost("http://rutor.info/top", "http://blocked.kyivstar.ua/", "<html></html>", rutor))
        // Отдали чужую страницу по тому же адресу
        assertNotNull(stubPageHost("http://rutor.info/top", "http://rutor.info/top", "<html>Доступ обмежено</html>", rutor))
        // Настоящая страница сайта и переход на другое зеркало — не подмена
        assertNull(stubPageHost("http://rutor.info/top", "http://rutor.info/top", "<a href='/'>RUTOR.info</a>", rutor))
        assertNull(stubPageHost("http://rutor.info/top", "https://rutor.is/top", "rutor", rutor))
        // Шифрованный адрес не подменить
        assertNull(stubPageHost("https://rutor.info/top", "https://other.example/", "", rutor))
        // Похожие названия зеркал (jacred.su → jac.red) — то же самое
        assertTrue(!ConnectionChecker.isForeignRedirect("jacred.su", "jac.red", listOf("https://jacred.su")))
        assertTrue(!ConnectionChecker.isForeignRedirect("rutor.info", "www.rutor.info", emptyList()))
        assertTrue(!ConnectionChecker.isForeignRedirect("jacred.su", "jac-red.ru", emptyList()))
        assertTrue(ConnectionChecker.isForeignRedirect("rutor.info", "warning.rt.ru", emptyList()))
        assertTrue(ConnectionChecker.isForeignRedirect("toloka.to", "blocked.kyivstar.ua", listOf("https://toloka.to")))
    }

    // ------------------------------------------------------------------ «Проверка связи»

    /** DNS оператора: «заблокированные» адреса не находит, остальные ведут на тестовый сервер. */
    private val operatorDns = dnsOf { host ->
        if (host.startsWith("blocked")) throw UnknownHostException("Unable to resolve host \"$host\"")
        listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
    }
    private val secureDns = dnsOf { host -> listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1))) }

    @Test
    fun checkerTellsWhenSecureDnsHelps() = runBlocking {
        val checker = ConnectionChecker(defaultHttpClient(), secureDns, operatorDns, timeoutSeconds = 3)
        val port = server.port
        val results = checker.check(
            listOf(
                CheckTarget("ok", "g", "Открытый", listOf("http://open.test:$port/")),
                CheckTarget("dns", "g", "Через DNS", listOf("http://blocked.test:$port/")),
                CheckTarget("stub", "g", "Заглушка", listOf("http://stubbed.test:$port/stub")),
                CheckTarget("mirror", "g", "Зеркала", listOf("http://blocked.test:$port/", "http://open.test:$port/")),
            ),
        ).associateBy { it.target.id }
        assertEquals(CheckVerdict.OK, results.getValue("ok").verdict)
        val dns = results.getValue("dns")
        assertEquals(CheckVerdict.NEEDS_SECURE_DNS, dns.verdict)
        assertEquals(NetProblem.DNS, dns.urls.single().system.problem)
        assertTrue("Защищённый DNS" in dns.summary, dns.summary)
        // Страница без названия сайта вместо сайта — заглушка, DNS не поможет
        val stub = results.getValue("stub")
        assertEquals(NetProblem.REDIRECT, stub.urls.single().system.problem)
        assertEquals(CheckVerdict.BLOCKED, stub.verdict)
        // Одно зеркало открылось — сайт работает
        assertEquals(CheckVerdict.OK, results.getValue("mirror").verdict)

        NetConfig.secureDns = true
        assertEquals(CheckVerdict.OK_WITH_SECURE_DNS, dns.verdict)
    }

    @Test
    fun trackerErrorSaysSiteIsBlocked() = runBlocking {
        val jar = PersistentCookieJar()
        val http = defaultHttpClient(jar, dns = operatorDns)
        val def = TestConfigs.tracker("rutor").copy(mirrors = listOf("http://blocked-one.test:${server.port}", "http://blocked-two.test:${server.port}"))
        val client = TrackerClient(def, http, jar, { TestConfigs.parser }, { null })
        val e = assertFailsWith<UserFacingException> { client.search("Дюна") }
        assertTrue(e.message!!.startsWith("Rutor: сайт недоступен — похоже, заблокирован вашим оператором"), e.message)
        assertTrue("Защищённый DNS" in e.message!!, e.message)

        // Зеркало без шифрования отдаёт заглушку оператора — тоже блокировка, а не «ничего не найдено»
        val stub = TestConfigs.tracker("rutor").copy(mirrors = listOf("http://stubbed.test:${server.port}/stub"))
        val c2 = TrackerClient(stub, defaultHttpClient(jar, dns = operatorDns), jar, { TestConfigs.parser }, { null })
        val e2 = assertFailsWith<UserFacingException> { c2.search("Дюна") }
        assertTrue("чужая страница" in e2.message!!, e2.message)
    }

    // ------------------------------------------------------------------ Toloka

    @Test
    fun tolokaResultsAreParsed() {
        val def = TestConfigs.tracker("toloka")
        assertEquals("uk", def.language)
        assertTrue(def.requiresLogin)
        val client = TrackerClient(def, defaultHttpClient(), PersistentCookieJar(), { TestConfigs.parser }, { null })
        // Таблица результатов tracker.php (как на сайте: 13 колонок)
        val html = """
            <html><body><table class="forumline">
            <tr><th>Стат</th><th>Форум</th><th>Тема</th><th>Автор</th><th>П</th><th>Торент</th><th>Розмір</th><th>Ч</th><th>Завантажень</th><th>S</th><th>L</th><th>?</th><th>Додано</th></tr>
            <tr class="prow1">
              <td><img src="images/icon.gif"></td>
              <td><a href="tracker.php?f=16">Фільми HD українською</a></td>
              <td><a class="genmed" href="t123456"><b>Дюна: Частина друга / Dune: Part Two (2024) 2160p UHD HDR Ukr/Eng</b></a></td>
              <td><a href="u1">автор</a></td><td>2</td>
              <td><a href="download.php?id=777">[DL]</a></td>
              <td>21.4 GB</td><td>0</td><td>1520</td>
              <td><b>156</b></td><td><b>7</b></td><td></td><td>2024-05-12</td>
            </tr>
            <tr class="prow2">
              <td></td><td><a href="tracker.php?f=32">Серіали</a></td>
              <td><a href="t999">Чекає модерації (2025)</a></td>
              <td></td><td></td><td></td><td>1 GB</td><td></td><td></td><td><b></b></td><td><b>0</b></td><td></td><td></td>
            </tr>
            </table></body></html>
        """.trimIndent()
        val results = client.parseResults(Jsoup.parse(html, "https://toloka.to/tracker.php?nm=dune"))
        val r = results.first()
        assertEquals("Дюна: Частина друга / Dune: Part Two (2024) 2160p UHD HDR Ukr/Eng", r.title)
        assertEquals("https://toloka.to/t123456", r.detailsUrl)
        assertEquals("https://toloka.to/download.php?id=777", r.torrentUrl)
        assertEquals(156, r.seeders)
        assertEquals(7, r.leechers)
        assertTrue(r.sizeBytes!! > 20L * 1024 * 1024 * 1024)
        assertTrue("uk" in r.info.languages, "озвучка с Toloka — украинская: ${r.info.languages}")
        assertTrue("original" !in r.info.voiceIds)
    }
}
