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
import com.torrkino.core.util.releaseShortLabel
import com.torrkino.tv.data.WatchEntry
import com.torrkino.tv.ui.components.LocalUi
import com.torrkino.tv.ui.components.FocusEntry
import com.torrkino.tv.ui.components.HRow
import com.torrkino.tv.ui.components.PosterCard
import com.torrkino.tv.ui.components.PosterRow
import com.torrkino.tv.ui.components.TvButton
import com.torrkino.tv.ui.components.focusEntryModifier
import com.torrkino.tv.ui.settings.ConnectionCheckDialog
import com.torrkino.tv.ui.theme.Palette
import com.torrkino.tv.ui.torrent.formatTime
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Главная: «Продолжить просмотр» и ряды популярного (что сейчас качают на трекере).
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
    val resume = remember(history) { history.filter { it.canResume }.take(15) }
    val returnFocus = remember { FocusRequester() }
    var showCheck by remember { mutableStateOf(false) }
    if (showCheck) ConnectionCheckDialog(onDismiss = { showCheck = false })

    // Вернулись с карточки фильма — фокус на ту же карточку
    LaunchedEffect(Unit) {
        if (takeFocus && vm.lastOpened["home"] != null) {
            delay(80)
            runCatching { returnFocus.requestFocus() }
        }
    }

    LazyColumn(
        state = vm.homeList,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = LocalUi.current.edge(28.dp), end = LocalUi.current.edge(28.dp), bottom = 40.dp),
    ) {
        if (resume.isNotEmpty()) {
            item(key = "resume") {
                ResumeRow(vm, "home", resume, returnFocus, entry, onResume)
            }
        }
        val homeRows = state.rows.filter { it.home }
        if (homeRows.isEmpty()) {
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
        itemsIndexed(homeRows, key = { _, r -> r.id }) { i, row ->
            PosterRow(row.displayTitle, vm.rowState(row.id)) {
                // Вход сверху — на первую карточку первого ряда
                val first = if (i == 0 && resume.isEmpty()) entry else null
                catalogCards(vm, "home", row.id, row.items, returnFocus, first, onOpen)
            }
        }
        if (homeRows.isNotEmpty()) {
            item(key = "footer") {
                HRow(spacing = 16.dp, modifier = Modifier.padding(top = 20.dp, start = 8.dp)) {
                    val time = remember(state.fetchedAt) {
                        SimpleDateFormat("d MMM, HH:mm", Locale(Lang.code)).format(Date(state.fetchedAt))
                    }
                    Text(
                        if (state.loading) tr("Обновляем списки…", "Оновлюємо списки…")
                        else tr("Списки популярного с Rutor, обновлены $time", "Списки популярного з Rutor, оновлено $time") +
                            (state.error?.let { tr(" (не удалось обновить: $it)", " (не вдалося оновити: $it)") } ?: ""),
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextDim,
                    )
                    TvButton(tr("Обновить", "Оновити"), onClick = { vm.load(force = true) })
                }
            }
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
     * «Новые фильмы»: вместо года — когда фильм вышел («фев 2026»), чтобы старый фильм в новой раздаче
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
