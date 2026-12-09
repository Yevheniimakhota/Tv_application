package com.torrkino.tv.data

import android.content.Context
import android.util.Log
import com.torrkino.core.net.await
import com.torrkino.core.tv.TvConfig
import com.torrkino.core.tv.TvEpg
import com.torrkino.core.tv.TvResolver
import com.torrkino.core.tv.parseTvEpg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Телеканалы: ссылки на потоки и телепрограмма.
 *
 * Телепрограмму раз в день собирает проверка на GitHub (ветка epg). Приложение скачивает её
 * не чаще раза в 6 часов и хранит в своей папке (несколько десятков КБ).
 */
class TvRepository(
    context: Context,
    private val http: OkHttpClient,
    private val repo: String,
    private val config: () -> TvConfig,
) {
    val resolver = TvResolver(http)

    private val file = File(context.filesDir, "tv/epg.json")
    private val _epg = MutableStateFlow(TvEpg.EMPTY)
    val epg: StateFlow<TvEpg> = _epg

    private val mutex = Mutex()
    private var loadedFromDisk = false
    private var lastAttempt = 0L

    private fun epgUrl(): String =
        config().epgUrl?.takeIf { it.isNotBlank() } ?: "https://raw.githubusercontent.com/$repo/epg/epg.json"

    /** Показать сохранённую программу и при необходимости скачать свежую. */
    suspend fun refreshEpg(force: Boolean = false) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!loadedFromDisk) {
                loadedFromDisk = true
                if (file.exists()) {
                    runCatching { _epg.value = parseTvEpg(file.readText()) }.onFailure { Log.w(TAG, "bad epg cache", it) }
                }
            }
            val now = System.currentTimeMillis()
            val fresh = file.exists() && now - file.lastModified() < STALE_MS
            if (!force && (fresh || now - lastAttempt < RETRY_MS)) return@withLock
            lastAttempt = now
            try {
                val text = http.newCall(Request.Builder().url(epgUrl()).get().build()).await().use { r ->
                    if (r.isSuccessful) r.body?.string() else null
                } ?: return@withLock
                val parsed = parseTvEpg(text)
                file.parentFile?.mkdirs()
                File(file.parentFile, "epg.json.tmp").apply { writeText(text) }.renameTo(file)
                _epg.value = parsed
            } catch (e: Exception) {
                Log.w(TAG, "epg download failed", e)
            }
        }
    }

    companion object {
        private const val TAG = "TvRepository"
        private const val STALE_MS = 6 * 3600_000L
        private const val RETRY_MS = 15 * 60_000L
    }
}
