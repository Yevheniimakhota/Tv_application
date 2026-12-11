package com.torrkino.core.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Настройки сети, общие для всего приложения. */
object NetConfig {
    /**
     * «Защищённый DNS» включён: адреса сайтов узнаются у Cloudflare или Google по HTTPS,
     * а не у DNS оператора. Обходит блокировку сайтов через DNS (её используют операторы в Украине).
     */
    @Volatile
    var secureDns: Boolean = false
}

/**
 * Сервис DNS-over-HTTPS с ответами в JSON.
 * bootstrap — IP-адреса самого сервиса: чтобы найти его, не нужен DNS оператора.
 */
data class DohProvider(val name: String, val url: String, val bootstrap: List<String>) {
    val host: String get() = url.toHttpUrl().host
}

val DOH_PROVIDERS = listOf(
    DohProvider("Cloudflare", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1")),
    DohProvider("Google", "https://dns.google/resolve", listOf("8.8.8.8", "8.8.4.4")),
)

/** Сервис DNS-over-HTTPS ответил, что такого адреса нет. */
class DohNoSuchHostException(host: String) : UnknownHostException("$host: адрес не найден (защищённый DNS)")

/** Ни один сервис DNS-over-HTTPS не ответил. */
class DohUnavailableException(host: String, cause: Throwable?) :
    UnknownHostException("$host: защищённый DNS недоступен (${cause?.message ?: "нет ответа"})") {
    init {
        cause?.let { initCause(it) }
    }
}

/**
 * Узнаёт адреса сайтов через DNS-over-HTTPS (сначала Cloudflare, затем Google).
 * Ответы хранятся в памяти по времени жизни записи (от минуты до получаса).
 */
class DohDns(
    private val providers: List<DohProvider> = DOH_PROVIDERS,
    base: OkHttpClient? = null,
    private val now: () -> Long = System::currentTimeMillis,
) : Dns {
    private val http: OkHttpClient = (base ?: OkHttpClient()).newBuilder()
        .dns(BootstrapDns(providers))
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    private class Entry(val addresses: List<InetAddress>, val expiresAt: Long)

    private val cache = ConcurrentHashMap<String, Entry>()

    override fun lookup(hostname: String): List<InetAddress> {
        val host = hostname.lowercase().trimEnd('.')
        literalAddress(host)?.let { return listOf(it) }
        if (host == "localhost") return Dns.SYSTEM.lookup(hostname)
        cache[host]?.let { e ->
            if (e.expiresAt > now()) {
                if (e.addresses.isEmpty()) throw DohNoSuchHostException(host)
                return e.addresses
            }
            cache.remove(host)
        }
        var lastError: Exception? = null
        for (p in providers) {
            try {
                var answer = query(p, host, "A")
                // Нет IPv4 — берём IPv6
                if (answer.status == 0 && answer.addresses.isEmpty()) answer = query(p, host, "AAAA")
                when {
                    answer.addresses.isNotEmpty() -> {
                        cache[host] = Entry(answer.addresses, now() + answer.ttlSeconds.coerceIn(60, 1800) * 1000L)
                        return answer.addresses
                    }
                    answer.status == 3 || answer.status == 0 -> {
                        // NXDOMAIN или пустой ответ: такого адреса нет
                        cache[host] = Entry(emptyList(), now() + 60_000L)
                        throw DohNoSuchHostException(host)
                    }
                    else -> lastError = IOException("${p.name}: DNS status ${answer.status}")
                }
            } catch (e: DohNoSuchHostException) {
                throw e
            } catch (e: IOException) {
                lastError = e
            } catch (e: RuntimeException) {
                lastError = e
            }
        }
        throw DohUnavailableException(host, lastError)
    }

    private fun query(p: DohProvider, host: String, type: String): DohAnswer {
        val url = p.url.toHttpUrl().newBuilder()
            .addQueryParameter("name", host)
            .addQueryParameter("type", type)
            .build()
        val request = Request.Builder().url(url).header("Accept", "application/dns-json").get().build()
        return http.newCall(request).execute().use { r ->
            if (!r.isSuccessful) throw IOException("${p.name}: HTTP ${r.code}")
            parseDohAnswer(host, r.body?.string().orEmpty(), if (type == "AAAA") 28 else 1)
        }
    }

    /** Ответят ли сервисы защищённого DNS (для «Проверки связи»). Вызывать не в главном потоке. */
    fun checkProviders(host: String = "github.com"): List<ProviderCheck> = providers.map { p ->
        val start = now()
        try {
            val a = query(p, host, "A")
            if (a.addresses.isNotEmpty()) ProviderCheck(p, true, null, now() - start)
            else ProviderCheck(p, false, NetProblem.DNS, now() - start)
        } catch (e: Exception) {
            ProviderCheck(p, false, NetErrors.classify(e), now() - start)
        }
    }

    /** Забыть сохранённые адреса (например, после смены сети). */
    fun clear() = cache.clear()

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Ответ DNS-over-HTTPS в JSON (формат Cloudflare и Google одинаковый). */
        fun parseDohAnswer(host: String, body: String, type: Int): DohAnswer {
            val root = json.parseToJsonElement(body).jsonObject
            val status = root["Status"]?.jsonPrimitive?.intOrNull ?: throw IOException("bad DNS answer")
            val answers = root["Answer"]?.jsonArray.orEmpty().map { it.jsonObject }
            val records = answers.filter { it["type"]?.jsonPrimitive?.int == type }
            val addresses = records.mapNotNull { a ->
                val ip = a["data"]?.jsonPrimitive?.content ?: return@mapNotNull null
                literalAddress(ip)?.let { InetAddress.getByAddress(host, it.address) }
            }
            val ttl = records.mapNotNull { it["TTL"]?.jsonPrimitive?.longOrNull }.minOrNull() ?: 300L
            return DohAnswer(status, addresses, ttl.toInt())
        }

        private val ipv4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
        private val ipv6 = Regex("""^[0-9a-fA-F:.]+$""")

        /** Адрес, записанный цифрами (1.2.3.4 или IPv6). Для имён сайтов — null. */
        fun literalAddress(s: String): InetAddress? {
            val v = s.removePrefix("[").removeSuffix("]")
            val looksLikeIp = ipv4.matches(v) || (v.contains(':') && ipv6.matches(v))
            if (!looksLikeIp) return null
            // Для записи цифрами InetAddress не обращается к DNS
            return runCatching { InetAddress.getByName(v) }.getOrNull()
        }
    }
}

