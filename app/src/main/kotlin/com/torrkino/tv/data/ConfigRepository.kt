package com.torrkino.tv.data

import android.content.Context
import android.util.Log
import com.torrkino.core.catalog.CatalogConfig
import com.torrkino.core.catalog.parseCatalogConfig
import com.torrkino.core.config.ReleaseTagsConfig
import com.torrkino.core.config.TrackersConfig
import com.torrkino.core.config.parseReleaseTagsConfig
import com.torrkino.core.config.parseTrackersConfig
import com.torrkino.core.net.await
import com.torrkino.core.release.ReleaseParser
import com.torrkino.core.tv.TvConfig
import com.torrkino.core.tv.parseTvConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * Конфиги трекеров (trackers.json), словари раздач (release_tags.json), витрина Главной (catalog.json)
 * и телеканалы (tv.json).
 *
 * Берётся самая свежая версия из двух источников: встроенной в приложение и скачанной
 * из репозитория на GitHub. Так исправления парсеров приходят без переустановки приложения.
 */
class ConfigRepository(
    private val context: Context,
    private val http: OkHttpClient,
    private val repo: String,
) {
    data class Configs(
        val trackers: TrackersConfig,
        val tags: ReleaseTagsConfig,
        val parser: ReleaseParser,
        val catalog: CatalogConfig,
        val tv: TvConfig,
    )

    private val dir = File(context.filesDir, "config").apply { mkdirs() }

    private val _configs = MutableStateFlow(loadBest())
    val configs: StateFlow<Configs> = _configs

    private fun asset(name: String): String = context.assets.open(name).bufferedReader().use { it.readText() }

    private fun loadBest(): Configs {
        val trackers = pick("trackers.json", ::parseTrackersConfig) { it.version }
        val tags = pick("release_tags.json", ::parseReleaseTagsConfig) { it.version }
        val catalog = pick("catalog.json", ::parseCatalogConfig) { it.version }
        val tv = pick("tv.json", ::parseTvConfig) { it.version }
        return Configs(trackers, tags, ReleaseParser(tags), catalog, tv)
    }

    /** Встроенный файл или скачанный — какой новее. Испорченный скачанный файл игнорируется. */
    private fun <T> pick(name: String, parse: (String) -> T, version: (T) -> Int): T {
        val bundled = parse(asset(name))
        val downloaded = File(dir, name).takeIf { it.exists() }?.let { f ->
            runCatching { parse(f.readText()) }.onFailure { Log.w(TAG, "bad $name", it) }.getOrNull()
        }
        return if (downloaded != null && version(downloaded) > version(bundled)) downloaded else bundled
    }

    /**
     * Скачать свежие конфиги с GitHub. Возвращает true, если что-то обновилось.
     */
    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        var changed = false
        for (name in listOf("trackers.json", "release_tags.json", "catalog.json", "tv.json")) {
            try {
                val url = "https://raw.githubusercontent.com/$repo/main/config/$name"
                val text = http.newCall(Request.Builder().url(url).get().build()).await().use { r ->
                    if (!r.isSuccessful) null else r.body?.string()
                } ?: continue
                val newVersion = when (name) {
                    "trackers.json" -> parseTrackersConfig(text).version
                    "catalog.json" -> parseCatalogConfig(text).version
                    "tv.json" -> parseTvConfig(text).version
                    else -> parseReleaseTagsConfig(text).version
                }
                val current = when (name) {
                    "trackers.json" -> _configs.value.trackers.version
                    "catalog.json" -> _configs.value.catalog.version
                    "tv.json" -> _configs.value.tv.version
                    else -> _configs.value.tags.version
                }
                if (newVersion > current) {
                    File(dir, "$name.tmp").apply { writeText(text) }.renameTo(File(dir, name))
                    changed = true
                }
            } catch (e: Exception) {
                Log.w(TAG, "refresh $name failed", e)
            }
        }
        if (changed) _configs.value = loadBest()
        changed
    }

    companion object {
        private const val TAG = "ConfigRepository"
    }
}
