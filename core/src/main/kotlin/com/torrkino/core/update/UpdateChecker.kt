package com.torrkino.core.update

import com.torrkino.core.net.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

/** Доступное обновление приложения. */
data class AppUpdate(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val apkSize: Long,
    val notes: String,
)

@Serializable
private data class GhRelease(
    @SerialName("tag_name") val tagName: String = "",
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GhAsset> = emptyList(),
)

@Serializable
private data class GhAsset(
    val name: String = "",
    val size: Long = 0,
    @SerialName("browser_download_url") val url: String = "",
)

/**
 * Проверка новых версий в GitHub Releases репозитория.
 * Тег релиза имеет вид v1.0.<versionCode>, к релизу приложен файл *.apk.
 */
class UpdateChecker(
    private val http: OkHttpClient,
    /** "владелец/репозиторий" */
    private val repo: String,
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    suspend fun check(currentVersionCode: Int): AppUpdate? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://api.github.com/repos/$repo/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .get().build()
        val text = http.newCall(req).await().use { r ->
            if (r.code == 404) return@withContext null
            if (!r.isSuccessful) throw java.io.IOException("GitHub: HTTP ${r.code}")
            r.body?.string().orEmpty()
        }
        val rel = json.decodeFromString(GhRelease.serializer(), text)
        if (rel.draft || rel.prerelease) return@withContext null
        val code = versionCodeFromTag(rel.tagName) ?: return@withContext null
        if (code <= currentVersionCode) return@withContext null
        val apk = rel.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) } ?: return@withContext null
        AppUpdate(code, rel.tagName.removePrefix("v"), apk.url, apk.size, rel.body.orEmpty())
    }

    companion object {
        /** "v1.0.42" → 42 */
        fun versionCodeFromTag(tag: String): Int? = Regex("""(\d+)\s*$""").find(tag)?.groupValues?.get(1)?.toIntOrNull()
    }
}
