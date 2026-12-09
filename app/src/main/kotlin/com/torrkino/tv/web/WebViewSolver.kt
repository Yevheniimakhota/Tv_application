package com.torrkino.tv.web

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.torrkino.core.net.BrowserPage
import com.torrkino.core.net.ChallengeSolver
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.tv.data.AppPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Проходит проверку браузера Cloudflare незаметно для пользователя: открывает страницу в невидимом
 * WebView и ждёт, пока сайт пропустит. Обычно это 3–8 секунд. Если сайт просит нажать «Я не робот»,
 * невидимый браузер не справится — тогда 10 минут не пытаемся снова, а пользователь проходит проверку
 * сам: Настройки → Трекеры → «Через браузер».
 */
class WebViewSolver(
    private val app: Context,
    private val jar: PersistentCookieJar,
    private val prefs: AppPrefs,
) : ChallengeSolver {
    private val mutex = Mutex()
    private val failedAt = ConcurrentHashMap<String, Long>()

    /**
     * Открыт видимый браузер: незаметную проверку не запускаем — два браузера с общими cookie
     * мешают друг другу пройти проверку Cloudflare.
     */
    @Volatile
    var paused = false

    override suspend fun solve(url: String): BrowserPage? {
        if (paused) return null
        val host = url.toHttpUrlOrNull()?.host ?: return null
        failedAt[host]?.let { if (System.currentTimeMillis() - it < COOLDOWN_MS) return null }
        return mutex.withLock {
            val page = withContext(Dispatchers.Main) { withTimeoutOrNull(TIMEOUT_MS) { load(url) } }
            if (page == null) failedAt[host] = System.currentTimeMillis() else failedAt.remove(host)
            Log.i(TAG, "challenge $host: ${if (page != null) "passed" else "failed"}")
            page
        }
    }

    /** Пользователь прошёл проверку сам — можно снова пробовать незаметно. */
    fun reset() = failedAt.clear()

    private suspend fun load(url: String): BrowserPage? = suspendCancellableCoroutine { cont ->
        val web = try {
            WebView(app)
        } catch (e: Throwable) {
            // На устройстве нет рабочего WebView
            Log.w(TAG, "no WebView", e)
            cont.resume(null)
            return@suspendCancellableCoroutine
        }
        BrowserCookies.setup(web)
        web.layout(0, 0, 1280, 720)
        prefs.browserUserAgent = web.settings.userAgentString
        BrowserCookies.toWebView(jar, url)

        val handler = Handler(Looper.getMainLooper())
        var finished = false
        fun finish(page: BrowserPage?) {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            if (page != null) BrowserCookies.fromWebView(jar, url)
            runCatching {
                web.stopLoading()
                web.destroy()
            }
            if (cont.isActive) cont.resume(page)
        }
        val poll = object : Runnable {
            override fun run() {
                if (finished) return
                web.evaluateJavascript(BrowserCookies.PAGE_STATE_JS) { raw ->
                    val text = BrowserCookies.jsString(raw) ?: ""
                    if (text.startsWith("ok|")) {
                        finish(BrowserPage(web.url ?: url, text.substring(3)))
                    } else if (!finished) {
                        handler.postDelayed(this, 700)
                    }
                }
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, u: String) {
                if (finished || u == "about:blank") return
                handler.removeCallbacks(poll)
                handler.postDelayed(poll, 400)
            }

            // Сайт не открылся вовсе (нет сети, DNS) — страница ошибки WebView нам не нужна
            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) finish(null)
            }

            // Движок браузера упал — без этого вместе с ним закрылось бы всё приложение
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.w(TAG, "renderer gone (crash=${detail.didCrash()})")
                finish(null)
                return true
            }
        }
        cont.invokeOnCancellation { handler.post { finish(null) } }
        web.loadUrl(url)
    }

    companion object {
        private const val TAG = "TorrKinoWeb"
        private const val TIMEOUT_MS = 15_000L
        private const val COOLDOWN_MS = 10 * 60_000L
    }
}
