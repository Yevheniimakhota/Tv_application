package com.torrkino.tv.player

import com.torrkino.core.util.tr
import com.torrkino.tv.applyAppLanguage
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
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.torrkino.core.net.USER_AGENT
import com.torrkino.core.tv.TvChannel
import com.torrkino.core.tv.TvSource
import com.torrkino.core.tv.TvSourceException
import com.torrkino.core.tv.TvStream
import com.torrkino.core.tv.findChannel
import com.torrkino.core.tv.playableSources
import com.torrkino.tv.BuildConfig
import com.torrkino.tv.engine.StorageInfo
import com.torrkino.tv.graph
import com.torrkino.tv.ui.Device
import com.torrkino.tv.ui.tv.formatTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/**
 * Плеер телеканала. Открывается из вкладки «ТВ», как фильм; «Назад» — обратно к списку.
 *
 * Источники канала пробуются по порядку: прямой поток (HLS/DASH), эфир TVP или официальная
 * трансляция YouTube (встроенный плеер YouTube). Если источник не открылся — берётся следующий.
 * Перемотки и архива нет: это прямой эфир.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class LivePlayerActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_CHANNEL = "channel"
        private const val TAG = "TorrKinoLive"
        private const val RETRIES_PER_SOURCE = 2
        private const val YOUTUBE_START_TIMEOUT_MS = 30_000L
        private val YOUTUBE_APPS = listOf("com.google.android.youtube.tv", "com.google.android.youtube.googletv", "com.google.android.youtube")

        fun intent(context: Context, channelId: String): Intent =
            Intent(context, LivePlayerActivity::class.java).putExtra(EXTRA_CHANNEL, channelId)
    }

    private lateinit var channel: TvChannel
    private var sources: List<TvSource> = emptyList()
    private var index = 0
    private var retries = 0
    private var lastError: String? = null
    private var stopped = false

    private var player: ExoPlayer? = null
    private var web: WebView? = null
    private var job: Job? = null
    private var timeoutJob: Job? = null
    private var infoJob: Job? = null

    private lateinit var root: FrameLayout
    private lateinit var playerView: PlayerView
    private lateinit var statusBox: LinearLayout
    private lateinit var statusSpinner: ProgressBar
    private lateinit var statusText: TextView
    private lateinit var statusHint: TextView
    private lateinit var info: LinearLayout
    private lateinit var infoTitle: TextView
    private lateinit var infoNow: TextView
    private lateinit var infoProgress: ProgressBar
    private lateinit var infoNext: TextView
    private lateinit var scaleChip: TextView
    private lateinit var scaler: VideoScaler
    private var tv = true

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        applyAppLanguage()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val id = intent.getStringExtra(EXTRA_CHANNEL).orEmpty()
        val ch = graph.configs.configs.value.tv.findChannel(id)
        if (ch == null) {
            finish()
            return
        }
        channel = ch
        // Отладочная сборка: проверка встроенного плеера YouTube на конкретном видео (для эмулятора)
        val debugVideo = if (BuildConfig.DEBUG) intent.getStringExtra("debug_youtube_video") else null
        sources = if (debugVideo != null) listOf(TvSource("youtube", video = debugVideo)) else ch.playableSources()
        tv = Device.isTv(this)
        Device.applyOrientation(this, video = true)
        scaler = VideoScaler(graph.prefs) { applyScale(it) }
        setContentView(buildViews())
        enterVideoFullscreen()
    }

    /** Режим экрана: обычный поток — средствами плеера; эфир YouTube — масштабом страницы (кадр 16:9). */
    private fun applyScale(v: VideoScale) {
        Log.i(TAG, "scale ${v.id}")
        playerView.applyVideoScale(v, player?.videoSize)
        web?.let { scaleWeb(it) }
        scaleChip.text = scaleLabel(v)
        showInfo()
    }

    private fun scaleWeb(w: WebView) {
        val sw = root.width.toFloat()
        val sh = root.height.toFloat()
        if (sw <= 0f || sh <= 0f) {
            root.post { if (web === w) scaleWeb(w) }
            return
        }
        val screen = sw / sh
        val video = 16f / 9f
        val (sx, sy) = when (scaler.current) {
            VideoScale.FIT, VideoScale.ORIGINAL -> 1f to 1f
            VideoScale.ZOOM -> (if (screen > video) screen / video else video / screen).let { it to it }
            VideoScale.STRETCH -> if (screen > video) screen / video to 1f else 1f to video / screen
        }
        w.scaleX = sx
        w.scaleY = sy
    }

    private fun scaleLabel(v: VideoScale) = "⛶ ${v.label}" + if (tv) "  ▲" else ""

    /** Касание экрана (телефон): канал не открылся — повторить; иначе показать название и программу. */
    private fun onTap() {
        if (statusBox.visibility == View.VISIBLE && statusSpinner.visibility != View.VISIBLE) startSource(0)
        showInfo()
    }

    override fun onStart() {
        super.onStart()
        if (!::channel.isInitialized) return
        stopped = false
        // Заново с первого источника: за время паузы эфир мог восстановиться
        startSource(0)
        showInfo()
    }

    override fun onStop() {
        super.onStop()
        // Свернули приложение — эфир не нужен, освобождаем память и сеть
        stopped = true
        stopPlayback()
    }

    override fun onDestroy() {
        stopPlayback()
        super.onDestroy()
    }

    // ---- Источники ----

    /** retry = true — повтор того же источника (счётчик попыток сохраняется). */
    private fun startSource(i: Int, retry: Boolean = false) {
        stopPlayback()
        index = i
        if (!retry) {
            retries = 0
            if (i == 0) lastError = null
        }
        val source = sources.getOrNull(i)
        if (source == null) {
            showError(lastError ?: tr("Канал сейчас недоступен", "Канал зараз недоступний"))
            return
        }
        Log.i(TAG, "source ${i + 1}/${sources.size} ${source.type} ${channel.id}")
        showStatus(if (i == 0) tr("Подключение к каналу…", "Підключення до каналу…") else tr("Пробуем запасной источник…", "Пробуємо запасне джерело…"))
        job = lifecycleScope.launch {
            val stream = try {
                graph.tv.resolver.resolve(source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: TvSourceException) {
                nextSource(e.message)
                return@launch
            } catch (e: IOException) {
                nextSource(tr("Нет связи с сервером канала", "Немає зв'язку з сервером каналу"))
                return@launch
            } catch (e: Exception) {
                Log.w(TAG, "resolve", e)
                nextSource(tr("Не удалось открыть канал", "Не вдалося відкрити канал"))
                return@launch
            }
            if (stopped) return@launch
            when (stream) {
                is TvStream.Media -> playMedia(stream)
                is TvStream.YouTube -> playYouTube(stream)
            }
        }
    }

    private fun nextSource(error: String?) {
        if (stopped) return
        Log.i(TAG, "source failed: $error")
        if (error != null) lastError = error
        startSource(index + 1)
    }

    private fun stopPlayback() {
        job?.cancel()
        timeoutJob?.cancel()
        player?.let {
            it.release()
            playerView.player = null
        }
        player = null
        web?.let { w ->
            (w.parent as? ViewGroup)?.removeView(w)
            w.stopLoading()
            w.loadUrl("about:blank")
            w.removeAllViews()
            w.destroy()
        }
        web = null
    }

    // ---- Прямой поток (HLS / DASH / TVP) ----

    private fun playMedia(stream: TvStream.Media) {
        playerView.visibility = View.VISIBLE
        val p = buildPlayer(stream.headers)
        player = p
        playerView.player = p
        val item = MediaItem.Builder()
            .setUri(stream.url)
            .setMimeType(if (stream.dash) MimeTypes.APPLICATION_MPD else MimeTypes.APPLICATION_M3U8)
            .build()
        p.setMediaItem(item)
        p.prepare()
        p.playWhenReady = true
    }

    private fun buildPlayer(headers: Map<String, String>): ExoPlayer {
        val lowRam = StorageInfo.isLowRam(this)
        // Для эфира большой запас не нужен: держим 15–30 секунд
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(12_000, if (lowRam) 20_000 else 30_000, 2_000, 4_000)
            .build()
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(USER_AGENT)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(headers)
        val sourceFactory = DefaultMediaSourceFactory(http)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(3))
        val renderers = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        val p = ExoPlayer.Builder(this, renderers)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(sourceFactory)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .build()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            // Выше Full HD телевизору с 1 ГБ памяти не нужно
            .setMaxVideoSize(1920, 1080)
            .setPreferredAudioLanguages("uk", "pl", "ru")
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> {
                        Log.i(TAG, "playing ${channel.id}")
                        retries = 0
                        hideStatus()
                    }
                    Player.STATE_ENDED -> showError(tr("Трансляция закончилась", "Трансляція закінчилася"))
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) = handleMediaError(p, error)

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                playerView.applyVideoScale(scaler.current, videoSize)
            }
        })
        return p
    }

    private fun handleMediaError(p: ExoPlayer, error: PlaybackException) {
        Log.w(TAG, "player error ${error.errorCodeName}", error)
        // Отстали от эфира (долгая пауза в сети) — просто догоняем
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            p.seekToDefaultPosition()
            p.prepare()
            return
        }
        val message = mediaErrorText(error)
        val source = sources.getOrNull(index)
        if (retries < RETRIES_PER_SOURCE && isRetryable(error)) {
            retries++
            showStatus(tr("Переподключение…", "Перепідключення…"))
            job = lifecycleScope.launch {
                delay(1500L * retries)
                if (source?.kind == TvSource.Kind.TVP) {
                    // У TVP ссылка с токеном: берём новую
                    startSource(index, retry = true)
                } else {
                    p.prepare()
                }
            }
            return
        }
        nextSource(message)
    }

    private fun isRetryable(error: PlaybackException): Boolean {
        val code = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        return code == null || code >= 500 || code == 408 || code == 429
    }

    private fun mediaErrorText(error: PlaybackException): String {
        val code = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        return when {
            code == 403 || code == 451 -> tr("Трансляция недоступна из вашей страны или закрыта", "Трансляція недоступна з вашої країни або закрита")
            code == 404 || code == 410 -> tr("Трансляция не найдена — возможно, ссылка изменилась", "Трансляцію не знайдено — можливо, посилання змінилося")
            code != null -> tr("Сервер канала ответил ошибкой $code", "Сервер каналу відповів помилкою $code")
            error.errorCode in 2000..2999 -> tr("Нет связи с сервером канала", "Немає зв'язку з сервером каналу")
            error.errorCode in 4000..4999 -> tr("Телевизор не может воспроизвести этот поток", "Пристрій не може відтворити цей потік")
            else -> tr("Ошибка воспроизведения", "Помилка відтворення") + " (${error.errorCodeName})"
        }
    }

    // ---- YouTube ----

    /**
     * Эфир канала YouTube. Сначала узнаём id идущего сейчас видео и открываем его — так надёжнее,
     * чем «эфир канала» (live_stream?channel=…). Не узнали — открываем эфир канала.
     */
    private fun playYouTube(stream: TvStream.YouTube) {
        playerView.visibility = View.GONE
        val channelId = stream.channel
        if (stream.video != null || channelId == null) {
            openYouTubePlayer(stream)
            return
        }
        job = lifecycleScope.launch {
            val video = withTimeoutOrNull(8_000) { graph.tv.resolver.youtubeLiveVideo(channelId) }
            ensureActive()
            Log.i(TAG, "youtube live video $channelId: $video")
            if (!stopped) openYouTubePlayer(stream.copy(video = video))
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openYouTubePlayer(stream: TvStream.YouTube) {
        val w = try {
            WebView(this)
        } catch (e: Exception) {
            // Нет системного компонента WebView (или он обновляется)
            Log.w(TAG, "webview", e)
            youtubeFailed(stream, tr("Встроенный плеер YouTube недоступен на этом устройстве", "Вбудований плеєр YouTube недоступний на цьому пристрої"), allowApp = true)
            return
        }
        web = w
        w.setBackgroundColor(Color.BLACK)
        // Пульт управляет плеером через Activity, а не страницей
        w.isFocusable = false
        w.isFocusableInTouchMode = false
        w.settings.javaScriptEnabled = true
        w.settings.domStorageEnabled = true
        w.settings.mediaPlaybackRequiresUserGesture = false
        w.webChromeClient = WebChromeClient()
        w.addJavascriptInterface(YouTubeBridge(stream, w), "TK")
        root.addView(w, 1, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        scaleWeb(w)
        // Плееру YouTube нужен адрес страницы-«владельца»: без него встроенный плеер отказывается играть
        val origin = "https://" + packageName
        w.loadDataWithBaseURL("$origin/", youtubeHtml(stream, origin), "text/html", "utf-8", null)
        timeoutJob = lifecycleScope.launch {
            delay(YOUTUBE_START_TIMEOUT_MS)
            youtubeFailed(stream, tr("Трансляция YouTube не запустилась", "Трансляція YouTube не запустилася"), allowApp = true)
        }
    }

    private fun youtubeHtml(stream: TvStream.YouTube, origin: String): String {
        val params = "autoplay=1&controls=0&rel=0&playsinline=1&iv_load_policy=3&fs=0&disablekb=1&enablejsapi=1&origin=" +
            Uri.encode(origin)
        val src = if (stream.video != null) {
            "https://www.youtube.com/embed/${Uri.encode(stream.video)}?$params"
        } else {
            "https://www.youtube.com/embed/live_stream?channel=${Uri.encode(stream.channel)}&$params"
        }
        return """
            <!DOCTYPE html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
            <style>html,body{margin:0;padding:0;height:100%;background:#000;overflow:hidden}
            iframe{position:fixed;top:0;left:0;width:100%;height:100%;border:0}</style></head>
            <body><iframe id="p" src="${src}" allow="autoplay; encrypted-media; picture-in-picture" allowfullscreen></iframe>
            <script>
              function onYouTubeIframeAPIReady() {
                new YT.Player('p', {events: {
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

    /**
     * Сообщения от страницы со встроенным плеером. Вызываются не в главном потоке.
     * Сообщения от уже закрытой страницы (owner — не текущая) не учитываются.
     */
    private inner class YouTubeBridge(private val stream: TvStream.YouTube, private val owner: WebView) {
        @JavascriptInterface
        fun ready() = runOnUiThread { Log.i(TAG, "youtube ready ${channel.id}") }

        @JavascriptInterface
        fun state(s: Int) = runOnUiThread {
            if (web !== owner) return@runOnUiThread
            when (s) {
                1 -> {
                    Log.i(TAG, "playing ${channel.id} (youtube)")
                    timeoutJob?.cancel()
                    hideStatus()
                }
                3 -> if (statusBox.visibility != View.VISIBLE) showStatus(tr("Загрузка…", "Завантаження…"))
                0 -> showError(tr("Трансляция закончилась", "Трансляція закінчилася"))
                else -> Unit
            }
        }

        @JavascriptInterface
        fun error(code: Int) = runOnUiThread {
            if (web !== owner) return@runOnUiThread
            Log.w(TAG, "youtube error $code ${channel.id}")
            when (code) {
                // Видео не найдено: канал сейчас не ведёт трансляцию
                100 -> youtubeFailed(stream, tr("Канал сейчас не ведёт трансляцию на YouTube", "Канал зараз не веде трансляцію на YouTube"), allowApp = false)
                // Встраивание запрещено владельцем, или YouTube не принял встроенный плеер
                101, 150, 152, 153 -> youtubeFailed(stream, tr("YouTube не разрешил показ этого эфира во встроенном плеере", "YouTube не дозволив показ цього ефіру у вбудованому плеєрі"), allowApp = true)
                -1 -> youtubeFailed(stream, tr("Нет связи с YouTube", "Немає зв'язку з YouTube"), allowApp = false)
                else -> youtubeFailed(stream, tr("Плеер YouTube сообщил об ошибке $code", "Плеєр YouTube повідомив про помилку $code"), allowApp = true)
            }
        }
    }

    /** Встроенный плеер не справился: следующий источник, а если его нет — приложение YouTube. */
    private fun youtubeFailed(stream: TvStream.YouTube, message: String, allowApp: Boolean) {
        if (stopped) return
        timeoutJob?.cancel()
        if (index + 1 < sources.size) {
            nextSource(message)
            return
        }
        val app = if (allowApp) YOUTUBE_APPS.firstOrNull { isInstalled(it) } else null
        if (app == null) {
            lastError = message
            stopPlayback()
            showError(message)
            return
        }
        stopPlayback()
        showStatus(tr("Открываем эфир в приложении YouTube…", "Відкриваємо ефір у застосунку YouTube…"))
        job = lifecycleScope.launch {
            val video = stream.video ?: stream.channel?.let { runCatching { graph.tv.resolver.youtubeLiveVideo(it) }.getOrNull() }
            val url = if (video != null) "https://www.youtube.com/watch?v=$video" else "https://www.youtube.com/channel/${stream.channel}/live"
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(app))
                finish()
            } catch (e: ActivityNotFoundException) {
                showError(message)
            }
        }
    }

    private fun isInstalled(pkg: String): Boolean =
        runCatching { packageManager.getPackageInfo(pkg, 0) }.isSuccess

    // ---- Пульт ----

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // «Вверх», пока видна строка с названием канала, «Меню» или «Формат экрана» — сменить режим экрана
        val scaleKey = event.keyCode == KeyEvent.KEYCODE_MENU || event.keyCode == KeyEvent.KEYCODE_TV_ZOOM_MODE ||
            (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && ::info.isInitialized && info.visibility == View.VISIBLE && statusBox.visibility != View.VISIBLE)
        if (scaleKey && event.action == KeyEvent.ACTION_DOWN && ::scaleChip.isInitialized) {
            if (event.repeatCount == 0) scaler.next()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                -> {
                    // Канал не открылся: OK — попробовать ещё раз
                    if (statusBox.visibility == View.VISIBLE && statusSpinner.visibility != View.VISIBLE &&
                        (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER)
                    ) {
                        startSource(0)
                    }
                    showInfo()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    player?.let { p ->
                        p.playWhenReady = when (event.keyCode) {
                            KeyEvent.KEYCODE_MEDIA_PLAY -> true
                            KeyEvent.KEYCODE_MEDIA_PAUSE -> false
                            else -> !p.playWhenReady
                        }
                    }
                    web?.evaluateJavascript(
                        "(function(){var p=YT.get&&YT.get('p');if(!p)return;" +
                            "if(p.getPlayerState()==1)p.pauseVideo();else p.playVideo();})()",
                        null,
                    )
                    return true
                }
            }
        }
        if (event.action == KeyEvent.ACTION_UP && event.keyCode in setOf(
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            )
        ) {
            return true
        }
        return super.dispatchKeyEvent(event)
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
    }

    private fun showError(text: String) {
        Log.i(TAG, "error shown: $text")
        statusSpinner.visibility = View.GONE
        statusText.text = text
        statusHint.text = if (tv) tr("OK — попробовать ещё раз  •  Назад — к списку каналов", "OK — спробувати ще раз  •  Назад — до списку каналів")
        else tr("Коснитесь — попробовать ещё раз  •  Назад — к списку каналов", "Торкніться — спробувати ще раз  •  Назад — до списку каналів")
        statusHint.visibility = View.VISIBLE
        statusBox.visibility = View.VISIBLE
        showInfo()
    }

    /** Название канала и что идёт сейчас — на 6 секунд. */
    private fun showInfo() {
        val now = System.currentTimeMillis()
        val nn = graph.tv.epg.value.nowNext(channel.id, now)
        infoTitle.text = channel.name
        val current = nn?.now
        if (current != null) {
            infoNow.text = tr("Сейчас", "Зараз") + "  ${formatTime(current.start)}–${formatTime(current.end)}  ${current.title}"
            infoProgress.progress = (current.progress(now) * 1000).toInt()
            infoProgress.visibility = View.VISIBLE
        } else {
            infoNow.text = channel.note?.replaceFirstChar { it.uppercase() } ?: tr("Прямой эфир", "Прямий ефір")
            infoProgress.visibility = View.GONE
        }
        val next = nn?.next
        infoNext.text = next?.let { tr("Далее", "Далі") + "  ${formatTime(it.start)}  ${it.title}" }.orEmpty()
        infoNext.visibility = if (next != null) View.VISIBLE else View.GONE
        info.visibility = View.VISIBLE
        infoJob?.cancel()
        infoJob = lifecycleScope.launch {
            delay(6_000)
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
        playerView = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
            isFocusable = false
        }
        playerView.applyVideoScale(scaler.current, null)
        root.addView(playerView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Касания (телефон): над видео и над страницей YouTube — она вставляется под этот слой
        val touchLayer = View(this).apply {
            isFocusable = false
            setOnClickListener { onTap() }
        }
        scaler.attachPinch(touchLayer)
        root.addView(touchLayer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Подключение / ошибка — по центру
        statusSpinner = ProgressBar(this)
        statusText = text(22f, bold = true).apply { maxLines = 3; gravity = Gravity.CENTER }
        statusHint = text(16f, 0xFFB0B8C4.toInt()).apply { gravity = Gravity.CENTER }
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

        // Название канала и программа — внизу
        infoTitle = text(26f, bold = true)
        val live = text(13f, bold = true).apply {
            text = "LIVE"
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = GradientDrawable().apply { cornerRadius = dp(5).toFloat(); setColor(0xFFE53935.toInt()) }
        }
        // Режим экрана: на телефоне — нажать, на ТВ — «вверх» на пульте
        scaleChip = text(15f).apply {
            text = scaleLabel(scaler.current)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0x66FFFFFF) }
            setOnClickListener { scaler.next() }
            isFocusable = false
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(live, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(12) })
            addView(infoTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(scaleChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(16) })
        }
        infoNow = text(19f)
        infoProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(0xFFE53935.toInt())
        }
        infoNext = text(16f, 0xFFB0B8C4.toInt())
        info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(48), dp(20), dp(48), dp(28))
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xE6000000.toInt(), 0x00000000))
            addView(titleRow)
            addView(infoNow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            addView(infoProgress, LinearLayout.LayoutParams(dp(420), dp(6)).apply { topMargin = dp(6) })
            addView(infoNext, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        }
        root.addView(info, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        return root
    }
}
