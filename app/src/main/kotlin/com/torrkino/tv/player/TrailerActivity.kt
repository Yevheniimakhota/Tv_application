package com.torrkino.tv.player

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.torrkino.core.catalog.Trailer
import com.torrkino.core.util.Lang
import com.torrkino.core.util.tr
import com.torrkino.tv.applyAppLanguage
import com.torrkino.tv.graph
import com.torrkino.tv.ui.Device
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Трейлер фильма с YouTube во встроенном плеере. Трейлер ищется по названию и году
 * (в украинском интерфейсе — сначала украинский). Пульт: OK — пауза, ◀ ▶ — на 10 секунд,
 * ▼ — другой найденный трейлер, «Назад» — к фильму. Если YouTube не разрешил встроенный показ —
 * ещё один трейлер, а если и он не пошёл — приложение YouTube (если установлено).
 */
class TrailerActivity : ComponentActivity() {
    companion object {
        private const val TAG = "TorrKinoTrailer"
        /** Плеер не начал играть и не грузит видео — значит, YouTube показал свою страницу вместо ролика. */
        private const val START_TIMEOUT_MS = 15_000L
        /** Видео грузится (медленная связь) — ждём дольше. */
        private const val BUFFER_TIMEOUT_MS = 40_000L
        private const val SEEK_SECONDS = 10
        private val YOUTUBE_APPS = listOf("com.google.android.youtube.tv", "com.google.android.youtube.googletv", "com.google.android.youtube")
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_ORIGINAL = "original"
        private const val EXTRA_YEAR = "year"
        private const val EXTRA_SERIES = "series"

        fun intent(context: Context, title: String, originalTitle: String?, year: Int?, series: Boolean): Intent =
            Intent(context, TrailerActivity::class.java)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_ORIGINAL, originalTitle)
                .putExtra(EXTRA_YEAR, year ?: 0)
                .putExtra(EXTRA_SERIES, series)
    }

    private var title = ""
    private var trailers: List<Trailer> = emptyList()
    private var index = 0
    private var web: WebView? = null
    private var playing = false
    private var searchJob: Job? = null
    private var timeoutJob: Job? = null
    private var infoJob: Job? = null
    private var tv = true
    /** Сколько трейлеров подряд не открылось во встроенном плеере. */
    private var failures = 0

    private lateinit var root: FrameLayout
    private lateinit var statusBox: LinearLayout
    private lateinit var statusSpinner: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var statusHint: TextView
    private lateinit var info: LinearLayout
    private lateinit var infoTitle: TextView
    private lateinit var infoSub: TextView
    private lateinit var infoHint: TextView
    private lateinit var nextButton: TextView

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        applyAppLanguage()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        tv = Device.isTv(this)
        Device.applyOrientation(this, video = true)
        setContentView(buildViews())
        search()
    }

    private fun search() {
        searchJob?.cancel()
        showStatus(tr("Ищем трейлер «$title»…", "Шукаємо трейлер «$title»…"))
        searchJob = lifecycleScope.launch {
            val original = intent.getStringExtra(EXTRA_ORIGINAL)
            val year = intent.getIntExtra(EXTRA_YEAR, 0).takeIf { it > 0 }
            val series = intent.getBooleanExtra(EXTRA_SERIES, false)
            val found = runCatching { graph.trailers.find(title, original, year, series, Lang.isUk) }.getOrNull()
            Log.i(TAG, "found ${found?.size} for $title ($year): ${found?.joinToString { it.videoId + " " + it.title }}")
            when {
                found == null -> showError(tr("Нет связи с YouTube", "Немає зв'язку з YouTube"), retry = true)
                found.isEmpty() -> showError(tr("Трейлер на YouTube не найден", "Трейлер на YouTube не знайдено"), retry = false)
                else -> {
                    trailers = found
                    failures = 0
                    play(0)
                }
            }
        }
    }

    // ---- Встроенный плеер YouTube ----

    @SuppressLint("SetJavaScriptEnabled")
    private fun play(i: Int) {
        stopWeb()
        index = i
        playing = false
        val t = trailers[i]
        Log.i(TAG, "play ${t.videoId} ${i + 1}/${trailers.size}")
        showStatus(tr("Загрузка трейлера…", "Завантаження трейлера…"))
        val w = try {
            WebView(this)
        } catch (e: Exception) {
            // Нет системного компонента WebView (или он обновляется)
            Log.w(TAG, "webview", e)
            failed(tr("Встроенный плеер YouTube недоступен на этом устройстве", "Вбудований плеєр YouTube недоступний на цьому пристрої"), allowApp = true)
            return
        }
        web = w
        w.setBackgroundColor(Color.BLACK)
        // Пульт управляет плеером через Activity; на телефоне — касания по кнопкам YouTube
        w.isFocusable = false
        w.isFocusableInTouchMode = false
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.webChromeClient = WebChromeClient()
        w.addJavascriptInterface(Bridge(w), "TK")
        root.addView(w, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // Плееру YouTube нужен адрес страницы-«владельца»: без него встроенный плеер отказывается играть
        val origin = "https://" + packageName
        w.loadDataWithBaseURL("$origin/", html(t, origin), "text/html", "utf-8", null)
        startTimeout(START_TIMEOUT_MS)
    }

    private fun startTimeout(ms: Long) {
        timeoutJob?.cancel()
        timeoutJob = lifecycleScope.launch {
            delay(ms)
            Log.w(TAG, "not started in ${ms / 1000} s: ${trailers.getOrNull(index)?.videoId}")
            failed(tr("Трейлер не запустился", "Трейлер не запустився"), allowApp = true)
        }
    }

    /** Ещё раз с первого трейлера (кнопка на экране ошибки). */
    private fun retryTrailers() {
        failures = 0
        if (trailers.isEmpty()) search() else play(0)
    }

    private fun html(t: Trailer, origin: String): String {
        val controls = if (tv) 0 else 1
        val params = "autoplay=1&controls=$controls&rel=0&playsinline=1&iv_load_policy=3&fs=0&disablekb=1&enablejsapi=1&hl=${Lang.code}" +
            "&origin=" + Uri.encode(origin)
        val src = "https://www.youtube.com/embed/${Uri.encode(t.videoId)}?$params"
        return """
            <!DOCTYPE html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>html,body{margin:0;padding:0;height:100%;background:#000;overflow:hidden}
            iframe{position:fixed;top:0;left:0;width:100%;height:100%;border:0}</style></head>
            <body><iframe id="p" src="$src" allow="autoplay; encrypted-media; picture-in-picture" allowfullscreen></iframe>
            <script>
              function onYouTubeIframeAPIReady() {
                window.P = new YT.Player('p', {events: {
                  onReady: function (e) { e.target.playVideo(); TK.ready(); },
                  onStateChange: function (e) { TK.state(e.data); },
                  onError: function (e) { TK.error(e.data); }
                }});
              }
            </script>
            <script src="https://www.youtube.com/iframe_api" onerror="TK.error(-1)"></script>
            </body></html>
        """.trimIndent()
    }

    /** Сообщения от страницы плеера (не в главном потоке). Сообщения от уже закрытой страницы не учитываются. */
    private inner class Bridge(private val owner: WebView) {
        @JavascriptInterface
        fun ready() = runOnUiThread { Log.i(TAG, "ready") }

        @JavascriptInterface
        fun state(s: Int) = runOnUiThread {
            if (web !== owner) return@runOnUiThread
            when (s) {
                1 -> {
                    if (!playing) Log.i(TAG, "playing ${trailers.getOrNull(index)?.videoId}")
                    playing = true
                    timeoutJob?.cancel()
                    hideStatus()
                }
                3 -> if (!playing) {
                    showStatus(tr("Загрузка трейлера…", "Завантаження трейлера…"))
                    startTimeout(BUFFER_TIMEOUT_MS)
                }
                // Трейлер закончился — обратно к фильму
                0 -> finish()
                else -> Unit
            }
        }

        @JavascriptInterface
        fun error(code: Int) = runOnUiThread {
            if (web !== owner) return@runOnUiThread
            Log.w(TAG, "youtube error $code ${trailers.getOrNull(index)?.videoId}")
            when (code) {
                -1 -> failed(tr("Нет связи с YouTube", "Немає зв'язку з YouTube"), allowApp = false)
                // Видео удалено, или встраивание запрещено владельцем, или YouTube не принял встроенный плеер
                else -> failed(tr("YouTube не разрешил показ этого трейлера во встроенном плеере", "YouTube не дозволив показ цього трейлера у вбудованому плеєрі"), allowApp = true)
            }
        }
    }

    /**
     * Трейлер не открылся. Встраивание мог запретить владелец одного ролика — тогда пробуем следующий.
     * Если и он не играет, дело не в ролике (YouTube не пускает встроенный плеер), и остальные тоже не пойдут:
     * сразу открываем лучший трейлер в приложении YouTube, если оно есть.
     */
    private fun failed(message: String, allowApp: Boolean) {
        timeoutJob?.cancel()
        if (playing) return
        failures++
        if (allowApp && failures < 2 && index + 1 < trailers.size) {
            play(index + 1)
            return
        }
        val video = trailers.firstOrNull()?.videoId
        val app = if (allowApp && video != null) YOUTUBE_APPS.firstOrNull { isInstalled(it) } else null
        stopWeb()
        if (app == null) {
            showError(message, retry = true)
            return
        }
        Log.i(TAG, "open in $app: $video")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$video")).setPackage(app))
            finish()
        } catch (e: ActivityNotFoundException) {
            showError(message, retry = true)
        }
    }

    private fun isInstalled(pkg: String): Boolean =
        runCatching { packageManager.getPackageInfo(pkg, 0) }.isSuccess

    private fun js(script: String) {
        web?.evaluateJavascript("(function(){if(!window.P||!P.getPlayerState)return;$script})()", null)
    }

    private fun togglePause() = js("if(P.getPlayerState()==1)P.pauseVideo();else P.playVideo();")

    private fun seek(seconds: Int) = js("P.seekTo(Math.max(0,P.getCurrentTime()+($seconds)),true);")

    private fun nextTrailer() {
        if (trailers.size < 2) return
        play((index + 1) % trailers.size)
    }

    private fun stopWeb() {
        timeoutJob?.cancel()
        web?.let { w ->
            web = null
            root.removeView(w)
            runCatching {
                w.stopLoading()
                w.loadUrl("about:blank")
                w.destroy()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        js("P.pauseVideo();")
        web?.onPause()
    }

    override fun onStart() {
        super.onStart()
        web?.onResume()
    }

    override fun onDestroy() {
        searchJob?.cancel()
        stopWeb()
        super.onDestroy()
    }

    // ---- Пульт ----

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val handled = setOf(
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_INFO,
        )
        if (event.keyCode !in handled) return super.dispatchKeyEvent(event)
        if (event.action != KeyEvent.ACTION_DOWN) return true
        // Ошибка на экране: OK — попробовать ещё раз
        if (statusBox.visibility == View.VISIBLE && statusSpinner.visibility != View.VISIBLE) {
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) {
                retryTrailers()
            }
            return true
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (event.repeatCount == 0) togglePause()
            KeyEvent.KEYCODE_MEDIA_PLAY -> js("P.playVideo();")
            KeyEvent.KEYCODE_MEDIA_PAUSE -> js("P.pauseVideo();")
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> seek(-SEEK_SECONDS)
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seek(SEEK_SECONDS)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_DOWN -> if (event.repeatCount == 0) nextTrailer()
            else -> Unit
        }
        showInfo()
        return true
    }

    // ---- Экран ----

    private fun showStatus(text: String) {
        statusSpinner.visibility = View.VISIBLE
        statusText.text = text
        statusHint.visibility = View.GONE
        statusBox.visibility = View.VISIBLE
    }

    private fun hideStatus() {
        statusBox.visibility = View.GONE
        showInfo()
    }

    private fun showError(text: String, retry: Boolean) {
        Log.i(TAG, "error shown: $text")
        statusSpinner.visibility = View.GONE
        statusText.text = text
        statusHint.text = when {
            !retry -> tr("Назад — к фильму", "Назад — до фільму")
            tv -> tr("OK — попробовать ещё раз  •  Назад — к фильму", "OK — спробувати ще раз  •  Назад — до фільму")
            else -> tr("Коснитесь — попробовать ещё раз  •  Назад — к фильму", "Торкніться — спробувати ще раз  •  Назад — до фільму")
        }
        statusHint.visibility = View.VISIBLE
        statusBox.visibility = View.VISIBLE
        if (!tv && retry) statusBox.setOnClickListener { retryTrailers() } else statusBox.setOnClickListener(null)
    }

    /** Название трейлера и подсказки — на 5 секунд. */
    private fun showInfo() {
        val t = trailers.getOrNull(index) ?: return
        infoTitle.text = t.title
        infoSub.text = listOfNotNull(
            t.channel,
            if (trailers.size > 1) tr("трейлер ${index + 1} из ${trailers.size}", "трейлер ${index + 1} з ${trailers.size}") else null,
        ).joinToString("  •  ")
        infoHint.text = if (tv) {
            tr("OK — пауза  •  ◀ ▶ — 10 секунд", "OK — пауза  •  ◀ ▶ — 10 секунд") +
                (if (trailers.size > 1) tr("  •  ▼ — другой трейлер", "  •  ▼ — інший трейлер") else "") +
                tr("  •  Назад — к фильму", "  •  Назад — до фільму")
        } else {
            ""
        }
        infoHint.visibility = if (tv) View.VISIBLE else View.GONE
        nextButton.visibility = if (!tv && trailers.size > 1) View.VISIBLE else View.GONE
        info.visibility = View.VISIBLE
        infoJob?.cancel()
        infoJob = lifecycleScope.launch {
            delay(5_000)
            info.visibility = View.GONE
        }
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun buildViews(): View {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        // Поиск / загрузка / ошибка — по центру
        statusSpinner = ProgressBar(this)
        statusText = text(22f, bold = true).apply { maxLines = 3; gravity = Gravity.CENTER }
        statusHint = text(16f, 0xFFB0B8C4.toInt()).apply { gravity = Gravity.CENTER; maxLines = 2 }
        statusBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(32), dp(24), dp(32), dp(24))
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0xCC10131A.toInt()) }
            addView(statusSpinner, LinearLayout.LayoutParams(dp(48), dp(48)).apply { bottomMargin = dp(12) })
            addView(statusText)
            addView(statusHint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
        root.addView(statusBox, FrameLayout.LayoutParams(minOf(dp(640), resources.displayMetrics.widthPixels - dp(32)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // Название трейлера и подсказки — сверху (снизу у YouTube свои надписи и кнопки)
        infoTitle = text(22f, bold = true)
        infoSub = text(16f, 0xFFD0D6DE.toInt())
        infoHint = text(15f, 0xFFB0B8C4.toInt())
        nextButton = text(16f, bold = true).apply {
            text = tr("Другой трейлер ›", "Інший трейлер ›")
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0x66FFFFFF) }
            setOnClickListener { nextTrailer() }
            visibility = View.GONE
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(infoTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(nextButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12) })
        }
        info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(40), dp(24), dp(40), dp(28))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xE6000000.toInt(), 0x00000000))
            addView(titleRow)
            addView(infoSub, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            addView(infoHint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
            visibility = View.GONE
        }
        root.addView(info, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        return root
    }
}
