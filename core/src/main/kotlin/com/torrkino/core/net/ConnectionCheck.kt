package com.torrkino.core.net

import com.torrkino.core.util.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** Почему не открылся сайт. */
enum class NetProblem {
    /** Адрес сайта не найден: так чаще всего блокирует оператор (через DNS). */
    DNS,
    /** Защищённый DNS сам не ответил. */
    DOH_DOWN,
    /** Сайт не ответил вовремя. */
    TIMEOUT,
    /** Соединение оборвали — похоже на блокировку. */
    RESET,
    /** Подключиться не удалось (отказ, нет маршрута). */
    REFUSED,
    /** Вместо сайта отвечает кто-то другой: чужой сертификат. */
    SUBSTITUTED,
    /** Ошибка защищённого соединения. */
    TLS,
    /** Сайт ответил ошибкой HTTP. */
    HTTP,
    /** Сайт перевёл на чужой адрес (часто — страница-заглушка оператора). */
    REDIRECT,
    OTHER,
    ;

    /** Похоже на блокировку оператором, а не на неполадку самого сайта. */
    val looksBlocked: Boolean get() = this == DNS || this == RESET || this == SUBSTITUTED || this == REDIRECT

    /** Причина для людей. */
    val label: String
        get() = when (this) {
            DNS -> tr("адрес сайта не найден (DNS)", "адресу сайту не знайдено (DNS)")
            DOH_DOWN -> tr("защищённый DNS не ответил", "захищений DNS не відповів")
            TIMEOUT -> tr("нет ответа", "немає відповіді")
            RESET -> tr("соединение оборвано", "з'єднання обірвано")
            REFUSED -> tr("не удалось подключиться", "не вдалося підключитися")
            SUBSTITUTED -> tr("подменён сертификат сайта", "підмінено сертифікат сайту")
            TLS -> tr("ошибка защищённого соединения", "помилка захищеного з'єднання")
            HTTP -> tr("сайт ответил ошибкой", "сайт відповів помилкою")
            REDIRECT -> tr("открывается чужая страница", "відкривається чужа сторінка")
            OTHER -> tr("ошибка сети", "помилка мережі")
        }
}

/** Вместо сайта открылась чужая страница (обычно — заглушка оператора о блокировке). */
class BlockPageException(val landed: String) : java.io.IOException("открывается чужая страница: $landed")

object NetErrors {
    /** Разобрать ошибку сети по типу (и по тексту — Android пишет причину в сообщении). */
    fun classify(e: Throwable): NetProblem {
        val chain = generateSequence(e) { it.cause }.take(6).toList()
        val text = chain.joinToString(" ") { (it.message ?: "") }.lowercase()
        return when {
            chain.any { it is BlockPageException } -> NetProblem.REDIRECT
            chain.any { it is DohUnavailableException } -> NetProblem.DOH_DOWN
            chain.any { it is UnknownHostException } -> NetProblem.DNS
            chain.any { it is SSLPeerUnverifiedException } -> NetProblem.SUBSTITUTED
            "reset" in text || "econnreset" in text || "broken pipe" in text ||
                "unexpected end of stream" in text || "connection closed" in text ||
                "connection abort" in text || "eof" in text && chain.any { it is SSLException } -> NetProblem.RESET
            chain.any { it is CertificateException } || "certpath" in text || "trust anchor" in text ||
                "certificate" in text -> NetProblem.SUBSTITUTED
            chain.any { it is SocketTimeoutException } || "timeout" in text || "timed out" in text -> NetProblem.TIMEOUT
            chain.any { it is ConnectException || it is NoRouteToHostException } ||
                "refused" in text || "unreachable" in text || "failed to connect" in text -> NetProblem.REFUSED
            chain.any { it is SSLHandshakeException || it is SSLException } -> NetProblem.TLS
            chain.any { it is InterruptedIOException } -> NetProblem.TIMEOUT
            chain.any { it is SocketException } -> NetProblem.RESET
            else -> NetProblem.OTHER
        }
    }

