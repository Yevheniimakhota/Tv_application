package com.torrkino.core.torrserver

import com.torrkino.core.util.tr
import com.torrkino.core.net.await
import com.torrkino.core.search.UserFacingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** Статус торрента в движке (часть полей ответа TorrServer). */
@Serializable
data class TorrentStatus(
    val title: String = "",
    val name: String = "",
    val hash: String = "",
    val stat: Int = 0,
    @SerialName("stat_string") val statString: String = "",
    @SerialName("torrent_size") val torrentSize: Long = 0,
    @SerialName("loaded_size") val loadedSize: Long = 0,
    @SerialName("preloaded_bytes") val preloadedBytes: Long = 0,
    @SerialName("preload_size") val preloadSize: Long = 0,
    @SerialName("download_speed") val downloadSpeed: Double = 0.0,
    @SerialName("total_peers") val totalPeers: Int = 0,
    @SerialName("pending_peers") val pendingPeers: Int = 0,
    @SerialName("active_peers") val activePeers: Int = 0,
    @SerialName("connected_seeders") val connectedSeeders: Int = 0,
    @SerialName("file_stats") val files: List<TorrentFile> = emptyList(),
) {
    /** Метаданные получены: известен список файлов. */
    val hasInfo: Boolean get() = files.isNotEmpty()

    companion object {
        const val STAT_ADDED = 0
        const val STAT_GETTING_INFO = 1
        const val STAT_PRELOAD = 2
        const val STAT_WORKING = 3
        const val STAT_CLOSED = 4
        const val STAT_IN_DB = 5
    }
}

@Serializable
data class TorrentFile(
    val id: Int = 0,
    val path: String = "",
    val length: Long = 0,
) {
    val fileName: String get() = path.substringAfterLast('/')
}

/**
 * Настройки движка, которые меняет приложение. Остальные поля TorrServer сохраняются как есть.
 */
data class EngineSettings(
    /** Размер кеша в байтах. */
    val cacheSize: Long,
    /** Сколько процентов кеша заполнить перед стартом. */
    val preloadPercent: Int,
    /** Сколько процентов кеша держать впереди текущей позиции. */
    val readAheadPercent: Int,
    /** Кеш на диске (флешке) вместо оперативной памяти. */
    val useDisk: Boolean,
    /** Папка для кеша на диске. */
    val diskPath: String,
    /** Через сколько секунд отключаться от раздачи после закрытия плеера. */
    val disconnectTimeoutSec: Int = 30,
    val connectionsLimit: Int = 25,
)

/**
 * Клиент HTTP API TorrServer, который работает на самом ТВ (127.0.0.1).
 */
