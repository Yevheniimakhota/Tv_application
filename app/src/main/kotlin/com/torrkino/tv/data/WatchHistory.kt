package com.torrkino.tv.data

import android.content.Context
import com.torrkino.core.catalog.CatalogParser
import com.torrkino.core.catalog.WatchedTitle
import com.torrkino.core.util.genresFromTitle
import com.torrkino.core.util.guessKind
import com.torrkino.core.util.splitReleaseTitle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/** Один фильм (сериал) в истории просмотров. */
@Serializable
data class WatchEntry(
    /** Ключ карточки фильма (тип + название + год). */
    val key: String,
    /** Название фильма (без качества и озвучки). */
    val title: String,
    val originalTitle: String? = null,
    val year: Int? = null,
    val kind: String = "movie",
    val genres: List<String> = emptyList(),
    val posterUrl: String? = null,
    /** Полное название раздачи. */
    val releaseTitle: String,
    val trackerName: String? = null,
    /** Что смотрели последним: раздача и файл в ней. */
    val hash: String,
    val fileId: Int,
    val fileName: String,
    /** Как снова открыть раздачу: magnet-ссылка или сохранённый .torrent-файл. */
    val magnet: String? = null,
    val torrentFile: String? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val watchedAt: Long,
) {
    /** Можно продолжить: смотрели больше минуты и не досмотрели. */
    val canResume: Boolean
        get() = positionMs > 60_000 && (durationMs <= 0 || positionMs < durationMs - 3 * 60_000)

    val progress: Float
        get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    fun toWatched() = WatchedTitle(key, title, kind, genres, watchedAt)
}

/**
 * История просмотров для «Продолжить просмотр» и рекомендаций.
 * Хранится в личной папке приложения; не больше [MAX] фильмов.
 */
class WatchHistory(context: Context) {
    private val file = File(context.filesDir, "history.json")
    private val torrentsDir = File(context.filesDir, "torrents")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }
    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<WatchEntry>> = _entries

    private fun load(): List<WatchEntry> = runCatching {
        json.decodeFromString(ListSerializer(WatchEntry.serializer()), file.readText())
    }.getOrDefault(emptyList())

    private fun save(list: List<WatchEntry>) {
        _entries.value = list
        runCatching {
            val tmp = File(file.parentFile, "history.json.tmp")
            tmp.writeText(json.encodeToString(ListSerializer(WatchEntry.serializer()), list))
            tmp.renameTo(file)
        }
        // .torrent-файлы, которые больше не нужны
        runCatching {
            val keep = list.mapNotNull { it.torrentFile }.toSet()
            torrentsDir.listFiles()?.filter { it.absolutePath !in keep }?.forEach { it.delete() }
        }
    }

    /** Сохранить .torrent, чтобы потом открыть раздачу без трекера. */
    fun storeTorrent(hash: String, bytes: ByteArray): String? = runCatching {
        torrentsDir.mkdirs()
        File(torrentsDir, "$hash.torrent").apply { writeBytes(bytes) }.absolutePath
    }.getOrNull()

    /** Начали смотреть: запись поднимается наверх истории. */
    @Synchronized
    fun recordPlay(
        releaseTitle: String,
        trackerName: String?,
        hash: String,
        fileId: Int,
        fileName: String,
        magnet: String?,
        torrentFile: String?,
        card: CardInfo?,
    ): WatchEntry {
        val parts = splitReleaseTitle(releaseTitle)
        val kind = card?.kind ?: guessKind(releaseTitle)
        val key = card?.key ?: CatalogParser.itemKey(kind, parts.main, parts.year)
        val prev = _entries.value.firstOrNull { it.key == key || it.hash == hash }
        val entry = WatchEntry(
            key = key,
            title = card?.title ?: parts.main,
            originalTitle = card?.originalTitle ?: parts.original ?: prev?.originalTitle,
            year = card?.year ?: parts.year,
            kind = kind,
            // Жанры: из карточки витрины, из прошлого просмотра или из названия раздачи («[2021, США, фантастика, …]»)
            genres = card?.genres?.takeIf { it.isNotEmpty() }
                ?: prev?.genres?.takeIf { it.isNotEmpty() }
                ?: genresFromTitle(releaseTitle),
            posterUrl = card?.posterUrl ?: prev?.posterUrl,
            releaseTitle = releaseTitle,
            trackerName = trackerName,
            hash = hash,
            fileId = fileId,
            fileName = fileName,
            magnet = magnet,
            torrentFile = torrentFile ?: prev?.torrentFile?.takeIf { prev.hash == hash },
            positionMs = if (prev?.hash == hash && prev.fileId == fileId) prev.positionMs else 0,
            durationMs = if (prev?.hash == hash && prev.fileId == fileId) prev.durationMs else 0,
            watchedAt = System.currentTimeMillis(),
        )
        save((listOf(entry) + _entries.value.filter { it.key != key && it.hash != hash }).take(MAX))
        return entry
    }

    /** Жанры и постер, найденные позже (для фильмов, открытых через поиск). */
    @Synchronized
    fun enrich(key: String, genres: List<String>, posterUrl: String?) {
        val list = _entries.value
        if (list.none { it.key == key }) return
        save(list.map { if (it.key == key) it.copy(genres = genres.ifEmpty { it.genres }, posterUrl = posterUrl ?: it.posterUrl) else it })
    }

    /** Позиция просмотра (вызывается плеером). */
    @Synchronized
    fun updateProgress(hash: String, fileId: Int, positionMs: Long, durationMs: Long) {
        val list = _entries.value
        val e = list.firstOrNull { it.hash == hash } ?: return
        if (e.fileId != fileId && positionMs < 60_000) return
        save(list.map { if (it === e) it.copy(fileId = fileId, positionMs = positionMs, durationMs = durationMs) else it })
    }

    @Synchronized
    fun remove(key: String) = save(_entries.value.filter { it.key != key })

    @Synchronized
    fun clear() = save(emptyList())

    fun find(key: String): WatchEntry? = _entries.value.firstOrNull { it.key == key }

    companion object {
        const val MAX = 200
    }
}

/** Сведения о карточке фильма, с которой начался просмотр. */
data class CardInfo(
    val key: String,
    val title: String,
    val originalTitle: String?,
    val year: Int?,
    val kind: String,
    val genres: List<String>,
    val posterUrl: String?,
)
