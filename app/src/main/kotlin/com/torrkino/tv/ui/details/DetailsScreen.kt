package com.torrkino.tv.ui.details

import com.torrkino.core.util.factLabel
import com.torrkino.core.util.genreLabel
import com.torrkino.core.util.releaseFullLabel
import com.torrkino.core.util.tr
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
import com.torrkino.tv.ui.components.LocalUi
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
        contentPadding = PaddingValues(start = LocalUi.current.edge(40.dp), end = LocalUi.current.edge(40.dp), top = 20.dp, bottom = 40.dp),
    ) {
        item(key = "head") {
            val compact = LocalUi.current.compact
            val posterBox: @Composable (Modifier) -> Unit = { m ->
                Box(
                    m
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
            }
            val buttons: @Composable () -> Unit = {
                if (entry != null && entry.canResume) {
                    TvButton(
                        tr("▶ Продолжить с ", "▶ Продовжити з ") + formatTime(entry.positionMs),
                        onClick = { onResume(entry) },
                        primary = true,
                        modifier = Modifier.focusRequester(mainFocus),
                    )
                    TvButton(tr("Выбрать раздачу", "Вибрати роздачу"), onClick = { onChooseRelease(item) })
                } else {
                    TvButton(
                        tr("▶ Выбрать раздачу и смотреть", "▶ Вибрати роздачу й дивитися"),
                        onClick = { onChooseRelease(item) },
                        primary = true,
                        modifier = Modifier.focusRequester(mainFocus),
                    )
                }
                if (entry != null) {
                    TvButton(tr("Убрать из истории", "Прибрати з історії"), onClick = { vm.removeFromHistory(item.key) })
                }
            }
            val info: @Composable (Modifier) -> Unit = { m ->
                Column(m, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(item.title, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val line = listOfNotNull(
                        item.originalTitle,
                        item.year?.toString(),
                        if (item.kind == "series") tr("сериал", "серіал") else tr("фильм", "фільм"),
                        d?.takeIf { (it.votes ?: 0) >= 3 }?.rating?.let { tr("★ $it на Rutor", "★ $it на Rutor") },
                    ).joinToString("  ·  ")
                    Text(line, style = MaterialTheme.typography.titleMedium, color = Palette.TextDim)
                    // Дата выхода (премьера) — из Wikidata по IMDb / Кинопоиску со страницы раздачи
                    vm.releaseOf(item)?.let { r -> releaseFullLabel(r.year, r.month, r.day) }?.let {
                        Text(tr("Премьера: ", "Прем'єра: ") + it, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
                    }
                    if (genres.isNotEmpty()) {
                        HRow(spacing = 8.dp) { genres.take(5).forEach { Tag(genreLabel(it).replaceFirstChar { c -> c.uppercase() }) } }
                    }
                    d?.facts?.forEach { f ->
                        Text(
                            "${factLabel(f.label)}: ${f.value}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.TextDim,
                            maxLines = if (compact) 2 else 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // На телефоне кнопки сразу под названием: описание длинное, листать до них неудобно
                    if (compact) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            buttons()
                        }
                    }
                    d?.description?.let {
                        Text(it, style = MaterialTheme.typography.bodyLarge, maxLines = if (compact) 12 else 6, overflow = TextOverflow.Ellipsis)
                    }
                    if (d == null && entry == null) {
                        Text(tr("Загружаем описание…", "Завантажуємо опис…"), style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
                    }
                    if (!compact) {
                        HRow(spacing = 16.dp, modifier = Modifier.padding(top = 8.dp)) { buttons() }
                    }
                    Text(
                        tr("Откроется поиск по всем трекерам: выберите качество и озвучку.", "Відкриється пошук по всіх трекерах: виберіть якість та озвучення."),
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextDim,
                    )
                }
            }
            if (compact) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    posterBox(Modifier.align(Alignment.CenterHorizontally).size(160.dp, 240.dp))
                    info(Modifier.fillMaxWidth())
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                    posterBox(Modifier.size(220.dp, 330.dp))
                    info(Modifier.weight(1f))
                }
            }
        }
        if (similar.isNotEmpty()) {
            item(key = "similar") {
                PosterRow(tr("Похожие", "Схожі"), vm.rowState("similar:${item.key}"), Modifier.fillMaxWidth().padding(top = 18.dp)) {
                    catalogCards(vm, "details:${item.key}", "similar", similar, similarFocus, entry = null, onOpen = onOpen)
                }
            }
        }
    }
}
