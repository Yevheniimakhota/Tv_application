package com.torrkino.core.tv

import com.torrkino.core.util.tr
import com.torrkino.core.net.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Что открыть в плеере. */
sealed interface TvStream {
    /** Обычный поток для ExoPlayer. */
    data class Media(val url: String, val dash: Boolean, val headers: Map<String, String> = emptyMap()) : TvStream

    /** Официальная трансляция YouTube: открывается встроенным плеером YouTube. */
    data class YouTube(val channel: String?, val video: String?) : TvStream
}

/** Источник не открылся; message — текст для зрителя. */
class TvSourceException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Превращает источник из tv.json в ссылку, которую можно отдать плееру.
 * У TVP ссылка на поток одноразовая (с токеном), поэтому её получают при каждом запуске.
 */
class TvResolver(
    private val http: OkHttpClient,
    private val tvpBase: String = "https://vod.tvp.pl",
    private val youtubeBase: String = "https://www.youtube.com",
) {
    suspend fun resolve(source: TvSource): TvStream = when (source.kind) {
        TvSource.Kind.HLS -> TvStream.Media(source.url!!, dash = false, headers = source.headers)
        TvSource.Kind.DASH -> TvStream.Media(source.url!!, dash = true, headers = source.headers)
        TvSource.Kind.TVP -> resolveTvp(source.product!!)
        TvSource.Kind.YOUTUBE -> TvStream.YouTube(source.channel?.takeIf { it.isNotBlank() }, source.video?.takeIf { it.isNotBlank() })
        null -> throw TvSourceException(tr("Неизвестный тип источника: ", "Невідомий тип джерела: ") + source.type)
    }

    /** Поток эфира TVP по номеру из vod.tvp.pl. */
    suspend fun resolveTvp(product: Long): TvStream.Media = withContext(Dispatchers.IO) {
        val url = "$tvpBase/api/products/$product/videos/playlist?platform=SMART_TV&videoType=LIVE"
        val (code, body) = http.newCall(Request.Builder().url(url).get().build()).await().use { r -> r.code to r.body?.string().orEmpty() }
        if (code == 403 && body.contains("GEOIP")) throw TvSourceException(tr("TVP показывает этот канал только в Польше", "TVP показує цей канал лише в Польщі"))
        if (code !in 200..299) throw TvSourceException(tr("TVP не ответил (код $code)", "TVP не відповів (код $code)"))
        parseTvpPlaylist(body) ?: throw TvSourceException(tr("TVP не прислал ссылку на поток", "TVP не надіслав посилання на потік"))
    }

    /**
     * id видео, которое сейчас идёт в эфире канала YouTube (страница «/channel/…/live»).
     * Нужен, чтобы открыть эфир в приложении YouTube, если встроенный плеер не сработал.
     */
    suspend fun youtubeLiveVideo(channel: String): String? = withContext(Dispatchers.IO) {
        val req = Request.Builder().url("$youtubeBase/channel/$channel/live")
            .header("Cookie", "CONSENT=YES+cb; SOCS=CAI")
            .get().build()
        val body = try {
            http.newCall(req).await().use { it.body?.string() }
        } catch (e: IOException) {
            null
        } ?: return@withContext null
        parseYoutubeLiveVideo(body)
    }
}

private val LooseJson = Json { ignoreUnknownKeys = true; isLenient = true }

/** Ссылка на поток из ответа TVP: {"sources":{"HLS":[{"src":"…"}],"DASH":[…]}}. HLS предпочтительнее. */
fun parseTvpPlaylist(body: String): TvStream.Media? {
    val sources = runCatching { LooseJson.parseToJsonElement(body).jsonObject["sources"] as? JsonObject }.getOrNull() ?: return null
    fun first(key: String): String? = (sources[key] as? JsonArray)?.firstNotNullOfOrNull { item ->
        (item as? JsonObject)?.get("src")?.jsonPrimitive?.content?.takeIf { it.startsWith("http") }
    }
    first("HLS")?.let { return TvStream.Media(it, dash = false) }
    first("DASH")?.let { return TvStream.Media(it, dash = true) }
    return null
}

private val YT_PATTERNS = listOf(
    Regex("""<link rel="canonical" href="https://www\.youtube\.com/watch\?v=([\w-]{11})""""),
    Regex(""""videoDetails":\{"videoId":"([\w-]{11})""""),
    Regex("""<meta itemprop="identifier" content="([\w-]{11})""""),
)

/** id эфира со страницы «/live». Если канал сейчас не в эфире, YouTube отдаёт страницу канала — тогда null. */
fun parseYoutubeLiveVideo(html: String): String? {
    if (!html.contains("\"isLiveNow\":true") && !html.contains("\"isLive\":true")) return null
    return YT_PATTERNS.firstNotNullOfOrNull { it.find(html)?.groupValues?.get(1) }
}
