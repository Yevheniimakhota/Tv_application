package com.torrkino.tv.web

import com.torrkino.core.util.tr
import com.torrkino.tv.applyAppLanguage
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
import android.text.TextUtils
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.inputmethod.InputMethodManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.torrkino.core.config.TrackerDefinition
import com.torrkino.tv.graph
import com.torrkino.tv.ui.Device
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
    /** Какое зеркало открыто: если сайт не открылся, пробуем следующее. */
    private var mirror = 0
    /** Страница не открылась (нет сети, DNS): «адрес — причина». */
    private var mainError: String? = null
    private var errorRetries = 0
    /** С какого момента на экране проверка Cloudflare и сколько раз начинали её заново. */
    private var challengeSince = 0L
    private var challengeReloads = 0
    private var stuck = false
    /** Когда человек последний раз нажимал кнопку пульта или касался экрана. */
    private var lastInputAt = 0L
    /** Неудачные запросы страницы («адрес — ошибка»): показываем, если проверка не проходит. */
    private val failed = LinkedHashMap<String, String>()
    /** Телефон: на страницу нажимают пальцем, указатель не нужен. */
    private var phone = false

    /** Подсказка для пульта или для касаний. */
    private fun hint(remote: String, touch: String) = if (phone) touch else remote

    private val poller = object : Runnable {
        override fun run() {
            if (done) return
            check()
            handler.postDelayed(this, 1500)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        applyAppLanguage()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_TRACKER)
        val found = graph.configs.configs.value.trackers.trackers.firstOrNull { it.id == id }
        if (found == null) {
            finish()
            return
        }
        def = found
        startUrl = loginUrl(0)
        phone = !Device.isTv(this)
        Device.applyOrientation(this, video = false)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        web = try {
            WebView(this)
        } catch (e: Throwable) {
            Log.w(TAG, "no WebView", e)
            Toast.makeText(this, tr("На устройстве нет встроенного браузера (Android System WebView)", "На пристрої немає вбудованого браузера (Android System WebView)"), Toast.LENGTH_LONG).show()
            finish()
            return
        }
        BrowserCookies.setup(web)
        graph.prefs.browserUserAgent = web.settings.userAgentString
        // Пока открыт этот браузер, невидимый не запускаем; служебные cookie Cloudflare, испорченные
        // раньше (их переносило приложение), убираем — проверка начнётся с чистого листа
        graph.solver.paused = true
        def.mirrors.forEach { BrowserCookies.clearCloudflare(it) }
        BrowserCookies.toWebView(graph.cookieJar, startUrl)
        web.isFocusable = true
        web.isFocusableInTouchMode = true
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (url != "about:blank") check()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                val host = request.url.host ?: return
                val why = describe(error)
                if (request.isForMainFrame) {
                    failed[host] = why
                    onMainError(host, why)
                } else if (!host.endsWith(".challenges.cloudflare.com")) {
                    // Проверка сама нарочно обращается к несуществующим адресам вида
                    // xxx.challenges.cloudflare.com (так везде, где она проходит) — это не сбой сети
                    failed[host] = why
                }
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                val host = request.url.host ?: return
                // 403 у самой страницы — это и есть проверка Cloudflare, а 401 и 400 бывают в ней по ходу дела;
                // важны только сбои сервера
                if (response.statusCode >= 500) failed[host] = "HTTP ${response.statusCode}"
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.w(TAG, "renderer gone (crash=${detail.didCrash()})")
                done = true
                (view.parent as? ViewGroup)?.removeView(view)
                Toast.makeText(this@BrowserActivity, tr("Встроенный браузер закрылся из-за ошибки. Попробуйте ещё раз.", "Вбудований браузер закрився через помилку. Спробуйте ще раз."), Toast.LENGTH_LONG).show()
                finish()
                return true
            }
        }
        root.addView(web, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { topMargin = dp(STATUS_DP) })

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setBackgroundColor(0xFF161A22.toInt())
            setPadding(dp(24), dp(6), dp(24), dp(6))
            setOnClickListener { retryAfterError() }
            isFocusable = false
        }
        root.addView(status, FrameLayout.LayoutParams(MATCH_PARENT, dp(STATUS_DP)))

        cursor = CursorView(this)
        if (phone) cursor.visibility = View.GONE
        root.addView(cursor, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)

        setStatus(tr("Открываем сайт…", "Відкриваємо сайт…"))
        web.loadUrl(startUrl)
        web.requestFocus()
        handler.postDelayed(poller, 2000)
    }

    private fun setStatus(text: String) {
        status.text = "${def.name}: " + tr("вход через браузер.  ", "вхід через браузер.  ") +
            hint(
                tr("Стрелки — указатель, ОК — нажать, «Назад» — выйти.", "Стрілки — вказівник, ОК — натиснути, «Назад» — вийти."),
                tr("«Назад» — выйти.", "«Назад» — вийти."),
            ) + "\n$text"
    }

    private fun loginUrl(i: Int): String = def.mirrors[i % def.mirrors.size].trimEnd('/') + (def.login?.path ?: "/")

    /** Открыть страницу входа заново. */
    private fun reload(url: String) {
        mainError = null
        challengeSince = 0L
        cursorOnCheckbox = false
        failed.clear()
        web.loadUrl(url)
    }

    private fun describe(error: WebResourceError): String = when (error.errorCode) {
        WebViewClient.ERROR_HOST_LOOKUP -> tr("адрес не найден (DNS)", "адресу не знайдено (DNS)")
        WebViewClient.ERROR_CONNECT -> tr("нет соединения", "немає з'єднання")
        WebViewClient.ERROR_TIMEOUT -> tr("нет ответа", "немає відповіді")
        WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> tr("ошибка защищённого соединения", "помилка захищеного з'єднання")
        else -> error.description?.toString()?.removePrefix("net::")?.takeIf { it.isNotBlank() } ?: tr("ошибка ${error.errorCode}", "помилка ${error.errorCode}")
    }

    /** Сайт не открылся: несколько раз пробуем снова, по очереди через все зеркала. */
    private fun onMainError(host: String, why: String) {
        if (done) return
        mainError = "$host — $why"
        if (errorRetries < MAX_ERROR_RETRIES) {
            errorRetries++
            mirror++
            val next = loginUrl(mirror)
            setStatus(tr("Сайт не открылся ($host — $why). Пробуем ещё раз: ", "Сайт не відкрився ($host — $why). Пробуємо ще раз: ") + "${next.toHttpUrlOrNull()?.host ?: next}…")
            handler.postDelayed({ if (!done) reload(next) }, 3000)
        } else {
            setStatus(
                tr(
                    "Сайт не открылся ($host — $why). Проверьте интернет; если включены VPN или «Частный DNS» — попробуйте без них. ",
                    "Сайт не відкрився ($host — $why). Перевірте інтернет; якщо увімкнено VPN або «Приватний DNS» — спробуйте без них. ",
                ) + hint(
                    tr("ОК — открыть ещё раз.", "ОК — відкрити ще раз."),
                    tr("Нажмите на эту строку — открыть ещё раз.", "Натисніть на цей рядок — відкрити ще раз."),
                ),
            )
        }
    }

    /** Сайт так и не открылся — открыть снова (ОК на пульте или касание строки состояния). */
    private fun retryAfterError(): Boolean {
        if (mainError == null || errorRetries < MAX_ERROR_RETRIES) return false
        errorRetries = 0
        setStatus(tr("Открываем сайт…", "Відкриваємо сайт…"))
        reload(loginUrl(mirror))
        return true
    }

    /** Подсказка, если проверка Cloudflare так и не прошла. */
    private fun stuckHint(): String {
        val engine = BrowserCookies.engineVersion() ?: tr("неизвестно", "невідомо")
        val old = (BrowserCookies.engineMajor() ?: Int.MAX_VALUE) < MIN_ENGINE
        val errors = failed.entries.take(2).joinToString("; ") { "${it.key} — ${it.value}" }
        return buildString {
            append(tr("Проверка не проходит.", "Перевірка не проходить."))
            if (errors.isNotEmpty()) append(tr(" Не загрузилось: $errors.", " Не завантажилося: $errors."))
            if (old) {
                append(tr(" Браузер устарел ($engine): обновите «Android System WebView» в Google Play.", " Браузер застарів ($engine): оновіть «Android System WebView» у Google Play."))
            } else {
                append(tr(" Браузер: $engine. Попробуйте другую сеть или без VPN.", " Браузер: $engine. Спробуйте іншу мережу або без VPN."))
            }
            append(tr(" Раздачи RuTracker и так есть в поиске — через Jacred.", " Роздачі RuTracker і так є в пошуку — через Jacred."))
        }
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
        if (mainError != null) return // на экране страница ошибки WebView — сообщение уже показано
        val state = raw.substringBefore('|')
        if (state != "challenge") {
            cursorOnCheckbox = false
            challengeSince = 0L
            stuck = false
        }
        when (state) {
            "challenge" -> {
                val now = SystemClock.elapsedRealtime()
                if (challengeSince == 0L) challengeSince = now
                if (now - challengeSince > STALL_MS && now - lastInputAt > IDLE_MS) {
                    if (challengeReloads < MAX_RELOADS) {
                        // Проверка зависла: начинаем её заново, без старых cookie Cloudflare
                        challengeReloads++
                        Log.i(TAG, "challenge stalled, restart #$challengeReloads; failed=$failed")
                        def.mirrors.forEach { BrowserCookies.clearCloudflare(it, withClearance = true) }
                        setStatus(tr("Проверка не завершилась — начинаем её заново…", "Перевірка не завершилася — починаємо її заново…"))
                        reload(loginUrl(mirror))
                        return
                    }
                    if (!stuck) Log.i(TAG, "challenge stuck; engine=${BrowserCookies.engineVersion()} failed=$failed")
                    stuck = true
                }
                if (stuck) {
                    setStatus(stuckHint())
                    return
                }
                // Флажок «Я не робот» нашёлся — ставим на него указатель; нажимает человек
                val xy = raw.substringAfter('|', "").split(',').mapNotNull { it.toFloatOrNull() }
                if (xy.size == 2 && !cursorOnCheckbox) {
                    cursorOnCheckbox = true
                    if (!phone) cursor.moveTo(web.left + xy[0], web.top + xy[1])
                }
                setStatus(
                    when {
                        phone && cursorOnCheckbox -> tr(
                            "Сайт проверяет браузер. Нажмите на флажок «Я не робот» (Verify you are human).",
                            "Сайт перевіряє браузер. Натисніть на прапорець «Я не робот» (Verify you are human).",
                        )
                        phone -> tr(
                            "Сайт проверяет браузер, подождите. Если появится флажок «Я не робот» — нажмите на него.",
                            "Сайт перевіряє браузер, зачекайте. Якщо з'явиться прапорець «Я не робот» — натисніть на нього.",
                        )
                        cursorOnCheckbox -> tr(
                            "Сайт проверяет браузер. Указатель — на флажке «Я не робот» (Verify you are human): нажмите ОК.",
                            "Сайт перевіряє браузер. Вказівник — на прапорці «Я не робот» (Verify you are human): натисніть ОК.",
                        )
                        else -> tr(
                            "Сайт проверяет браузер, подождите. Если появится флажок «Я не робот» — наведите на него указатель и нажмите ОК.",
                            "Сайт перевіряє браузер, зачекайте. Якщо з'явиться прапорець «Я не робот» — наведіть на нього вказівник і натисніть ОК.",
                        )
                    },
                )
            }
            "captcha" -> setStatus(
                hint(
                    tr(
                        "Сайт просит код с картинки: наведите указатель на поле кода, нажмите ОК, наберите код и нажмите «Вход».",
                        "Сайт просить код із картинки: наведіть вказівник на поле коду, натисніть ОК, наберіть код і натисніть «Вход».",
                    ),
                    tr(
                        "Сайт просит код с картинки: нажмите на поле кода, введите код и нажмите «Вход».",
                        "Сайт просить код із картинки: натисніть на поле коду, введіть код і натисніть «Вход».",
                    ),
                ),
            )
            "submitted" -> {
                autoSubmitted = true
                setStatus(tr("Отправили логин и пароль из настроек, ждём ответ сайта…", "Надіслали логін і пароль із налаштувань, чекаємо на відповідь сайту…"))
            }
            "form" -> setStatus(
                if (autoSubmitted) {
                    tr(
                        "Сайт не принял вход. Проверьте логин и пароль на странице и нажмите «Вход».",
                        "Сайт не прийняв вхід. Перевірте логін і пароль на сторінці та натисніть «Вход».",
                    )
                } else {
                    hint(
                        tr(
                            "Наведите указатель на поле, нажмите ОК и введите логин и пароль, затем нажмите «Вход».",
                            "Наведіть вказівник на поле, натисніть ОК і введіть логін і пароль, потім натисніть «Вход».",
                        ),
                        tr(
                            "Нажмите на поле и введите логин и пароль, затем нажмите «Вход».",
                            "Натисніть на поле та введіть логін і пароль, потім натисніть «Вход».",
                        ),
                    )
                },
            )
            "page" -> if (loggedIn()) success() else setStatus(tr("Откройте страницу входа на сайте.", "Відкрийте сторінку входу на сайті."))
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
        setStatus(tr("✓ Готово: вход выполнен, поиск по ${def.name} работает.", "✓ Готово: вхід виконано, пошук по ${def.name} працює."))
        Toast.makeText(this, tr("${def.name}: вход выполнен", "${def.name}: вхід виконано"), Toast.LENGTH_SHORT).show()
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

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        lastInputAt = SystemClock.elapsedRealtime()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        if (down) lastInputAt = SystemClock.elapsedRealtime()
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) move(-1, 0, event.repeatCount); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) move(1, 0, event.repeatCount); return true }
            KeyEvent.KEYCODE_DPAD_UP -> { if (down) move(0, -1, event.repeatCount); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) move(0, 1, event.repeatCount); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (down && event.repeatCount == 0) {
                    if (!retryAfterError()) click()
                }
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
        // Как настоящее касание пальцем: палец, сила нажатия, размер; отпускаем через ~0,1 с
        val downAt = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, downAt, x, y)
        handler.postDelayed({ touch(MotionEvent.ACTION_UP, downAt, x, y) }, 90)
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

    private fun touch(action: Int, downAt: Long, x: Float, y: Float) {
        val props = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        }
        val finger = 12f * resources.displayMetrics.density
        val coords = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = if (action == MotionEvent.ACTION_UP) 0f else 0.8f
            size = 0.08f
            touchMajor = finger
            touchMinor = finger
        }
        val e = MotionEvent.obtain(
            downAt, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(coords),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        web.dispatchTouchEvent(e)
        e.recycle()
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
        graph.solver.paused = false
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
        private const val STATUS_DP = 84
        /** Сколько ждать проверку, если человек ничего не нажимает, прежде чем начать её заново. */
        private const val STALL_MS = 40_000L
        private const val IDLE_MS = 15_000L
        private const val MAX_RELOADS = 2
        private const val MAX_ERROR_RETRIES = 3
        /** Версии движка старше этой Cloudflare может не пропускать. */
        private const val MIN_ENGINE = 115

        fun intent(context: Context, trackerId: String): Intent =
            Intent(context, BrowserActivity::class.java).putExtra(EXTRA_TRACKER, trackerId)
    }
}
