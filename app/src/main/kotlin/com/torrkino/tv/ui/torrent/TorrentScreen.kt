package com.torrkino.tv.ui.torrent

import com.torrkino.core.util.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.torrkino.core.search.TorrentResult
import com.torrkino.core.search.UserFacingException
import com.torrkino.core.torrserver.TorrentFile
import com.torrkino.core.util.formatSize
import com.torrkino.tv.engine.OpenedTorrent
import com.torrkino.tv.graph
import com.torrkino.tv.ui.components.LocalUi
import com.torrkino.tv.ui.components.CenterMessage
import com.torrkino.tv.ui.components.HRow
import com.torrkino.tv.ui.components.TvButton
import com.torrkino.tv.ui.components.TvFocusable
import com.torrkino.tv.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private sealed interface TorrentUi {
    data class Loading(val message: String) : TorrentUi
    data class Error(val message: String) : TorrentUi
    data class Files(val opened: OpenedTorrent) : TorrentUi
}

/**
 * Открытие раздачи: получение торрента с трекера, подключение к пирам, список видеофайлов.
 * Если видеофайл один — сразу запускается плеер.
 */
@Composable
fun TorrentScreen(
    result: TorrentResult,
    onPlay: (opened: OpenedTorrent, file: TorrentFile, replaceScreen: Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val graph = LocalContext.current.graph
    TorrentScreen(
        title = result.title,
        subtitle = "${result.trackerName} • ${formatSize(result.sizeBytes)} • " + tr("сидов", "сідів") + ": ${result.seeders ?: "?"}",
        openKey = result.key,
        open = { progress -> graph.playback.open(result, progress) },
        preferFileId = null,
        onPlay = onPlay,
        onBack = onBack,
    )
}

/**
 * Общий экран открытия: [open] добавляет раздачу в движок. Если есть [preferFileId]
 * (продолжение просмотра) и такой файл в раздаче есть — сразу запускается он.
 */
@Composable
fun TorrentScreen(
    title: String,
    subtitle: String,
    openKey: Any,
    open: suspend (progress: (String) -> Unit) -> OpenedTorrent,
    preferFileId: Int?,
    onPlay: (opened: OpenedTorrent, file: TorrentFile, replaceScreen: Boolean) -> Unit,
    onBack: () -> Unit,
) {
    var ui by remember { mutableStateOf<TorrentUi>(TorrentUi.Loading(tr("Подготовка…", "Підготовка…"))) }
    var attempt by remember { mutableStateOf(0) }

    LaunchedEffect(openKey, attempt) {
        ui = TorrentUi.Loading(tr("Подготовка…", "Підготовка…"))
        try {
            val opened = open { msg -> ui = TorrentUi.Loading(msg) }
            val preferred = preferFileId?.let { id -> opened.videoFiles.firstOrNull { it.id == id } }
            when {
                preferred != null -> onPlay(opened, preferred, true)
                opened.videoFiles.size == 1 -> onPlay(opened, opened.videoFiles.first(), true)
                else -> ui = TorrentUi.Files(opened)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UserFacingException) {
            ui = TorrentUi.Error(e.message ?: tr("Ошибка", "Помилка"))
        } catch (e: Exception) {
            ui = TorrentUi.Error(tr("Ошибка", "Помилка") + ": ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = LocalUi.current.edge(40.dp), vertical = 20.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = Palette.TextDim,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
        when (val s = ui) {
            is TorrentUi.Loading -> HRow(spacing = 16.dp, modifier = Modifier.padding(top = 30.dp)) {
                CircularProgressIndicator(color = Palette.Accent)
                Text(s.message, style = MaterialTheme.typography.titleMedium)
            }

            is TorrentUi.Error -> {
                val retryFocus = remember { FocusRequester() }
                LaunchedEffect(s) {
                    delay(50)
                    runCatching { retryFocus.requestFocus() }
                }
                CenterMessage(tr("Не получилось открыть раздачу", "Не вдалося відкрити роздачу"), s.message) {
                    TvButton(tr("Повторить", "Повторити"), onClick = { attempt++ }, primary = true, modifier = Modifier.focusRequester(retryFocus))
                    TvButton(tr("Назад", "Назад"), onClick = onBack)
                }
            }

            is TorrentUi.Files -> FileList(s.opened, onPick = { f -> onPlay(s.opened, f, false) })
        }
    }
}

@Composable
private fun FileList(opened: OpenedTorrent, onPick: (TorrentFile) -> Unit) {
    val graph = LocalContext.current.graph
    val first = remember { FocusRequester() }
    LaunchedEffect(opened.hash) {
        delay(50)
        runCatching { first.requestFocus() }
    }
    Text(
        tr("Видеофайлов: ${opened.videoFiles.size}. Выберите, что смотреть:", "Відеофайлів: ${opened.videoFiles.size}. Виберіть, що дивитися:"),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(bottom = 8.dp),
    )
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(6.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        itemsIndexed(opened.videoFiles, key = { _, f -> f.id }) { index, f ->
            val pos = graph.prefs.savedPosition(opened.hash, f.id)
            TvFocusable(
                onClick = { onPick(f) },
                modifier = Modifier.fillMaxWidth().let { if (index == 0) it.focusRequester(first) else it },
                focusScale = 1.015f,
            ) {
                HRow {
                    Text(
                        f.path,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (pos > 0) Text("▶ ${formatTime(pos)}", color = Palette.Warn, style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.padding(4.dp))
                    Text(formatSize(f.length), style = MaterialTheme.typography.labelLarge, color = Palette.TextDim)
                }
            }
        }
    }
}

fun formatTime(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}