    /**
     * Понятное объяснение, почему сайт недоступен, с советом.
     * Если похоже на блокировку — подсказка включить «Защищённый DNS» (или VPN, если он уже включён).
     */
    fun explain(e: Throwable?): String {
        if (e == null) return tr("нет ответа", "немає відповіді")
        val p = classify(e)
        val blocked = tr("похоже, заблокирован вашим оператором: ", "схоже, заблоковано вашим оператором: ") + p.label
        return when {
            p == NetProblem.DNS && !NetConfig.secureDns ->
                blocked + tr(". Включите «Защищённый DNS» в Настройках", ". Увімкніть «Захищений DNS» у Налаштуваннях")
            p.looksBlocked && !NetConfig.secureDns ->
                blocked + tr(". Попробуйте «Защищённый DNS» в Настройках или VPN", ". Спробуйте «Захищений DNS» у Налаштуваннях або VPN")
            p.looksBlocked -> blocked + tr(". Поможет VPN", ". Допоможе VPN")
            p == NetProblem.DOH_DOWN ->
                p.label + tr(". Выключите «Защищённый DNS» в Настройках", ". Вимкніть «Захищений DNS» у Налаштуваннях")
            p == NetProblem.TIMEOUT ->
                tr(
                    "не отвечает (так бывает и при блокировке — запустите «Проверку связи» в Настройках)",
                    "не відповідає (так буває і при блокуванні — запустіть «Перевірку зв'язку» в Налаштуваннях)",
                )
            p == NetProblem.OTHER -> p.label + (e.message?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
            else -> p.label
        }
    }
}

/**
 * Заглушка оператора вместо сайта. Подменить можно только адрес без шифрования (http://):
 * оператор перенаправляет на свою страницу или отдаёт её сам. Возвращает, что открылось вместо сайта, или null.
 * siblings — все адреса (зеркала) этого сайта: переход на другое зеркало — не подмена.
 */
fun stubPageHost(requested: String, finalUrl: String, body: String?, siblings: List<String>): String? {
    val req = requested.toHttpUrlOrNull() ?: return null
    // Шифрованный адрес не подменить; свой компьютер или адрес цифрами (тесты, движок) — не сайт
    if (req.isHttps || req.host == "localhost" || DohDns.literalAddress(req.host) != null) return null
    val landed = finalUrl.toHttpUrlOrNull()?.host ?: return null
    if (ConnectionChecker.isForeignRedirect(req.host, landed, siblings)) return landed
    if (landed != req.host) return null
    // Страница самого сайта почти всегда содержит его название (rutor.info → «rutor»)
    val stem = req.host.removePrefix("www.").substringBefore('.')
    if (body != null && stem.length >= 3 && !body.contains(stem, ignoreCase = true)) {
        return req.host + tr(" (чужая страница)", " (чужа сторінка)")
    }
    return null
}

/**
 * Что проверить: один сайт, у которого может быть несколько адресов (зеркал).
 * Сайт работает, если открылся хотя бы один адрес.
 */
data class CheckTarget(
    val id: String,
    val group: String,
    val name: String,
    val urls: List<String>,
    val headers: Map<String, String> = emptyMap(),
    /** Подпись для людей: зачем приложению этот сайт. */
    val purpose: String? = null,
)

/** Одна попытка открыть адрес. */
data class Probe(
    val ok: Boolean,
    val problem: NetProblem? = null,
    val code: Int? = null,
    val detail: String? = null,
    val ms: Long = 0,
) {
    val label: String
        get() = when {
            ok && code != null && code >= 400 -> tr("отвечает (HTTP $code)", "відповідає (HTTP $code)")
            ok -> tr("работает", "працює")
            problem == NetProblem.HTTP && code != null -> "${problem.label} $code"
            problem == NetProblem.REDIRECT && detail != null -> "${problem.label} ($detail)"
            else -> problem?.label ?: tr("ошибка", "помилка")
        }
}

/** Результат по одному адресу: через обычный DNS и через защищённый. */
data class UrlCheck(val url: String, val system: Probe, val secure: Probe?) {
    val host: String get() = url.toHttpUrlOrNull()?.host ?: url

    /** Для людей: адрес без шифрования помечен «http://» (у сайта бывают оба). */
    val label: String get() = if (url.startsWith("http://")) "http://$host" else host
    val ok: Boolean get() = system.ok || secure?.ok == true

    /** Через обычный DNS не открывается, а через защищённый — да: поможет «Защищённый DNS». */
    val secureDnsHelps: Boolean get() = !system.ok && secure?.ok == true
}

enum class CheckVerdict { OK, OK_WITH_SECURE_DNS, NEEDS_SECURE_DNS, BLOCKED, DOWN }

data class TargetCheck(val target: CheckTarget, val urls: List<UrlCheck>) {
    val verdict: CheckVerdict
        get() {
            val systemOk = urls.any { it.system.ok }
            val secureOk = urls.any { it.secure?.ok == true }
            return when {
                systemOk -> CheckVerdict.OK
                secureOk -> if (NetConfig.secureDns) CheckVerdict.OK_WITH_SECURE_DNS else CheckVerdict.NEEDS_SECURE_DNS
                urls.any { it.system.problem?.looksBlocked == true || it.secure?.problem?.looksBlocked == true } -> CheckVerdict.BLOCKED
                else -> CheckVerdict.DOWN
            }
        }

    val ok: Boolean get() = verdict == CheckVerdict.OK || verdict == CheckVerdict.OK_WITH_SECURE_DNS

