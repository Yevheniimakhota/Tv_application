package com.torrkino.tv.web

import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.torrkino.core.net.CLOUDFLARE_COOKIE
import com.torrkino.core.net.PersistentCookieJar
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONTokener

/** Обмен cookie между встроенным браузером (WebView) и хранилищем запросов приложения. */
object BrowserCookies {
    private const val KEEP_MS = 30L * 24 * 3600_000

    /**
     * Служебные cookie Cloudflare. Сайт выдаёт их каждому клиенту отдельно и сверяет с ним:
     * `__cf_bm`, полученный запросом приложения, во встроенном браузере выглядит как чужой —
     * и проверка «Я не робот» не проходит. Поэтому между приложением и браузером они не переносятся
     * (кроме [CLOUDFLARE_COOKIE] из браузера в приложение — пропуск после проверки).
     */
    fun isCloudflare(name: String): Boolean =
        name == CLOUDFLARE_COOKIE || name == "_cfuvid" || name.startsWith("__cf") || name.startsWith("cf_chl")

    /** Передать браузеру cookie сайта (например, сессию входа), чтобы он открыл страницу как приложение. */
    fun toWebView(jar: PersistentCookieJar, url: String) {
        val u = url.toHttpUrlOrNull() ?: return
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        jar.cookiesFor(u).filterNot { isCloudflare(it.name) }.forEach { c -> cm.setCookie(url, c.toString()) }
        cm.flush()
    }

    /**
     * Убрать из браузера служебные cookie Cloudflare для сайта, кроме пропуска [CLOUDFLARE_COOKIE]
     * (с [withClearance] — и его): так проверка начинается заново, без cookie, испорченных раньше.
     */
    fun clearCloudflare(url: String, withClearance: Boolean = false) {
        val u = url.toHttpUrlOrNull() ?: return
        val cm = CookieManager.getInstance()
        val names = cm.getCookie(url)?.split(';')?.mapNotNull { part ->
            part.substringBefore('=').trim().takeIf { it.isNotEmpty() && isCloudflare(it) }
        }.orEmpty()
        val domains = generateSequence(u.host) { h -> h.substringAfter('.', "").takeIf { it.contains('.') } }.toList()
        for (name in names) {
            if (name == CLOUDFLARE_COOKIE && !withClearance) continue
            // cookie могли поставить и на сам адрес, и на домен (.rutracker.org) — стираем оба варианта
            val gone = "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/"
            cm.setCookie(url, gone)
            domains.forEach { d -> cm.setCookie(url, "$gone; Domain=.$d") }
        }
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
            val name = part.substring(0, i).trim()
            if (isCloudflare(name) && name != CLOUDFLARE_COOKIE) return@mapNotNull null
            runCatching {
                Cookie.Builder()
                    .name(name)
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
        // Старые версии WebView подписывают каждый запрос названием приложения (X-Requested-With) —
        // для Cloudflare это признак встроенного браузера. Отключаем, где WebView это умеет.
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(web.settings, emptySet())
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
    }

    /** Версия браузерного движка (Android System WebView или Chrome) — для подсказок, если проверка не проходит. */
    fun engineVersion(): String? = runCatching {
        WebView.getCurrentWebViewPackage()?.let { p -> "${p.packageName.substringAfterLast('.')} ${p.versionName}" }
    }.getOrNull()

    /** Основной номер версии движка: 120 из «webview 120.0.6099.230». */
    fun engineMajor(): Int? = runCatching {
        WebView.getCurrentWebViewPackage()?.versionName?.substringBefore('.')?.toIntOrNull()
    }.getOrNull()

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