class TorrServerClient(
    baseHttp: OkHttpClient,
    @Volatile var baseUrl: String = "http://127.0.0.1:8090",
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private val http = baseHttp.newBuilder()
        .cookieJar(okhttp3.CookieJar.NO_COOKIES)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** Для долгих запросов (предзагрузка): таймаут на чтение отключён, отмена — через корутину. */
    private val longHttp = http.newBuilder()
        .readTimeout(0, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    private suspend fun call(request: Request, client: OkHttpClient = http): String = withContext(Dispatchers.IO) {
        client.newCall(request).await().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching {
                    (json.parseToJsonElement(body) as? JsonObject)?.get("error")?.let { (it as? JsonPrimitive)?.content }
                }.getOrNull()
                throw EngineException(r.code, msg ?: "HTTP ${r.code}")
            }
            body
        }
    }

    private fun post(path: String, body: JsonElement): Request =
        Request.Builder().url(baseUrl + path).post(body.toString().toRequestBody(jsonType)).build()

    /** Версия движка или null, если он не отвечает. */
    suspend fun echo(): String? = try {
        call(Request.Builder().url("$baseUrl/echo").get().build()).trim().ifEmpty { "?" }
    } catch (e: IOException) {
        null
    } catch (e: EngineException) {
        null
    }

    suspend fun addLink(link: String, title: String?): TorrentStatus {
        val body = buildJsonObject {
            put("action", "add")
            put("link", link)
            if (!title.isNullOrBlank()) put("title", title)
            put("save_to_db", false)
        }
        return json.decodeFromString(TorrentStatus.serializer(), call(post("/torrents", body)))
    }

    suspend fun uploadTorrent(bytes: ByteArray, fileName: String, title: String?): TorrentStatus {
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart(
                "file", fileName,
                bytes.toRequestBody("application/x-bittorrent".toMediaType()) as RequestBody,
            )
        if (!title.isNullOrBlank()) form.addFormDataPart("title", title)
        val req = Request.Builder().url("$baseUrl/torrent/upload").post(form.build()).build()
        return json.decodeFromString(TorrentStatus.serializer(), call(req))
    }

    /** null — торрента нет в движке. */
    suspend fun get(hash: String): TorrentStatus? = try {
        val body = buildJsonObject { put("action", "get"); put("hash", hash) }
        json.decodeFromString(TorrentStatus.serializer(), call(post("/torrents", body)))
    } catch (e: EngineException) {
        if (e.code == 404) null else throw e
    }

    suspend fun list(): List<TorrentStatus> {
        val body = buildJsonObject { put("action", "list") }
        val text = call(post("/torrents", body))
        return if (text.isBlank() || text == "null") emptyList()
        else json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(TorrentStatus.serializer()), text)
    }

    /** Отключить торрент (освободить кеш и соединения), но не удалять из базы. */
    suspend fun drop(hash: String) {
        call(post("/torrents", buildJsonObject { put("action", "drop"); put("hash", hash) }))
    }

    /** Удалить торрент из движка. */
    suspend fun remove(hash: String) {
        call(post("/torrents", buildJsonObject { put("action", "rem"); put("hash", hash) }))
    }

    /**
     * Предзагрузка файла: возвращается, когда движок заполнил буфер (или при ошибке).
     * Прогресс можно смотреть через get(hash) параллельно.
     */
    suspend fun preload(hash: String, fileIndex: Int): TorrentStatus {
        val url = "$baseUrl/stream?link=$hash&index=$fileIndex&preload&stat"
        val text = call(Request.Builder().url(url).get().build(), longHttp)
        return json.decodeFromString(TorrentStatus.serializer(), text)
    }

    /** Адрес потока для плеера. Имя файла в пути помогает плееру понять формат. */
    fun streamUrl(hash: String, fileIndex: Int, fileName: String): String {
        val safeName = URLEncoder.encode(fileName.ifBlank { "video" }, "UTF-8").replace("+", "%20")
        return "$baseUrl/stream/$safeName?link=$hash&index=$fileIndex&play"
    }

    suspend fun getSettingsRaw(): JsonObject {
        val text = call(post("/settings", buildJsonObject { put("action", "get") }))
        return json.parseToJsonElement(text) as JsonObject
    }

    /** Применить настройки, сохранив те поля TorrServer, которые приложение не трогает. */
    suspend fun applySettings(s: EngineSettings) {
        val current = getSettingsRaw()
        val merged = JsonObject(
            current + mapOf(
                "CacheSize" to JsonPrimitive(s.cacheSize),
                "PreloadCache" to JsonPrimitive(s.preloadPercent.coerceIn(1, 100)),
                "ReaderReadAHead" to JsonPrimitive(s.readAheadPercent.coerceIn(5, 100)),
                "UseDisk" to JsonPrimitive(s.useDisk),
                "TorrentsSavePath" to JsonPrimitive(s.diskPath),
                "RemoveCacheOnDrop" to JsonPrimitive(true),
                "TorrentDisconnectTimeout" to JsonPrimitive(s.disconnectTimeoutSec),
                "ConnectionsLimit" to JsonPrimitive(s.connectionsLimit),
                // Ничего не раздаём наружу кроме самого торрента: DLNA и прочие службы не нужны на ТВ.
                "EnableDLNA" to JsonPrimitive(false),
                "EnableBonjour" to JsonPrimitive(false),
                "EnableRutorSearch" to JsonPrimitive(false),
                "EnableDebug" to JsonPrimitive(false),
            ),
        )
        call(post("/settings", buildJsonObject { put("action", "set"); put("sets", merged) }))
    }

    suspend fun shutdown() {
        runCatching { call(Request.Builder().url("$baseUrl/shutdown").get().build()) }
    }
}

class EngineException(val code: Int, message: String) : UserFacingException(tr("Движок: ", "Рушій: ") + message)
