package com.torrkino.tv.engine

import com.torrkino.core.util.tr
import com.torrkino.core.search.PlaySource
import com.torrkino.core.search.TorrentResult
import com.torrkino.core.search.UserFacingException
import com.torrkino.core.torrserver.TorrentFile
import com.torrkino.core.torrserver.TorrentStatus
import com.torrkino.core.torrserver.TorrServerClient
import com.torrkino.core.util.NaturalOrder
import com.torrkino.core.util.isVideoFile
import com.torrkino.tv.AppGraph
import com.torrkino.tv.data.WatchEntry
import kotlinx.coroutines.delay
import java.io.File

/** Открытый в движке торрент. */
data class OpenedTorrent(
    val hash: String,
    val title: String,
    val videoFiles: List<TorrentFile>,
    /** Как торрент был получен — чтобы добавить его снова, если движок перезапустится. */
    val source: PlaySource,
)

/**
 * Путь от строки результата поиска до списка видеофайлов в движке.
 */
class PlaybackRepository(private val graph: AppGraph) {

    /** Последний открытый торрент (нужен плееру для восстановления после сбоя движка). */
    @Volatile
    var current: OpenedTorrent? = null
        private set

    suspend fun open(result: TorrentResult, progress: (String) -> Unit): OpenedTorrent {
        progress(tr("Запуск движка…", "Запуск рушія…"))
        val ts = graph.engine.ensureRunning()

        progress(tr("Получение торрента с ${result.trackerName}…", "Отримання торента з ${result.trackerName}…"))
        val client = graph.trackerClients().firstOrNull { it.def.id == result.trackerId }
            ?: throw UserFacingException(tr("Трекер ${result.trackerName} отключён", "Трекер ${result.trackerName} вимкнено"))
        val source = client.resolve(result)
        return openSource(ts, source, result.title, progress)
    }

    /** Открыть раздачу из истории просмотров: по сохранённому .torrent или magnet-ссылке, без трекера. */
    suspend fun reopen(entry: WatchEntry, progress: (String) -> Unit): OpenedTorrent {
        progress(tr("Запуск движка…", "Запуск рушія…"))
        val ts = graph.engine.ensureRunning()
        val saved = entry.torrentFile?.let { File(it) }?.takeIf { it.exists() }?.let { f ->
            runCatching { PlaySource.TorrentFile(f.readBytes(), f.name) }.getOrNull()
        }
        val source = saved ?: PlaySource.Magnet(entry.magnet ?: "magnet:?xt=urn:btih:${entry.hash}")
        return openSource(ts, source, entry.releaseTitle, progress)
    }

    private suspend fun openSource(
        ts: TorrServerClient,
        source: PlaySource,
        title: String,
        progress: (String) -> Unit,
    ): OpenedTorrent {
        progress(tr("Добавление в движок…", "Додавання до рушія…"))
        val added = add(ts, source, title)
        // Закрыть ранее открытые раздачи: освобождает память и соединения (важно для ТВ с 1–1,5 ГБ)
        runCatching { ts.list().filter { it.hash != added.hash }.forEach { ts.remove(it.hash) } }
        val status = waitForInfo(ts, added.hash, progress)

        val videos = status.files.filter { isVideoFile(it.path) }.sortedWith { a, b -> NaturalOrder.compare(a.path, b.path) }
        if (videos.isEmpty()) {
            throw UserFacingException(tr("В этой раздаче нет видеофайлов, которые можно воспроизвести", "У цій роздачі немає відеофайлів, які можна відтворити"))
        }
        return OpenedTorrent(added.hash, title, videos, source).also { current = it }
    }

    /**
     * Убедиться, что торрент есть в движке (после перезапуска движка его там нет) и метаданные получены.
     */
    suspend fun ensureLoaded(opened: OpenedTorrent): TorrServerClient {
        val ts = graph.engine.ensureRunning()
        val st = ts.get(opened.hash)
        if (st == null) add(ts, opened.source, opened.title)
        if (st == null || !st.hasInfo) waitForInfo(ts, opened.hash) {}
        return ts
    }

    private suspend fun add(ts: TorrServerClient, source: PlaySource, title: String): TorrentStatus = when (source) {
        is PlaySource.Magnet -> ts.addLink(source.uri, title)
        is PlaySource.TorrentFile -> ts.uploadTorrent(source.bytes, source.fileName, title)
    }

    private suspend fun waitForInfo(ts: TorrServerClient, hash: String, progress: (String) -> Unit): TorrentStatus {
        val started = System.currentTimeMillis()
        while (true) {
            val st = ts.get(hash)
            if (st != null && st.hasInfo) return st
            val elapsed = (System.currentTimeMillis() - started) / 1000
            val peers = st?.let { tr("пиров: ${it.activePeers}/${it.totalPeers}, сидов: ${it.connectedSeeders}", "пірів: ${it.activePeers}/${it.totalPeers}, сідів: ${it.connectedSeeders}") }
                ?: tr("поиск пиров", "пошук пірів")
            progress(tr("Подключение к раздаче… $peers ($elapsed с)", "Підключення до роздачі… $peers ($elapsed с)"))
            if (elapsed > 120) {
                throw UserFacingException(
                    tr(
                        "Не удалось получить данные торрента за 2 минуты: раздающих нет или они недоступны. " +
                            "Выберите раздачу с большим числом сидов.",
                        "Не вдалося отримати дані торента за 2 хвилини: тих, хто роздає, немає або вони недоступні. " +
                            "Виберіть роздачу з більшою кількістю сідів.",
                    ),
                )
            }
            delay(700)
        }
    }
}
