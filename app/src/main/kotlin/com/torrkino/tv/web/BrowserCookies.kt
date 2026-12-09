package com.torrkino.tv.web

import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import com.torrkino.core.net.PersistentCookieJar
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONTokener

/** Обмен cookie между встроенным браузером (WebView) и хранилищем запросов приложения. */
object BrowserCookies {
    private const val KEEP_MS = 30L * 24 * 3600_000

    /** Передать браузеру cookie сайта (например, сессию входа), чтобы он открыл страницу как приложение. */
    fun toWebView(jar: PersistentCookieJar, url: String) {
        val u = url.toHttpUrlOrNull() ?: return
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        jar.cookiesFor(u).forEach { c -> cm.setCookie(url, c.toString()) }
        cm.flush()
    }

    /** Забрать cookie сайта из браузера: cf_clearance после проверки, сессию после входа. */
    fun fromWebView(jar: PersistentCookieJar, url: String) {
        val u = url.toHttpUrlOrNull() ?: return
        val raw = CookieManager.getInstance().getCookie(url) ?: return
        val domain = u.host.removePrefix("www.")
        val expires = System.currentTimeMillis() + KEEP_MS
        val cookies = raw.split(';').mapNotNull { part ->
            val i = part.indexOf('=')
            if (i <= 0) return@mapNotNull null
            runCatching {
                Cookie.Builder()
                    .name(part.substring(0, i).trim())
                    .value(part.substring(i + 1).trim())
                    .domain(domain)
                    .path("/")
                    .expiresAt(expires)
                    .apply { if (u.isHttps) secure() }
                    .build()
            }.getOrNull()
        }
        if (cookies.isNotEmpty()) jar.putAll(u, cookies)
    }

    /** Есть ли у браузера cookie с таким именем для адреса. */
    fun has(url: String, name: String): Boolean =
        CookieManager.getInstance().getCookie(url)?.split(';')?.any { part ->
            val i = part.indexOf('=')
            i > 0 && part.substring(0, i).trim() == name && part.substring(i + 1).isNotBlank()
        } == true

    /** Общие настройки встроенного браузера: JavaScript и cookie нужны для проверки Cloudflare. */
    fun setup(web: WebView) {
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            mediaPlaybackRequiresUserGesture = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
    }

    /** Ответ evaluateJavascript — JSON-значение; строку достаём из него. */
    fun jsString(raw: String?): String? = runCatching { JSONTokener(raw ?: return null).nextValue() as? String }.getOrNull()

    /**
     * Что сейчас на странице: "wait" — ещё грузится, "challenge" — проверка Cloudflare,
     * иначе "ok" и HTML страницы после символа '|'.
     */
    const val PAGE_STATE_JS = """(function(){
var d=document,h=d.documentElement?d.documentElement.outerHTML:'';
if(location.href==='about:blank'||d.readyState==='loading')return 'wait|';
if(window._cf_chl_opt||/<title>\s*(Just a moment|Один момент|Attention Required)/i.test(h))return 'challenge|';
return 'ok|'+h;})()"""
}
