package com.torrkino.tv.ui

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import com.torrkino.tv.graph

/**
 * На чём запущено приложение: телевизор (приставка, проектор) — управление пультом, всегда горизонтально;
 * или телефон (планшет) — касания, экран поворачивается.
 */
object Device {
    /** Значения настройки «Вид интерфейса». */
    const val MODE_AUTO = "auto"
    const val MODE_TV = "tv"
    const val MODE_PHONE = "phone"

    /** Положение экрана в плеере на телефоне (кнопка «⟳ Поворот»). */
    const val ORIENT_LANDSCAPE = "landscape"
    const val ORIENT_PORTRAIT = "portrait"
    const val ORIENT_AUTO = "auto"

    /** Следующее положение по кнопке: горизонтально → вертикально → авто. */
    fun nextOrientation(mode: String): String = when (mode) {
        ORIENT_LANDSCAPE -> ORIENT_PORTRAIT
        ORIENT_PORTRAIT -> ORIENT_AUTO
        else -> ORIENT_LANDSCAPE
    }

    /** Устройство похоже на телевизор: режим ТВ, Android TV (leanback) или нет сенсорного экрана. */
    fun looksLikeTv(context: Context): Boolean {
        val ui = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        if (ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
        val pm = context.packageManager
        if (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return true
        return !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
    }

    /** Показывать интерфейс телевизора: по настройке, а по умолчанию — по устройству. */
    fun isTv(context: Context): Boolean = when (context.graph.prefs.uiMode) {
        MODE_TV -> true
        MODE_PHONE -> false
        else -> looksLikeTv(context)
    }

    /**
     * Ориентация экрана: на телевизоре — горизонтально; на телефоне интерфейс поворачивается вслед за телефоном
     * (если поворот не заблокирован), а видео — как выбрано кнопкой «⟳ Поворот» в плеере:
     * горизонтально (любой стороной, по умолчанию), вертикально или как держите телефон.
     */
    fun applyOrientation(activity: Activity, video: Boolean) {
        activity.requestedOrientation = when {
            isTv(activity) -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            video -> when (activity.graph.prefs.playerOrientation) {
                ORIENT_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                ORIENT_AUTO -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        }
    }
}
