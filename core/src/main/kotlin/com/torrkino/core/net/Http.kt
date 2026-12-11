package com.torrkino.core.net

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/** Выполнить запрос OkHttp в корутине. Отмена корутины отменяет запрос. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response) { _, _, _ -> response.close() } else response.close()
        }
    })
}

const val USER_AGENT =
    "Mozilla/5.0 (Linux; Android 11; Android TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"

/**
 * userAgentFor — свой User-Agent для отдельных адресов. Нужен сайтам, где пройдена проверка браузера:
 * cookie cf_clearance действует только с User-Agent того браузера, в котором её получили.
 * dns — откуда узнавать адреса сайтов (обычный DNS или «Защищённый DNS», см. [SwitchableDns]).
 * connectionPool — общий для клиентов приложения: при смене DNS старые соединения закрываются разом.
 */
fun defaultHttpClient(
    cookieJar: CookieJar = CookieJar.NO_COOKIES,
    dns: Dns = Dns.SYSTEM,
    connectionPool: ConnectionPool? = null,
    userAgentFor: ((HttpUrl) -> String?)? = null,
): OkHttpClient =
    OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .dns(dns)
        .apply { if (connectionPool != null) connectionPool(connectionPool) }
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .retryOnConnectionFailure(true)
        .addInterceptor { chain ->
            val req = chain.request()
            val b = req.newBuilder()
            if (req.header("User-Agent") == null) b.header("User-Agent", userAgentFor?.invoke(req.url) ?: USER_AGENT)
            if (req.header("Accept-Language") == null) b.header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.6")
            chain.proceed(b.build())
        }
        .build()

/** Cookie в виде, удобном для сохранения. */
@Serializable
data class StoredCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String = "/",
    val expiresAt: Long = Long.MAX_VALUE,
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
    val hostOnly: Boolean = false,
    val persistent: Boolean = true,
) {
    fun toCookie(): Cookie = Cookie.Builder().apply {
        name(name)
        value(value)
        if (hostOnly) hostOnlyDomain(domain) else domain(domain)
        path(path)
        if (persistent) expiresAt(expiresAt)
        if (secure) secure()
        if (httpOnly) httpOnly()
    }.build()

    companion object {
        fun from(c: Cookie) = StoredCookie(
            name = c.name, value = c.value, domain = c.domain, path = c.path,
            expiresAt = c.expiresAt, secure = c.secure, httpOnly = c.httpOnly,
            hostOnly = c.hostOnly, persistent = c.persistent,
        )
    }
}

/** Куда сохранять cookie между запусками приложения (на ТВ — в настройки приложения). */
interface CookiePersistence {
    fun load(): List<StoredCookie>
    fun save(cookies: List<StoredCookie>)
}

/**
 * Хранилище cookie для всех трекеров. Хранит сессии входа, чтобы не логиниться при каждом поиске.
 */
class PersistentCookieJar(private val persistence: CookiePersistence? = null) : CookieJar {
    private val lock = Any()
    private val cookies = mutableListOf<Cookie>()

    init {
        persistence?.load()?.forEach { sc -> runCatching { cookies += sc.toCookie() } }
        removeExpired()
    }

    private fun removeExpired() {
        val now = System.currentTimeMillis()
        cookies.removeAll { it.expiresAt < now }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        synchronized(lock) {
            for (c in cookies) {
                this.cookies.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
                this.cookies += c
            }
            removeExpired()
            persist()
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> = synchronized(lock) {
        removeExpired()
        cookies.filter { it.matches(url) }
    }

    /** Есть ли cookie с таким именем для адреса. */
    fun has(url: HttpUrl, name: String): Boolean = loadForRequest(url).any { it.name == name && it.value.isNotEmpty() }

    /** Все cookie для адреса (чтобы передать их во встроенный браузер). */
    fun cookiesFor(url: HttpUrl): List<Cookie> = loadForRequest(url)

    /** Сохранить cookie, взятые из встроенного браузера. */
    fun putAll(url: HttpUrl, cookies: List<Cookie>) = saveFromResponse(url, cookies)

    /** Удалить cookie сайта (выход из аккаунта). */
    fun clearFor(host: String) = synchronized(lock) {
        val h = host.removePrefix("www.")
        cookies.removeAll { it.domain.removePrefix(".").let { d -> d == h || d.endsWith(".$h") || h.endsWith(".$d") } }
        persist()
    }

    private fun persist() {
        persistence?.save(cookies.map { StoredCookie.from(it) })
    }
}