    /** Итог для людей. */
    val summary: String
        get() = when (verdict) {
            CheckVerdict.OK -> tr("работает", "працює")
            CheckVerdict.OK_WITH_SECURE_DNS -> tr("работает через «Защищённый DNS»", "працює через «Захищений DNS»")
            CheckVerdict.NEEDS_SECURE_DNS ->
                tr("заблокирован через DNS — включите «Защищённый DNS»", "заблоковано через DNS — увімкніть «Захищений DNS»")
            CheckVerdict.BLOCKED -> tr("похоже, заблокирован оператором — нужен VPN", "схоже, заблоковано оператором — потрібен VPN")
            CheckVerdict.DOWN -> tr("не открывается", "не відкривається")
        }
}

/**
 * «Проверка связи»: открывает нужные приложению сайты дважды — через DNS оператора и через
 * «Защищённый DNS» — и объясняет, что не работает и почему.
 */
class ConnectionChecker(
    base: OkHttpClient,
    secureDns: Dns,
    systemDns: Dns = Dns.SYSTEM,
    private val parallel: Int = 6,
    private val timeoutSeconds: Long = 8,
) {
    private fun client(base: OkHttpClient, dns: Dns): OkHttpClient = base.newBuilder()
        .dns(dns)
        // Свои соединения: иначе проверка взяла бы уже открытое соединение и не проверила DNS
        .connectionPool(ConnectionPool(2, 10, TimeUnit.SECONDS))
        .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .callTimeout(timeoutSeconds * 2, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(true)
        .build()

    private val systemClient = client(base, systemDns)
    private val secureClient = client(base, secureDns)

    suspend fun check(targets: List<CheckTarget>, onResult: (TargetCheck) -> Unit = {}): List<TargetCheck> = coroutineScope {
        val gate = Semaphore(parallel)
        targets.map { t ->
            async {
                gate.withPermit {
                    val urls = t.urls.map { url ->
                        async {
                            val sys = async { probe(systemClient, url, t.headers, t.urls) }
                            val sec = async { probe(secureClient, url, t.headers, t.urls) }
                            UrlCheck(url, sys.await(), sec.await())
                        }
                    }.awaitAll()
                    TargetCheck(t, urls).also(onResult)
                }
            }
        }.awaitAll()
    }

    private suspend fun probe(client: OkHttpClient, url: String, headers: Map<String, String>, siblings: List<String>): Probe =
        withContext(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            try {
                val rb = Request.Builder().url(url).get()
                headers.forEach { (k, v) -> rb.header(k, v) }
                client.newCall(rb.build()).execute().use { r ->
                    val ms = System.currentTimeMillis() - start
                    val asked = url.toHttpUrlOrNull()?.host.orEmpty()
                    val landed = r.request.url.host
                    // Адрес без шифрования: не подменил ли оператор страницу
                    val stub = if (url.startsWith("http://")) {
                        stubPageHost(url, r.request.url.toString(), runCatching { r.peekBody(65_536).string() }.getOrNull(), siblings)
                    } else {
                        null
                    }
                    when {
                        stub != null -> Probe(false, NetProblem.REDIRECT, r.code, stub, ms)
                        isForeignRedirect(asked, landed, siblings) -> Probe(false, NetProblem.REDIRECT, r.code, landed, ms)
                        // 451 — «недоступно по требованию закона»
                        r.code == 451 -> Probe(false, NetProblem.REDIRECT, r.code, "HTTP 451", ms)
                        r.code >= 500 && r.code != 503 -> Probe(false, NetProblem.HTTP, r.code, null, ms)
                        // 403/503 бывают у проверки браузера Cloudflare: сайт доступен
                        else -> Probe(true, null, r.code, null, ms)
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Probe(false, NetErrors.classify(e), null, e.message, System.currentTimeMillis() - start)
            }
        }

    companion object {
        /** Перевели на совсем другой сайт (не поддомен и не другое зеркало того же сайта). */
        fun isForeignRedirect(asked: String, landed: String, siblings: List<String>): Boolean {
            if (asked.isEmpty() || landed.equals(asked, ignoreCase = true)) return false
            fun root(h: String) = h.lowercase().removePrefix("www.").split('.').takeLast(2).joinToString(".")
            if (root(asked) == root(landed)) return false
            val mirrorRoots = siblings.mapNotNull { it.toHttpUrlOrNull()?.host }.map(::root).toSet()
            if (root(landed) in mirrorRoots) return false
            // Названия зеркал схожи (jacred.su → jac.red, jac-red.ru): та же основа без точек и дефисов
            fun name(h: String) = root(h).substringBeforeLast('.').replace("-", "")
            fun full(h: String) = root(h).replace("-", "").replace(".", "")
            fun same(a: String, b: String) = name(a) == name(b) ||
                name(a).length >= 4 && full(b).startsWith(name(a)) ||
                name(b).length >= 4 && full(a).startsWith(name(b))
            return !same(asked, landed) && siblings.mapNotNull { it.toHttpUrlOrNull()?.host }.none { same(it, landed) }
        }
    }
}
