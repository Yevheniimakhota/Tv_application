@file:androidx.annotation.OptIn(UnstableApi::class)

package com.torrkino.tv.player

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Build
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import com.torrkino.tv.data.AppPrefs

/** Как видео заполняет экран. */
enum class VideoScale(val id: String, val label: String, val hint: String, val resizeMode: Int) {
    FIT("fit", "Вписать", "весь кадр, по краям могут быть чёрные полосы", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    ZOOM("zoom", "Заполнить", "без чёрных полос, края кадра обрезаются", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    STRETCH("stretch", "Растянуть", "на весь экран, пропорции искажаются", AspectRatioFrameLayout.RESIZE_MODE_FILL),
    ;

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
                        factor > 1.15f && current == VideoScale.FIT -> set(VideoScale.ZOOM)
                        factor < 0.87f && current != VideoScale.FIT -> set(VideoScale.FIT)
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
