package com.torrkino.tv.ui.details

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.torrkino.core.catalog.CatalogItem
import com.torrkino.tv.data.WatchEntry
import com.torrkino.tv.ui.components.HRow
import com.torrkino.tv.ui.components.PosterRow
import com.torrkino.tv.ui.components.Tag
import com.torrkino.tv.ui.components.TvButton
import com.torrkino.tv.ui.home.CatalogViewModel
import com.torrkino.tv.ui.home.catalogCards
import com.torrkino.tv.ui.theme.Palette
import com.torrkino.tv.ui.torrent.formatTime
import kotlinx.coroutines.delay

/**
 * Карточка фильма: постер, жанры, описание. Отсюда — выбор раздачи (поиск по названию
 * с фильтром по году) или продолжение просмотра.
 */
@Composable
fun DetailsScreen(
    item: CatalogItem,
    vm: CatalogViewModel,
    onChooseRelease: (CatalogItem) -> Unit,
    onResume: (WatchEntry) -> Unit,
    onOpen: (CatalogItem) -> Unit,
) {
    val history by vm.history.collectAsStateWithLifecycle()
    val entry = remember(history, item.key) { history.firstOrNull { it.key == item.key } }
    val d = vm.detailsOf(item)
    val genres = d?.genres?.takeIf { it.isNotEmpty() } ?: entry?.genres.orEmpty()
    val poster = d?.posterUrl ?: entry?.posterUrl
    var similar by remember(item.key) { mutableStateOf<List<CatalogItem>>(emptyList()) }
    val mainFocus = remember { FocusRequester() }
    val similarFocus = remember { FocusRequester() }

    LaunchedEffect(item.key) { vm.ensureDetails(item) }
    LaunchedEffect(item.key, genres) { similar = vm.similar(item, genres) }
    LaunchedEffect(item.key) {
        delay(60)
        // Вернулись из «похожего» — фокус на него, иначе — на главную кнопку
        val back = vm.lastOpened["details:${item.key}"] != null
        runCatching { if (back) similarFocus.requestFocus() else mainFocus.requestFocus() }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 40.dp, end = 40.dp, top = 28.dp, bottom = 40.dp),
    ) {
        item(key = "head") {
            Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Box(
                    Modifier
                        .size(220.dp, 330.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Palette.Surface),
                ) {
                    Text(
                        item.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = Palette.TextDim,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.Center).padding(14.dp),
                    )
                    if (poster != null) {
                        AsyncImage(
                            model = poster,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(item.title, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val line = listOfNotNull(
                        item.originalTitle,
                        item.year?.toString(),
                        if (item.kind == "series") "сериал" else "фильм",
                        d?.takeIf { (it.votes ?: 0) >= 3 }?.rating?.let { "★ $it на Rutor" },
                    ).joinToString("  ·  ")
                    Text(line, style = MaterialTheme.typography.titleMedium, color = Palette.TextDim)
                    if (genres.isNotEmpty()) {
                        HRow(spacing = 8.dp) { genres.take(5).forEach { Tag(it.replaceFirstChar { c -> c.uppercase() }) } }
                    }
                    d?.facts?.forEach { f ->
                        Text(
                            "${f.label}: ${f.value}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.TextDim,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    d?.description?.let {
                        Text(it, style = MaterialTheme.typography.bodyLarge, maxLines = 6, overflow = TextOverflow.Ellipsis)
                    }
                    if (d == null && entry == null) {
                        Text("Загружаем описание…", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
                    }
                    HRow(spacing = 16.dp, modifier = Modifier.padding(top = 8.dp)) {
                        if (entry != null && entry.canResume) {
                            TvButton(
                                "▶ Продолжить с ${formatTime(entry.positionMs)}",
                                onClick = { onResume(entry) },
                                primary = true,
                                modifier = Modifier.focusRequester(mainFocus),
                            )
                            TvButton("Выбрать раздачу", onClick = { onChooseRelease(item) })
                        } else {
                            TvButton(
                                "▶ Выбрать раздачу и смотреть",
                                onClick = { onChooseRelease(item) },
                                primary = true,
                                modifier = Modifier.focusRequester(mainFocus),
                            )
                        }
                        if (entry != null) {
                            TvButton("Убрать из истории", onClick = { vm.removeFromHistory(item.key) })
                        }
                    }
                    Text(
                        "Откроется поиск по всем трекерам: выберите качество и озвучку.",
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextDim,
                    )
                }
            }
        }
        if (similar.isNotEmpty()) {
            item(key = "similar") {
                PosterRow("Похожие", vm.rowState("similar:${item.key}"), Modifier.fillMaxWidth().padding(top = 18.dp)) {
                    catalogCards(vm, "details:${item.key}", "similar", similar, similarFocus, entry = null, onOpen = onOpen)
                }
            }
        }
    }
}
