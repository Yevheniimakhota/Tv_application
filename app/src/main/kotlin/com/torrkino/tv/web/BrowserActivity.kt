package com.torrkino.tv.web

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.torrkino.core.config.TrackerDefinition
import com.torrkino.tv.graph
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import kotlin.math.min

/**
 * Встроенный браузер для входа на трекер, который включил проверку Cloudflare.
 *
 * Пульт управляет указателем: стрелки двигают его, ОК — нажатие, «Назад» — выход.
 * Логин и пароль из настроек подставляются в форму сами, и форма отправляется один раз.
 * Пользователю остаётся пройти проверку («Я не робот») или ввести капчу, если сайт их покажет.
 * Когда вход выполнен, cookie сайта переходят в приложение, и поиск дальше работает без браузера.
 */
class BrowserActivity : ComponentActivity() {
    private lateinit var def: TrackerDefinition
    private lateinit var startUrl: String
    private lateinit var web: WebView
    private lateinit var cursor: CursorView
    private lateinit var status: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var autoSubmitted = false
    private var done = false
    /** Указатель уже поставлен на флажок проверки — второй раз не двигаем, чтобы не мешать человеку. */
    private var cursorOnCheckbox = false

    private val poller = object : Runnable {
        override fun run() {
            if (done) return
            check()
            handler.postDelayed(this, 1500)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_TRACKER)
        val found = graph.configs.configs.value.trackers.trackers.firstOrNull { it.id == id }
        if (found == null) {
            finish()
            return
        }
        def = found
        startUrl = def.mirrors.first().trimEnd('/') + (def.login?.path ?: "/")

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        web = try {
            WebView(this)
        } catch (e: Throwable) {
            Log.w(TAG, "no WebView", e)
            Toast.makeText(this, "На телевизоре нет встроенного браузера (Android System WebView)", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        BrowserCookies.setup(web)
        graph.prefs.browserUserAgent = web.settings.userAgentString
        BrowserCookies.toWebView(graph.cookieJar, startUrl)
        web.isFocusable = true
        web.isFocusableInTouchMode = true
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (url != "about:blank") check()
            }
        }
        root.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { topMargin = dp(64) })

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            maxLines = 2
            setBackgroundColor(0xFF161A22.toInt())
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        root.addView(status, FrameLayout.LayoutParams(MATCH_PARENT, dp(64)))

        cursor = CursorView(this)
        root.addView(cursor, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)

