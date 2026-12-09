@file:androidx.annotation.OptIn(UnstableApi::class)

package com.torrkino.tv.player

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.torrkino.core.util.tr
import com.torrkino.tv.data.AppPrefs
import kotlin.math.roundToInt

/** Как видео заполняет экран. */
enum class VideoScale(val id: String, val resizeMode: Int) {
    FIT("fit", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    ZOOM("zoom", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    STRETCH("stretch", AspectRatioFrameLayout.RESIZE_MODE_FILL),

    /** Исходный размер: пиксель видео — пиксель экрана, без увеличения. */
    ORIGINAL("original", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    ;

    val label: String
        get() = when (this) {
            FIT -> tr("Вписать", "Вписати")
            ZOOM -> tr("Заполнить", "Заповнити")
            STRETCH -> tr("Растянуть", "Розтягнути")
            ORIGINAL -> "100%"
        }

    val hint: String
        get() = when (this) {
            FIT -> tr("весь кадр, по краям могут быть чёрные полосы", "весь кадр, по краях можуть бути чорні смуги")
            ZOOM -> tr("без чёрных полос, края кадра обрезаются", "без чорних смуг, краї кадру обрізаються")
            STRETCH -> tr("на весь экран, пропорции искажаются", "на весь екран, пропорції спотворюються")
            ORIGINAL -> tr(
                "исходный размер видео, без увеличения: 720p — меньше экрана, 4K — середина кадра",
                "початковий розмір відео, без збільшення: 720p — менше за екран, 4K — середина кадру",
            )
        }

    fun next(): VideoScale = entries[(ordinal + 1) % entries.size]

    companion object {
        fun of(id: String?): VideoScale = entries.firstOrNull { it.id == id } ?: FIT
    }
}

/**
 * Режим экрана в плеере: переключается кнопкой или щипком двумя пальцами (на телефоне),
 * выбор запоминается для всех видео.
 */
class VideoScaler(private val prefs: AppPrefs, private val onChange: (VideoScale) -> Unit) {
    var current: VideoScale = VideoScale.of(prefs.videoScale)
        private set

    fun next() = set(current.next())

    fun set(v: VideoScale) {
        current = v
        prefs.videoScale = v.id
        onChange(v)
    }

    /**
     * Щипок: развести пальцы — «Заполнить», свести — «Вписать». Пока на экране два пальца,
     * касания не доходят до плеера (иначе он показывал бы и прятал панель управления).
     */
    @SuppressLint("ClickableViewAccessibility")
    fun attachPinch(view: View) {
        var factor = 1f
        var pinching = false
        val detector = ScaleGestureDetector(
            view.context,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    factor = 1f
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    factor *= detector.scaleFactor
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    when {
                        factor > 1.15f && current == VideoScale.ORIGINAL -> set(VideoScale.FIT)
                        factor > 1.15f && current == VideoScale.FIT -> set(VideoScale.ZOOM)
                        factor < 0.87f && current == VideoScale.FIT -> set(VideoScale.ORIGINAL)
                        factor < 0.87f && current != VideoScale.ORIGINAL -> set(VideoScale.FIT)
                    }
                }
            },
        )
        view.setOnTouchListener { _, e ->
            detector.onTouchEvent(e)
            if (e.pointerCount > 1) pinching = true
            val consumed = pinching
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) pinching = false
            consumed
        }
    }
}

/**
 * Режим экрана для плеера ExoPlayer. «100%» — область видео ровно в размер кадра (с учётом
 * неквадратных пикселей) по центру: меньше экрана — вокруг чёрное, больше — видна середина.
 * Остальные режимы — область на весь экран, а дальше решает resizeMode.
 */
fun PlayerView.applyVideoScale(v: VideoScale, size: VideoSize?) {
    resizeMode = v.resizeMode
    @Suppress("DiscouragedApi")
    val frameId = resources.getIdentifier("exo_content_frame", "id", context.packageName)
    val frame = (if (frameId != 0) findViewById<View>(frameId) else null)
    val lp = frame?.layoutParams as? FrameLayout.LayoutParams
    if (frame == null || lp == null) {
        Log.w("TorrKinoPlayer", "video frame not found")
        return
    }
    var w = ViewGroup.LayoutParams.MATCH_PARENT
    var h = ViewGroup.LayoutParams.MATCH_PARENT
    if (v == VideoScale.ORIGINAL && size != null && size.width > 0 && size.height > 0) {
        val ratio = if (size.pixelWidthHeightRatio > 0f) size.pixelWidthHeightRatio else 1f
        w = (size.width * ratio).roundToInt()
        h = size.height
    }
    if (lp.width != w || lp.height != h || lp.gravity != Gravity.CENTER) {
        lp.width = w
        lp.height = h
        lp.gravity = Gravity.CENTER
        frame.layoutParams = lp
        Log.i("TorrKinoPlayer", "frame ${w}x$h")
    }
}

/** Видео на весь экран: на телефоне прячутся строка состояния и кнопки навигации, картинка заходит под вырез камеры. */
fun Activity.enterVideoFullscreen() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }
    WindowCompat.getInsetsController(window, window.decorView).apply {
        hide(WindowInsetsCompat.Type.systemBars())
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}
