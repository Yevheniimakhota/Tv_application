package com.torrkino.tv.player

import com.torrkino.core.util.Lang
import com.torrkino.core.util.tr
import com.torrkino.tv.applyAppLanguage
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.PlayerView
import com.torrkino.core.search.UserFacingException
import com.torrkino.core.torrserver.TorrServerClient
import com.torrkino.core.torrserver.TorrentStatus
import com.torrkino.core.util.formatSize
import com.torrkino.core.util.formatSpeed
import com.torrkino.tv.engine.StorageInfo
import com.torrkino.tv.graph
import com.torrkino.tv.ui.Device
import com.torrkino.tv.ui.torrent.formatTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Плеер. Порядок работы:
 *  1. убедиться, что движок работает и торрент в нём есть;
 *  2. набрать буфер (предзагрузка движком) — с прогрессом и кнопкой «Смотреть сейчас»;
 *  3. играть поток с движка; при сбоях сети — автоматически восстанавливаться с той же позиции.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_HASH = "hash"
        private const val EXTRA_FILE_ID = "file_id"
        private const val EXTRA_FILE_NAME = "file_name"
        private const val EXTRA_TITLE = "title"
        private const val MAX_RETRIES = 6

        fun intent(context: Context, hash: String, fileId: Int, fileName: String, title: String): Intent =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_HASH, hash)
                .putExtra(EXTRA_FILE_ID, fileId)
                .putExtra(EXTRA_FILE_NAME, fileName)
                .putExtra(EXTRA_TITLE, title)
    }

    private val graph by lazy { applicationContext.graph }

    private lateinit var hash: String
    private var fileId: Int = 0
    private lateinit var fileName: String
    private lateinit var title: String

    private lateinit var playerView: PlayerView
    private lateinit var overlay: LinearLayout
    private lateinit var overlayTitle: TextView
    private lateinit var overlayStatus: TextView
    private lateinit var overlayProgress: ProgressBar
    private lateinit var btnPrimary: Button
    private lateinit var btnSecondary: Button
    private lateinit var badge: TextView
    private lateinit var info: TextView
    private lateinit var scaler: VideoScaler
    private lateinit var scaleButton: Button

    private var player: ExoPlayer? = null
    private var prepareJob: Job? = null
    private var preloadJob: Job? = null
    private var statsJob: Job? = null
    private var recoverJob: Job? = null

    /** С какой позиции начать (продолжение просмотра или восстановление после сбоя). */
    private var resumePosition = 0L
    /** Подготовка завершена, плеер уже запускался. */
    private var playbackStarted = false
    private var stopped = false
    private var errorRetries = 0
    private var lastErrorAt = 0L

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        applyAppLanguage()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hash = intent.getStringExtra(EXTRA_HASH) ?: return finish()
        fileId = intent.getIntExtra(EXTRA_FILE_ID, 1)
        fileName = intent.getStringExtra(EXTRA_FILE_NAME) ?: "video"
        title = intent.getStringExtra(EXTRA_TITLE) ?: fileName

        Device.applyOrientation(this, video = true)
        setContentView(buildViews())
        enterVideoFullscreen()
        resumePosition = graph.prefs.savedPosition(hash, fileId)

        onBackPressedDispatcher.addCallback(this) {
            if (overlay.visibility != View.VISIBLE && playerView.isControllerFullyVisible) {
                playerView.hideController()
            } else {
                finish()
            }
        }
        // Позиция сохраняется и во время просмотра: если ТВ выключат из розетки, продолжим почти с того же места
        lifecycleScope.launch {
            while (true) {
                delay(30_000)
                if (player?.isPlaying == true) savePosition()
            }
        }
        prepare()
    }

    // ------------------------------------------------------------------ подготовка

    private fun prepare() {
        prepareJob?.cancel()
        showOverlay(title, tr("Подготовка…", "Підготовка…"), indeterminate = true, primary = null, secondary = tr("Назад", "Назад") to { finish() })
        prepareJob = lifecycleScope.launch {
            try {
                val ts = ensureTorrent()
                if (resumePosition < 60_000) {
                    resumePosition = 0
                    runPreload(ts)
                }
                startPlayback()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showError(messageOf(e))
            }
        }
    }

    /** Движок запущен, торрент добавлен и метаданные получены. */
    private suspend fun ensureTorrent(): TorrServerClient {
        val opened = graph.playback.current?.takeIf { it.hash == hash }
        if (opened != null) return graph.playback.ensureLoaded(opened)
        val ts = graph.engine.ensureRunning()
        if (ts.get(hash) == null) ts.addLink(hash, title)
        return ts
    }

    private suspend fun runPreload(ts: TorrServerClient) {
        showOverlay(
            title, tr("Набираем буфер…", "Набираємо буфер…"), indeterminate = true,
            primary = tr("Смотреть сейчас", "Дивитися зараз") to { preloadJob?.cancel() },
            secondary = tr("Назад", "Назад") to { finish() },
        )
        val started = System.currentTimeMillis()
        preloadJob = lifecycleScope.launch { runCatching { ts.preload(hash, fileId) } }
        statsJob?.cancel()
        statsJob = lifecycleScope.launch {
            while (isActive) {
                runCatching { ts.get(hash) }.getOrNull()?.let { updatePreloadUi(it, started) }
                delay(700)
            }
        }
        preloadJob?.join()
        statsJob?.cancel()
    }

    private fun updatePreloadUi(st: TorrentStatus, started: Long) {
        if (st.preloadSize > 0) {
            overlayProgress.isIndeterminate = false
            overlayProgress.progress = (st.preloadedBytes * 1000 / st.preloadSize).toInt().coerceIn(0, 1000)
        }
        val sb = StringBuilder()
        if (st.preloadSize > 0) {
            sb.append(tr("Буфер: ${formatSize(st.preloadedBytes)} из ${formatSize(st.preloadSize)}", "Буфер: ${formatSize(st.preloadedBytes)} з ${formatSize(st.preloadSize)}")).append("\n")
        }
        sb.append(
            tr(
                "Скорость ${formatSpeed(st.downloadSpeed)} • пиров ${st.activePeers} из ${st.totalPeers} • сидов ${st.connectedSeeders}",
                "Швидкість ${formatSpeed(st.downloadSpeed)} • пірів ${st.activePeers} з ${st.totalPeers} • сідів ${st.connectedSeeders}",
            ),
        )
        val waited = (System.currentTimeMillis() - started) / 1000
        if (waited > 40 && st.downloadSpeed < 300 * 1024) {
            sb.append("\n\n").append(
                tr(
                    "Медленно: у раздачи мало раздающих. Можно начать смотреть сейчас (возможны паузы) или выбрать раздачу с бо́льшим числом сидов.",
                    "Повільно: у роздачі мало тих, хто роздає. Можна почати дивитися зараз (можливі паузи) або вибрати роздачу з більшою кількістю сідів.",
                ),
            )
        }
        overlayStatus.text = sb.toString()
    }

    // ------------------------------------------------------------------ воспроизведение

    private fun startPlayback() {
        hideOverlay()
        val p = player ?: buildPlayer().also {
            player = it
            playerView.player = it
        }
        p.setMediaItem(mediaItem(), resumePosition)
        p.prepare()
        p.playWhenReady = true
        if (resumePosition > 0 && !playbackStarted) {
            showInfo(tr("Продолжаем с ", "Продовжуємо з ") + formatTime(resumePosition))
        }
        playbackStarted = true
        playerView.requestFocus()
    }

    private fun mediaItem(): MediaItem = MediaItem.Builder()
        .setUri(graph.engine.client.streamUrl(hash, fileId, fileName))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
        .build()

    private fun buildPlayer(): ExoPlayer {
        val lowRam = StorageInfo.isLowRam(this)
        val mb = 1024 * 1024
        // Буфер плеера в памяти. Основной запас держит движок в своём кеше.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(20_000, if (lowRam) 50_000 else 90_000, 2_500, 6_000)
            .setTargetBufferBytes(if (lowRam) 32 * mb else 64 * mb)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        val http = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(10_000)
            // Движок отдаёт данные по мере скачивания: ждём дольше обычного
            .setReadTimeoutMs(45_000)
            .setUserAgent("TorrKino")
        val extractors = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
        val sources = DefaultMediaSourceFactory(http, extractors)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(8))
        val renderers = DefaultRenderersFactory(this)
            // Сначала аппаратные декодеры ТВ, если не умеют (DTS, TrueHD...) — программный FFmpeg
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        val p = ExoPlayer.Builder(this, renderers)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(sources)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .build()
        // Дорожка на языке интерфейса (украинская или русская), затем другая из двух; субтитры выключены
        val audio = if (Lang.isUk) arrayOf("uk", "ukr", "ru", "rus", "en") else arrayOf("ru", "rus", "uk", "ukr", "en")
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages(*audio)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> showBufferStats()
                    Player.STATE_READY -> {
                        hideBadge()
                        if (System.currentTimeMillis() - lastErrorAt > 60_000) errorRetries = 0
                    }
                    Player.STATE_ENDED -> {
                        savePosition()
                        finish()
                    }
                    else -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) = handleError(error)

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (::scaler.isInitialized) playerView.applyVideoScale(scaler.current, videoSize)
            }
        })
        return p
    }

    private fun showBufferStats() {
        statsJob?.cancel()
        badge.text = tr("Буферизация…", "Буферизація…")
        badge.visibility = View.VISIBLE
        statsJob = lifecycleScope.launch {
            delay(1200)
            while (isActive) {
                val st = runCatching { graph.engine.client.get(hash) }.getOrNull()
                if (st != null) {
                    badge.text = tr(
                        "Буферизация… ${formatSpeed(st.downloadSpeed)} • пиров ${st.activePeers} • сидов ${st.connectedSeeders}",
                        "Буферизація… ${formatSpeed(st.downloadSpeed)} • пірів ${st.activePeers} • сідів ${st.connectedSeeders}",
                    )
                }
                delay(1000)
            }
        }
    }

    private var infoJob: Job? = null

    /** Короткое сообщение в левом верхнем углу, само исчезает. */
    private fun showInfo(text: String) {
        info.text = text
        info.visibility = View.VISIBLE
        infoJob?.cancel()
        infoJob = lifecycleScope.launch {
            delay(5_000)
            info.visibility = View.GONE
        }
    }

    private fun hideBadge() {
        statsJob?.cancel()
        badge.visibility = View.GONE
    }

    private fun handleError(error: PlaybackException) {
        player?.currentPosition?.takeIf { it > 0 }?.let { resumePosition = it }
        savePosition()
        val code = error.errorCode
        val unsupported = code in 4000..4999 || code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
        if (unsupported) {
            showError(
                tr(
                    "Телевизор не может воспроизвести этот файл (${error.errorCodeName}).\n" +
                        "Выберите другую раздачу: например, 1080p вместо 4K или без HDR.",
                    "Пристрій не може відтворити цей файл (${error.errorCodeName}).\n" +
                        "Виберіть іншу роздачу: наприклад, 1080p замість 4K або без HDR.",
                ),
            )
            return
        }
        if (errorRetries >= MAX_RETRIES) {
            showError(
                tr(
                    "Воспроизведение прервалось (${error.errorCodeName}).\n" +
                        "Проверьте интернет или выберите раздачу с бо́льшим числом сидов.",
                    "Відтворення перервалося (${error.errorCodeName}).\n" +
                        "Перевірте інтернет або виберіть роздачу з більшою кількістю сідів.",
                ),
            )
            return
        }
        errorRetries++
        lastErrorAt = System.currentTimeMillis()
        badge.text = tr(
            "Восстанавливаем воспроизведение… (попытка $errorRetries из $MAX_RETRIES)",
            "Відновлюємо відтворення… (спроба $errorRetries з $MAX_RETRIES)",
        )
        badge.visibility = View.VISIBLE
        recoverJob?.cancel()
        recoverJob = lifecycleScope.launch {
            delay(1500L * errorRetries)
            runCatching { ensureTorrent() }
            val p = player ?: return@launch
            p.setMediaItem(mediaItem(), resumePosition)
            p.prepare()
            p.playWhenReady = true
        }
    }

    private fun savePosition() {
        val p = player ?: return
        val pos = p.currentPosition
        if (pos > 5_000) {
            resumePosition = pos
            val duration = p.duration.takeIf { it > 0 } ?: 0
            graph.prefs.savePosition(hash, fileId, pos, duration)
            graph.history.updateProgress(hash, fileId, pos, duration)
        }
    }

    private fun messageOf(e: Exception): String = when (e) {
        is UserFacingException -> e.message ?: tr("Ошибка", "Помилка")
        else -> tr("Ошибка", "Помилка") + ": ${e.javaClass.simpleName}: ${e.message}"
    }

    // ------------------------------------------------------------------ жизненный цикл

    override fun onStart() {
        super.onStart()
        if (stopped) {
            stopped = false
            if (playbackStarted) {
                lifecycleScope.launch {
                    try {
                        ensureTorrent()
                        startPlayback()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        showError(messageOf(e))
                    }
                }
            } else {
                prepare()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        stopped = true
        savePosition()
        listOf(prepareJob, preloadJob, statsJob, recoverJob, infoJob).forEach { it?.cancel() }
        player?.release()
        player = null
        playerView.player = null
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (overlay.visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
        // Кнопка «Меню» или «Формат экрана» на пульте — сменить режим экрана
        if (event.keyCode == KeyEvent.KEYCODE_MENU || event.keyCode == KeyEvent.KEYCODE_TV_ZOOM_MODE) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                scaler.next()
                playerView.showController()
            }
            return true
        }
        if (handleScaleButtonKey(event)) return true
        if (event.action == KeyEvent.ACTION_DOWN && !playerView.isControllerFullyVisible) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    player?.seekBack()
                    playerView.showController()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    player?.seekForward()
                    playerView.showController()
                    return true
                }
            }
        }
        return playerView.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
    }

    // ------------------------------------------------------------------ интерфейс

    private fun showOverlay(
        heading: String,
        status: String,
        indeterminate: Boolean,
        primary: Pair<String, () -> Unit>?,
        secondary: Pair<String, () -> Unit>?,
        showProgress: Boolean = true,
    ) {
        overlayTitle.text = heading
        overlayStatus.text = status
        overlayProgress.visibility = if (showProgress) View.VISIBLE else View.GONE
        overlayProgress.isIndeterminate = indeterminate
        overlayProgress.progress = 0
        configureButton(btnPrimary, primary)
        configureButton(btnSecondary, secondary)
        overlay.visibility = View.VISIBLE
        (if (primary != null) btnPrimary else btnSecondary).requestFocus()
    }

    private fun configureButton(b: Button, spec: Pair<String, () -> Unit>?) {
        if (spec == null) {
            b.visibility = View.GONE
            b.setOnClickListener(null)
        } else {
            b.visibility = View.VISIBLE
            b.text = spec.first
            b.setOnClickListener { spec.second() }
        }
    }

    private fun hideOverlay() {
        overlay.visibility = View.GONE
    }

    private fun showError(message: String) {
        hideBadge()
        player?.stop()
        showOverlay(
            tr("Не получилось воспроизвести", "Не вдалося відтворити"), message, indeterminate = false,
            primary = tr("Повторить", "Повторити") to {
                errorRetries = 0
                if (playbackStarted && resumePosition >= 60_000) {
                    lifecycleScope.launch {
                        try {
                            ensureTorrent()
                            startPlayback()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            showError(messageOf(e))
                        }
                    }
                } else {
                    prepare()
                }
            },
            secondary = tr("Назад", "Назад") to { finish() },
            showProgress = false,
        )
    }

    private fun rounded(color: Int, radiusDp: Int = 12): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    /** Кнопка с хорошо заметным фокусом для пульта: в фокусе — белая и чуть крупнее. */
    private fun tvButton(): Button = Button(this).apply {
        textSize = 18f
        isAllCaps = false
        stateListAnimator = null
        minHeight = 0
        minimumHeight = 0
        setPadding(dp(24), dp(12), dp(24), dp(12))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), rounded(Color.WHITE))
            addState(intArrayOf(android.R.attr.state_pressed), rounded(0xFFDDDDDD.toInt()))
            addState(intArrayOf(), rounded(0xFF2E3440.toInt()))
        }
        setTextColor(
            ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_pressed), intArrayOf()),
                intArrayOf(Color.BLACK, Color.BLACK, Color.WHITE),
            ),
        )
        isFocusable = true
        setOnFocusChangeListener { v, focused ->
            v.animate().scaleX(if (focused) 1.08f else 1f).scaleY(if (focused) 1.08f else 1f).setDuration(120).start()
        }
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun scaleLabel(v: VideoScale) = tr("⛶ Экран: ", "⛶ Екран: ") + v.label

    /** Коротко, чтобы на узком экране не наезжать на «⛶ Экран»; что выбрано — во всплывающей подсказке. */
    private fun orientationLabel() = tr("⟳ Поворот", "⟳ Поворот")

    /** Телефон: кнопка «⟳ Поворот» — горизонтально → вертикально → как держите телефон. */
    private fun rotateButton(): Button = tvButton().apply {
        id = View.generateViewId()
        textSize = 15f
        setPadding(dp(16), dp(8), dp(16), dp(8))
        text = orientationLabel()
        setOnClickListener {
            val next = Device.nextOrientation(graph.prefs.playerOrientation)
            graph.prefs.playerOrientation = next
            Device.applyOrientation(this@PlayerActivity, video = true)
            Log.i("TorrKinoPlayer", "orientation $next")
            showInfo(
                when (next) {
                    Device.ORIENT_PORTRAIT -> tr("Экран: вертикально", "Екран: вертикально")
                    Device.ORIENT_AUTO -> tr("Экран поворачивается вслед за телефоном", "Екран повертається слідом за телефоном")
                    else -> tr("Экран: горизонтально (любой стороной)", "Екран: горизонтально (будь-яким боком)")
                },
            )
            playerView.showController()
        }
    }

    /**
     * Кнопка режима экрана — в правом верхнем углу панели управления: появляется и прячется вместе с ней.
     * С пульта: «вверх» с кнопок панели.
     */
    private fun addScaleButton() {
        scaleButton = tvButton().apply {
            id = View.generateViewId()
            textSize = 15f
            setPadding(dp(16), dp(8), dp(16), dp(8))
            text = scaleLabel(scaler.current)
            setOnClickListener {
                scaler.next()
                playerView.showController()
            }
        }
        val params = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
            .apply { setMargins(dp(24), dp(20), dp(24), dp(20)) }
        val controller = mediaId("exo_controller")?.let { playerView.findViewById<View>(it) } as? FrameLayout
        // Телефон: рядом — кнопка поворота экрана (телевизор не поворачивается)
        if (!Device.isTv(this)) {
            val rotate = rotateButton()
            val rotateParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
                .apply { setMargins(dp(24), dp(20), dp(24), dp(20)) }
            if (controller != null) {
                controller.addView(rotate, rotateParams)
            } else {
                (playerView.parent as? FrameLayout ?: playerView.rootView as? FrameLayout)?.addView(rotate, rotateParams)
            }
        }
        if (controller != null) {
            controller.addView(scaleButton, params)
            val playPause = mediaId("exo_play_pause")
            listOf("exo_play_pause", "exo_rew", "exo_ffwd", "exo_prev", "exo_next", "exo_progress", "exo_settings").forEach { name ->
                mediaId(name)?.let { controller.findViewById<View>(it) }?.nextFocusUpId = scaleButton.id
            }
            playPause?.let { scaleButton.nextFocusDownId = it }
        } else {
            // Панели нет (другая версия плеера) — кнопка поверх видео, всегда видна
            (playerView.parent as? FrameLayout ?: playerView.rootView as? FrameLayout)?.addView(scaleButton, params)
        }
    }

    /**
     * Кнопка «⛶ Экран» с пульта, без расчёта на поиск фокуса Android (он мог увести на шестерёнку):
     * «вверх» с любой кнопки панели — на неё, «вниз» с неё — на паузу, ОК на ней срабатывает,
     * даже когда панель уже начала прятаться.
     */
    private fun handleScaleButtonKey(event: KeyEvent): Boolean {
        if (!::scaleButton.isInitialized || !scaleButton.isShown) return false
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                // Панель видна (или ещё гаснет) — сразу на кнопку; спрятанную панель покажет сам плеер
                if (scaleButton.hasFocus()) return false
                if (down) {
                    scaleButton.requestFocus()
                    playerView.showController()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!scaleButton.hasFocus()) return false
                if (down) {
                    mediaId("exo_play_pause")?.let { playerView.findViewById<View>(it) }?.requestFocus()
                    playerView.showController()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (!scaleButton.hasFocus()) return false
                if (down && event.repeatCount == 0) {
                    scaleButton.performClick()
                    // Нажатие мимо панели плеера не продлевает её показ: без этого панель пряталась
                    // через 5 с после последней стрелки, и следующее ОК терялось
                    playerView.showController()
                }
                return true
            }
        }
        return false
    }

    /** Идентификатор элемента стандартной панели плеера по имени (без жёсткой привязки к версии библиотеки). */
    @android.annotation.SuppressLint("DiscouragedApi")
    private fun mediaId(name: String): Int? = resources.getIdentifier(name, "id", packageName).takeIf { it != 0 }

    private fun buildViews(): View {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        playerView = PlayerView(this).apply {
            useController = true
            setShowSubtitleButton(false)
            setShowNextButton(false)
            setShowPreviousButton(false)
            setShowFastForwardButton(true)
            setShowRewindButton(true)
            controllerShowTimeoutMs = 5_000
            setKeepContentOnPlayerReset(true)
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            isFocusable = true
            isFocusableInTouchMode = true
        }
        scaler = VideoScaler(graph.prefs) { v ->
            Log.i("TorrKinoPlayer", "scale ${v.id}")
            playerView.applyVideoScale(v, player?.videoSize)
            scaleButton.text = scaleLabel(v)
            showInfo(tr("Экран: ", "Екран: ") + "${v.label} — ${v.hint}")
        }
        playerView.applyVideoScale(scaler.current, null)
        scaler.attachPinch(playerView)
        root.addView(playerView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        badge = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = GradientDrawable().apply {
                setColor(0xCC000000.toInt())
                cornerRadius = dp(10).toFloat()
            }
            visibility = View.GONE
        }
        root.addView(
            badge,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                .apply { setMargins(dp(24), dp(24), dp(24), dp(24)) },
        )

        info = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            // Длинная подсказка переносится, а не наезжает на кнопку «⛶ Экран» справа вверху
            maxWidth = (resources.displayMetrics.widthPixels * 0.65f).toInt()
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = rounded(0xCC000000.toInt(), 10)
            visibility = View.GONE
        }
        root.addView(
            info,
            // Телефон: ниже кнопки «⟳ Поворот» в левом верхнем углу
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START)
                .apply { setMargins(dp(24), if (Device.isTv(this@PlayerActivity)) dp(24) else dp(80), dp(24), dp(24)) },
        )

        overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(32), dp(28), dp(32), dp(28))
            background = GradientDrawable().apply {
                setColor(0xF01A1D24.toInt())
                cornerRadius = dp(18).toFloat()
            }
        }
        overlayTitle = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            maxLines = 3
        }
        overlayStatus = TextView(this).apply {
            setTextColor(0xFFB8C0CC.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(0, dp(12), 0, dp(12))
        }
        overlayProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
        }
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(18), 0, 0)
            // Кнопка в фокусе увеличивается — не обрезать её края
            clipChildren = false
            clipToPadding = false
        }
        overlay.clipChildren = false
        overlay.clipToPadding = false
        btnPrimary = tvButton()
        btnSecondary = tvButton()
        buttons.addView(btnPrimary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(16) })
        buttons.addView(btnSecondary)
        overlay.addView(overlayTitle)
        overlay.addView(overlayStatus)
        overlay.addView(overlayProgress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)))
        overlay.addView(buttons)
        root.addView(
            overlay,
            // На телефоне экран уже — окно не шире экрана
            FrameLayout.LayoutParams(minOf(dp(680), resources.displayMetrics.widthPixels - dp(32)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        addScaleButton()
        return root
    }
}