        setStatus("Открываем сайт…")
        web.loadUrl(startUrl)
        web.requestFocus()
        handler.postDelayed(poller, 2000)
    }

    private fun setStatus(text: String) {
        status.text = "${def.name}: вход через браузер.  Стрелки — указатель, ОК — нажать, «Назад» — выйти.\n$text"
    }

    // ------------------------------------------------------------------ страница

    /** Узнать, что на странице, и подставить логин и пароль в форму входа. */
    private fun check() {
        if (done) return
        web.evaluateJavascript(pageScript()) { raw ->
            val state = BrowserCookies.jsString(raw) ?: return@evaluateJavascript
            if (!done) onState(state)
        }
    }

    private fun onState(raw: String) {
        val state = raw.substringBefore('|')
        if (state != "challenge") cursorOnCheckbox = false
        when (state) {
            "challenge" -> {
                // Флажок «Я не робот» нашёлся — ставим на него указатель; нажимает человек
                val xy = raw.substringAfter('|', "").split(',').mapNotNull { it.toFloatOrNull() }
                if (xy.size == 2 && !cursorOnCheckbox) {
                    cursorOnCheckbox = true
                    cursor.moveTo(web.left + xy[0], web.top + xy[1])
                }
                setStatus(
                    if (cursorOnCheckbox) {
                        "Сайт проверяет браузер. Указатель — на флажке «Я не робот» (Verify you are human): нажмите ОК."
                    } else {
                        "Сайт проверяет браузер, подождите. Если появится флажок «Я не робот» — наведите на него указатель и нажмите ОК."
                    },
                )
            }
            "captcha" -> setStatus(
                "Сайт просит код с картинки: наведите указатель на поле кода, нажмите ОК, наберите код и нажмите «Вход».",
            )
            "submitted" -> {
                autoSubmitted = true
                setStatus("Отправили логин и пароль из настроек, ждём ответ сайта…")
            }
            "form" -> setStatus(
                if (autoSubmitted) {
                    "Сайт не принял вход. Проверьте логин и пароль на странице и нажмите «Вход»."
                } else {
                    "Наведите указатель на поле, нажмите ОК и введите логин и пароль, затем нажмите «Вход»."
                },
            )
            "page" -> if (loggedIn()) success() else setStatus("Откройте страницу входа на сайте.")
        }
    }

    private fun loggedIn(): Boolean {
        val cookie = def.login?.successCookie ?: return true
        return BrowserCookies.has(web.url ?: startUrl, cookie)
    }

    private fun success() {
        if (done) return
        done = true
        val g = graph
        listOfNotNull(web.url, startUrl).distinct().forEach { BrowserCookies.fromWebView(g.cookieJar, it) }
        g.solver.reset()
        Log.i(TAG, "browser login ${def.id}: ok")
        setStatus("✓ Готово: вход выполнен, поиск по ${def.name} работает.")
        Toast.makeText(this, "${def.name}: вход выполнен", Toast.LENGTH_SHORT).show()
        setResult(RESULT_OK)
        handler.postDelayed({ finish() }, 1500)
    }

    /**
     * Скрипт состояния страницы: wait / challenge / captcha / submitted / form / page.
     * Логин и пароль подставляются только на страницах самого трекера.
     */
    private fun pageScript(): String {
        val ld = def.login
        val userField = ld?.fields?.entries?.firstOrNull { it.value.contains("{username}") }?.key
        val passField = ld?.fields?.entries?.firstOrNull { it.value.contains("{password}") }?.key
        val host = web.url?.toHttpUrlOrNull()?.host
        val ownSite = host != null && def.mirrors.any { it.toHttpUrlOrNull()?.host == host }
        val creds = if (ownSite) graph.prefs.credentials(def.id) else null
        fun q(s: String?) = if (s == null) "null" else JSONObject.quote(s)
        return """(function(UF,PF,U,P,AUTO,CAP){
var d=document,h=d.documentElement?d.documentElement.outerHTML:'';
if(location.href==='about:blank'||d.readyState==='loading')return 'wait';
if(window._cf_chl_opt||/<title>\s*(Just a moment|Один момент|Attention Required)/i.test(h)){
var box=null,w=d.querySelector('input[name="cf-turnstile-response"],input[id^="cf-chl-widget"]');
if(w)box=w.parentElement;
if(!box)box=d.querySelector('iframe[src*="challenges.cloudflare.com"]');
if(box){var b=box.getBoundingClientRect(),v=window.visualViewport,k=(v?v.scale:1)*(window.devicePixelRatio||1);
if(b.width>120&&b.height>30)return 'challenge|'+Math.round((b.left-(v?v.offsetLeft:0)+22)*k)+','+Math.round((b.top-(v?v.offsetTop:0)+b.height/2)*k);}
return 'challenge';}
var uf=UF?d.querySelector('input[name="'+UF+'"]'):null;
if(!uf)return 'page';
var pf=PF?d.querySelector('input[name="'+PF+'"]'):null;
if(U&&!uf.value)uf.value=U;
if(P&&pf&&!pf.value)pf.value=P;
if(CAP&&d.querySelector(CAP)){var c=d.querySelector('input[name^="cap_code"]');if(c&&d.activeElement!==c)c.focus();return 'captcha';}
if(AUTO&&!window.__tkSent&&uf.value&&pf&&pf.value){window.__tkSent=true;var f=uf.form,b=f&&f.querySelector('[type=submit],button');if(b)b.click();else if(f)f.submit();return 'submitted';}
return window.__tkSent?'submitted':'form';
})(${q(userField)},${q(passField)},${q(creds?.username)},${q(creds?.password)},${!autoSubmitted},${q(ld?.captchaSelector)})"""
    }

    // ------------------------------------------------------------------ пульт

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) move(-1, 0, event.repeatCount); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) move(1, 0, event.repeatCount); return true }
            KeyEvent.KEYCODE_DPAD_UP -> { if (down) move(0, -1, event.repeatCount); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) move(0, 1, event.repeatCount); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down && event.repeatCount == 0) click()
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                if (!down) finish()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** Сдвинуть указатель; у края экрана — прокрутить страницу. Чем дольше держать кнопку, тем быстрее. */
    private fun move(dx: Int, dy: Int, repeat: Int) {
        val step = dp(16) * (1f + min(repeat, 12) / 4f)
        val left = web.left.toFloat()
        val top = web.top.toFloat()
        val right = web.right - 1f
        val bottom = web.bottom - 1f
        val nx = cursor.cx + dx * step
        val ny = cursor.cy + dy * step
        var scrollX = 0f
        var scrollY = 0f
        if (nx < left) scrollX = nx - left
        if (nx > right) scrollX = nx - right
        if (ny < top) scrollY = ny - top
        if (ny > bottom) scrollY = ny - bottom
        cursor.moveTo(nx.coerceIn(left, right), ny.coerceIn(top, bottom))
        if (scrollX != 0f || scrollY != 0f) {
            val d = resources.displayMetrics.density
            val sx = (scrollX * 3 / d).toInt()
            val sy = (scrollY * 3 / d).toInt()
            web.evaluateJavascript("window.scrollBy($sx,$sy)", null)
        }
    }

    /** Нажать там, где указатель: как касание пальцем. */
    private fun click() {
        val x = cursor.cx - web.left
        val y = cursor.cy - web.top
        if (x < 0 || y < 0) return
        web.requestFocus()
        val t = SystemClock.uptimeMillis()
        listOf(MotionEvent.ACTION_DOWN to t, MotionEvent.ACTION_UP to t + 60).forEach { (action, time) ->
            val e = MotionEvent.obtain(t, time, action, x, y, 0)
            e.source = InputDevice.SOURCE_TOUCHSCREEN
            web.dispatchTouchEvent(e)
            e.recycle()
        }
        cursor.pulse()
        // Нажали в поле ввода — показать клавиатуру
        handler.postDelayed({
            web.evaluateJavascript(
                "(function(){var a=document.activeElement;return a&&(a.tagName==='INPUT'||a.tagName==='TEXTAREA')?'1':'0'})()",
            ) { r ->
                if (BrowserCookies.jsString(r) == "1") {
                    (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(web, 0)
                }
            }
            handler.postDelayed({ check() }, 600)
        }, 300)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        if (::web.isInitialized) web.onResume()
    }

    override fun onPause() {
        if (::web.isInitialized) web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::web.isInitialized) {
            runCatching {
                web.stopLoading()
                web.destroy()
            }
        }
        super.onDestroy()
    }

    /** Указатель мыши поверх страницы. */
    private class CursorView(context: Context) : View(context) {
        var cx = -1f
            private set
        var cy = -1f
            private set
        private val density = context.resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF0FFFFFF.toInt() }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1E88E5.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3 * density
        }
        private var pulseUntil = 0L

        init {
            isFocusable = false
            isClickable = false
        }

        fun moveTo(x: Float, y: Float) {
            cx = x
            cy = y
            invalidate()
        }

        fun pulse() {
            pulseUntil = SystemClock.uptimeMillis() + 200
            invalidate()
            postDelayed({ invalidate() }, 220)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            if (cx < 0) moveTo(w / 2f, h / 2f)
        }

        override fun onDraw(canvas: Canvas) {
            if (cx < 0) return
            val r = (if (SystemClock.uptimeMillis() < pulseUntil) 15 else 10) * density
            canvas.drawCircle(cx, cy, r, fill)
            canvas.drawCircle(cx, cy, r, ring)
        }
    }

    companion object {
        private const val TAG = "TorrKinoWeb"
        const val EXTRA_TRACKER = "tracker"

        fun intent(context: Context, trackerId: String): Intent =
            Intent(context, BrowserActivity::class.java).putExtra(EXTRA_TRACKER, trackerId)
    }
}
