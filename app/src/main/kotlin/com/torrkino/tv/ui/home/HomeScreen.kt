package com.torrkino.tv.ui.home

import com.torrkino.core.util.genreLabel
import com.torrkino.core.util.Lang
import com.torrkino.core.util.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.torrkino.core.catalog.CatalogItem
import com.torrkino.core.catalog.CatalogRow
import com.torrkino.core.util.releaseShortLabel
import com.torrkino.tv.data.WatchEntry
import com.torrkino.tv.ui.components.RowsScroll
import com.torrkino.tv.ui.components.LocalUi
import com.torrkino.tv.ui.components.FocusEntry
import com.torrkino.tv.ui.components.HRow
import com.torrkino.tv.ui.components.PosterCard
import com.torrkino.tv.ui.components.PosterRow
import com.torrkino.tv.ui.components.TvButton
import com.torrkino.tv.ui.components.TvChip
import com.torrkino.tv.ui.components.focusEntryModifier
import com.torrkino.tv.ui.settings.ConnectionCheckDialog
import com.torrkino.tv.ui.theme.Palette
import com.torrkino.tv.ui.torrent.formatTime
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Главная: новинки (недавно появившиеся на трекере фильмы и мультфильмы), «Продолжить просмотр»
 * и ряды популярного (что сейчас качают на трекере).
 */