data class ProviderCheck(val provider: DohProvider, val ok: Boolean, val problem: NetProblem?, val ms: Long)

data class DohAnswer(val status: Int, val addresses: List<InetAddress>, val ttlSeconds: Int)

/** Адреса самих сервисов DNS-over-HTTPS известны заранее, остальное — обычный DNS. */
private class BootstrapDns(providers: List<DohProvider>) : Dns {
    private val known: Map<String, List<String>> = providers.associate { it.host to it.bootstrap }

    override fun lookup(hostname: String): List<InetAddress> {
        val ips = known[hostname.lowercase()]
        if (ips.isNullOrEmpty()) return Dns.SYSTEM.lookup(hostname)
        return ips.map { InetAddress.getByAddress(hostname, InetAddress.getByName(it).address) }
    }
}

/**
 * DNS приложения: обычный DNS оператора или «Защищённый DNS» — по настройке.
 * Если защищённый DNS недоступен, адрес спрашивается у обычного: лучше так, чем без сети.
 */
class SwitchableDns(
    private val secure: Dns,
    private val system: Dns = Dns.SYSTEM,
    private val enabled: () -> Boolean = { NetConfig.secureDns },
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        if (!enabled()) return system.lookup(hostname)
        return try {
            secure.lookup(hostname)
        } catch (e: DohNoSuchHostException) {
            throw e
        } catch (e: UnknownHostException) {
            system.lookup(hostname)
        }
    }
}
