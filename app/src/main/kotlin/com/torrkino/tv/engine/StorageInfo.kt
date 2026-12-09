package com.torrkino.tv.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Environment
import java.io.File

/** Подключённая флешка (папка приложения на ней). */
data class UsbStorage(val dir: File, val freeBytes: Long, val totalBytes: Long)

object StorageInfo {
    /** Флешки и карты памяти, на которые приложение может писать без разрешений. */
    fun usbStorages(context: Context): List<UsbStorage> =
        context.getExternalFilesDirs(null).filterNotNull().mapNotNull { dir ->
            val removable = runCatching { Environment.isExternalStorageRemovable(dir) }.getOrDefault(false)
            val mounted = runCatching { Environment.getExternalStorageState(dir) == Environment.MEDIA_MOUNTED }.getOrDefault(false)
            if (!removable || !mounted) return@mapNotNull null
            val cache = File(dir, "torrkino-cache")
            if (!cache.exists() && !cache.mkdirs()) return@mapNotNull null
            UsbStorage(cache, dir.usableSpace, dir.totalSpace)
        }

    /** Объём оперативной памяти ТВ в байтах. */
    fun totalRam(context: Context): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.totalMem
    }

    /** Мало памяти (1–1,5 ГБ, как у бюджетных ТВ): уменьшаем буферы. */
    fun isLowRam(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return am.isLowRamDevice || totalRam(context) < 1800L * 1024 * 1024
    }
}
