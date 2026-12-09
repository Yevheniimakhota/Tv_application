package com.torrkino.tv.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.torrkino.core.catalog.CatalogItem
import com.torrkino.tv.ui.components.LocalUi
import com.torrkino.tv.ui.components.FocusEntry
import com.torrkino.tv.ui.components.HRow
import com.torrkino.tv.ui.components.PosterRow
import com.torrkino.tv.ui.components.TvButton
import com.torrkino.tv.ui.components.TvChip
import com.torrkino.tv.ui.theme.Palette
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** id вкладки в config/catalog.json (поле tab у рядов). */
private const val TAB = "new"

/**
 * «Новые фильмы»: фильмы этого и прошлого года, которые недавно появились на трекере, — от самых свежих.
 * Они ещё могут не попасть в популярное, но смотреть их уже можно.
 */
@Composable
fun NewScreen(
    vm: CatalogViewModel,
    takeFocus: Boolean,
    entry: FocusEntry,
    onOpen: (CatalogItem) -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val hideCam by vm.hideCam.collectAsStateWithLifecycle()
    val returnFocus = remember { FocusRequester() }

    DisposableEffect(Unit) {
        vm.openTab(TAB)
        onDispose { vm.closeTab(TAB) }
    }
    // Вернулись с карточки фильма — фокус на ту же карточку
    LaunchedEffect(Unit) {
        if (takeFocus && vm.lastOpened[TAB] != null) {
            delay(80)
            runCatching { returnFocus.requestFocus() }
        }
    }

    val allRows = state.rows.filter { it.tab == TAB }
    val rows = remember(state.rows, hideCam) {
        allRows.map { r -> if (hideCam) r.copy(items = r.items.filter { !it.camOnly }) else r }.filter { it.items.isNotEmpty() }
    }
    val camCount = remember(state.rows) { allRows.sumOf { r -> r.items.count { it.camOnly } } }

    LazyColumn(
        state = vm.newList,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = LocalUi.current.edge(28.dp), end = LocalUi.current.edge(28.dp), bottom = 40.dp),
    ) {
        item(key = "intro") {
            Text(
                "Фильмы этого и прошлого года, которые недавно появились на трекере, — даже если их ещё мало кто смотрит. " +
                    "Сначала самые свежие; на карточке — когда появилась раздача.",
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.TextDim,
                modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 2.dp),
            )
        }
        if (rows.isEmpty()) {
            item(key = "status") {
                when {
                    state.loading -> HRow(modifier = Modifier.padding(top = 40.dp, start = 8.dp)) {
                        CircularProgressIndicator(color = Palette.Accent)
                        Text("Загружаем новинки…", style = MaterialTheme.typography.titleMedium)
                    }
                    else -> Column(Modifier.padding(top = 30.dp, start = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            if (state.error != null) "Не удалось загрузить новинки" else "Новых фильмов пока нет",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        state.error?.let { Text(it, color = Palette.TextDim) }
                        HRow {
                            TvButton("Повторить", onClick = { vm.load(force = true) }, primary = true)
                            if (hideCam && camCount > 0) TvButton("Показать экранки ($camCount)", onClick = { vm.toggleHideCam() })
                        }
                    }
                }
            }
        }
        itemsIndexed(rows, key = { _, r -> r.id }) { i, row ->
            PosterRow(row.title, vm.rowState(row.id)) {
                catalogCards(vm, TAB, row.id, row.items, returnFocus, if (i == 0) entry else null, onOpen, showAdded = true)
            }
        }
        if (rows.isNotEmpty()) {
            item(key = "footer") {
                HRow(spacing = 16.dp, modifier = Modifier.padding(top = 20.dp, start = 8.dp)) {
                    val time = remember(state.fetchedAt) {
                        SimpleDateFormat("d MMM, HH:mm", Locale("ru")).format(Date(state.fetchedAt))
                    }
                    Text(
                        if (state.loading) "Обновляем списки…" else "Новые раздачи с Rutor, обновлено $time" +
                            (state.error?.let { " (не удалось обновить: $it)" } ?: ""),
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextDim,
                    )
                    TvChip(
                        if (hideCam) "Экранки скрыты" else "Экранки показаны",
                        selected = hideCam,
                        onClick = { vm.toggleHideCam() },
                    )
                    TvButton("Обновить", onClick = { vm.load(force = true) })
                }
            }
        }
    }
}