@Composable
fun HomeScreen(
    vm: CatalogViewModel,
    takeFocus: Boolean,
    entry: FocusEntry,
    onOpen: (CatalogItem) -> Unit,
    onResume: (WatchEntry) -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val hideCam by vm.hideCam.collectAsStateWithLifecycle()
    val resume = remember(history) { history.filter { it.canResume }.take(15) }
    val returnFocus = remember { FocusRequester() }
    var showCheck by remember { mutableStateOf(false) }
    if (showCheck) ConnectionCheckDialog(onDismiss = { showCheck = false })

    // Вернулись с карточки фильма — фокус на ту же карточку
    LaunchedEffect(Unit) {
        vm.refreshIfStale()
        if (takeFocus && vm.lastOpened["home"] != null) {
            delay(80)
            runCatching { returnFocus.requestFocus() }
        }
    }

    val hasRows = state.rows.any { it.home }
    // Новинки (фильмы и мультфильмы, недавно появившиеся на трекере) — самый верхний ряд;
    // фильмы, у которых пока только экранки, можно скрыть
    val homeRows = remember(state.rows, hideCam) {
        state.rows.filter { it.home }
            .map { r -> if (hideCam && r.newReleases) r.copy(items = r.items.filter { !it.camOnly }) else r }
            .filter { it.items.isNotEmpty() }
    }
    val camCount = remember(state.rows) { state.rows.filter { it.home && it.newReleases }.sumOf { r -> r.items.count { it.camOnly } } }
    val topRows = homeRows.filter { it.newReleases }
    val restRows = homeRows.filter { !it.newReleases }
    // Вход сверху — на первую карточку самого верхнего ряда
    val entryRow = topRows.firstOrNull()?.id ?: if (resume.isNotEmpty()) "resume" else restRows.firstOrNull()?.id

    RowsScroll {
        LazyColumn(
            state = vm.homeList,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = LocalUi.current.edge(28.dp), end = LocalUi.current.edge(28.dp), bottom = 40.dp),
        ) {
            homeRowItems(vm, topRows, entryRow, entry, returnFocus, onOpen)
            if (resume.isNotEmpty()) {
                item(key = "resume") {
                    ResumeRow(vm, "home", resume, returnFocus, entry.takeIf { entryRow == "resume" }, onResume)
                }
            }
            if (!hasRows) {
                item(key = "status") {
                    when {
                        state.loading -> HRow(modifier = Modifier.padding(top = 40.dp, start = 8.dp)) {
                            CircularProgressIndicator(color = Palette.Accent)
                            Text(tr("Загружаем популярное…", "Завантажуємо популярне…"), style = MaterialTheme.typography.titleMedium)
                        }
                        else -> Column(Modifier.padding(top = 30.dp, start = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(tr("Не удалось загрузить популярное", "Не вдалося завантажити популярне"), style = MaterialTheme.typography.titleMedium)
                            state.error?.let { Text(it, color = Palette.TextDim) }
                            HRow {
                                TvButton(tr("Повторить", "Повторити"), onClick = { vm.load(force = true) }, primary = true)
                                // Сайт не открывается — проверить, не блокирует ли его оператор
                                TvButton(tr("Проверка связи", "Перевірка зв'язку"), onClick = { showCheck = true })
                            }
                        }
                    }
                }
            }
            homeRowItems(vm, restRows, entryRow, entry, returnFocus, onOpen)
            if (hasRows) {
                item(key = "footer") {
                    // Подпись — отдельной строкой: длинный текст ошибки не должен сжимать кнопки
                    Column(Modifier.padding(top = 20.dp, start = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val time = remember(state.fetchedAt) {
                            SimpleDateFormat("d MMM, HH:mm", Locale(Lang.code)).format(Date(state.fetchedAt))
                        }
                        Text(
                            if (state.loading) tr("Обновляем списки…", "Оновлюємо списки…")
                            else tr("Списки с Rutor, обновлены $time", "Списки з Rutor, оновлено $time") +
                                (state.error?.let { tr(" (не удалось обновить: $it)", " (не вдалося оновити: $it)") } ?: ""),
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextDim,
                        )
                        HRow(spacing = 16.dp) {
                            TvButton(tr("Обновить", "Оновити"), onClick = { vm.load(force = true) })
                            if (camCount > 0 || !hideCam) {
                                TvChip(
                                    if (hideCam) tr("Экранки в новинках скрыты ($camCount)", "Екранки в новинках приховано ($camCount)")
                                    else tr("Экранки в новинках показаны", "Екранки в новинках показано"),
                                    selected = hideCam,
                                    onClick = { vm.toggleHideCam() },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Ряды витрины на Главной; у ряда новинок на карточках — дата выхода фильма. */
private fun LazyListScope.homeRowItems(
    vm: CatalogViewModel,
    rows: List<CatalogRow>,
    entryRow: String?,
    entry: FocusEntry,
    returnFocus: FocusRequester,
    onOpen: (CatalogItem) -> Unit,
) {
    items(rows, key = { it.id }) { row ->
        PosterRow(row.displayTitle, vm.rowState(row.id)) {
            catalogCards(vm, "home", row.id, row.items, returnFocus, entry.takeIf { entryRow == row.id }, onOpen, showRelease = row.newReleases)
        }
    }
}

/** Карточки фильмов витрины в ряду. */
fun LazyListScope.catalogCards(
    vm: CatalogViewModel,
    screen: String,
    rowId: String,
    items: List<CatalogItem>,
    returnFocus: FocusRequester,
    entry: FocusEntry?,
    onOpen: (CatalogItem) -> Unit,
    /**
     * Новинки: вместо года — когда фильм вышел («фев 2026»), чтобы старый фильм в новой раздаче
     * было видно сразу. Пока дата не найдена — год из названия.
     */
    showRelease: Boolean = false,
) {
    itemsIndexed(items, key = { _, it -> it.key }) { i, item ->
        val d = vm.detailsOf(item)
        val released = if (showRelease) vm.releaseOf(item) else null
        val sub = listOfNotNull(
            if (released != null) releaseShortLabel(released.year, released.month) else item.year?.toString(),
            d?.genres?.firstOrNull()?.let(::genreLabel),
            item.bestQuality?.let { if (it == "2160p") "4K" else it },
            if (item.camOnly) tr("экранка", "екранка") else null,
        ).joinToString(" · ")
        PosterCard(
            title = item.title,
            subtitle = sub,
            posterUrl = d?.posterUrl,
            // Оценка: по-русски — Кинопоиск, по-украински — IMDb
            rating = vm.ratingOf(item)?.main(preferImdb = Lang.isUk),
            onClick = {
                vm.lastOpened[screen] = "$rowId|${item.key}"
                onOpen(item)
            },
            modifier = focusEntryModifier(entry.takeIf { i == 0 }).then(
                if ("$rowId|${item.key}" == vm.lastOpened[screen]) Modifier.focusRequester(returnFocus) else Modifier,
            ),
        )
    }
}

@Composable
fun ResumeRow(
    vm: CatalogViewModel,
    screen: String,
    entries: List<WatchEntry>,
    returnFocus: FocusRequester,
    entry: FocusEntry?,
    onResume: (WatchEntry) -> Unit,
) {
    PosterRow(tr("Продолжить просмотр", "Продовжити перегляд"), vm.rowState("resume")) {
        itemsIndexed(entries, key = { _, it -> "r:" + it.key }) { i, e ->
            PosterCard(
                title = e.title,
                subtitle = formatTime(e.positionMs) + if (e.durationMs > 0) tr(" из ", " з ") + formatTime(e.durationMs) else "",
                posterUrl = e.posterUrl,
                progress = e.progress,
                onClick = {
                    vm.lastOpened[screen] = "r:" + e.key
                    onResume(e)
                },
                modifier = focusEntryModifier(entry.takeIf { i == 0 }).then(
                    if ("r:" + e.key == vm.lastOpened[screen]) Modifier.focusRequester(returnFocus) else Modifier,
                ),
            )
        }
    }
}
