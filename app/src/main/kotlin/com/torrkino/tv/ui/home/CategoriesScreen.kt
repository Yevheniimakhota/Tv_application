package com.torrkino.tv.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.torrkino.core.catalog.CatalogItem
import com.torrkino.core.util.Lang
import com.torrkino.core.util.tr
import com.torrkino.tv.ui.components.PlatformScroll
import com.torrkino.tv.ui.components.RowsScroll
import com.torrkino.tv.ui.components.FocusEntry
import com.torrkino.tv.ui.components.HRow
import com.torrkino.tv.ui.components.LocalUi
import com.torrkino.tv.ui.components.PosterRow
import com.torrkino.tv.ui.components.TvButton
import com.torrkino.tv.ui.components.TvChip
import com.torrkino.tv.ui.components.focusEntryModifier
import com.torrkino.tv.ui.theme.Palette
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ключ экрана для возврата фокуса на открытую карточку. */
private const val SCREEN = "categories"

/**
 * «Категории»: кнопки жанров и разделов (комедии, ужасы, мультфильмы, сериалы…).
 * В выбранной категории — подборка лучших фильмов и что сейчас популярно на трекере.
 */
@Composable
fun CategoriesScreen(
    vm: CatalogViewModel,
    takeFocus: Boolean,
    entry: FocusEntry,
    onOpen: (CatalogItem) -> Unit,
) {
    val state by vm.category.collectAsStateWithLifecycle()
    val cats = vm.categories
    val def = cats.firstOrNull { it.id == state.id }
    val returnFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        (state.id ?: vm.initialCategory())?.let { vm.openCategory(it) }
    }
    // Вернулись с карточки фильма — фокус на ту же карточку
    LaunchedEffect(Unit) {
        if (takeFocus && vm.lastOpened[SCREEN] != null) {
            delay(80)
            runCatching { returnFocus.requestFocus() }
        }
    }

    RowsScroll {
        LazyColumn(
            state = vm.categoryList,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = LocalUi.current.edge(28.dp), end = LocalUi.current.edge(28.dp), bottom = 40.dp),
        ) {
            item(key = "chips") {
                if (cats.isEmpty()) {
                    Text(
                        tr("Категории не заданы в правилах витрины", "Категорії не задані в правилах вітрини"),
                        color = Palette.TextDim,
                        modifier = Modifier.padding(start = 8.dp, top = 30.dp),
                    )
                } else {
                    // Кнопка открытой категории залита (✓); «вниз» с вкладок попадает на неё
                    PlatformScroll { LazyRow(
                        state = vm.categoryChips,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        items(cats, key = { it.id }) { c ->
                            val selected = c.id == state.id
                            TvChip(
                                c.displayTitle,
                                selected = selected,
                                onClick = { vm.openCategory(c.id) },
                                modifier = focusEntryModifier(entry.takeIf { selected }),
                            )
                        }
                    } }
                }
            }
            if (def != null && state.best.isNotEmpty()) {
                item(key = "best:${def.id}") {
                    PosterRow(def.displayBestTitle, vm.rowState("best:${def.id}")) {
                        catalogCards(vm, SCREEN, "best:${def.id}", state.best, returnFocus, entry = null, onOpen = onOpen)
                    }
                }
            }
            state.rows.forEach { row ->
                item(key = "row:${row.id}") {
                    PosterRow(row.displayTitle, vm.rowState(row.id)) {
                        catalogCards(vm, SCREEN, row.id, row.items, returnFocus, entry = null, onOpen = onOpen)
                    }
                }
            }
            if (def != null && def.rows.isNotEmpty() && state.rows.isEmpty()) {
                item(key = "status") {
                    when {
                        state.loading -> HRow(modifier = Modifier.padding(top = 24.dp, start = 8.dp)) {
                            CircularProgressIndicator(color = Palette.Accent)
                            Text(tr("Загружаем популярное…", "Завантажуємо популярне…"), style = MaterialTheme.typography.titleMedium)
                        }
                        else -> Column(Modifier.padding(top = 24.dp, start = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(tr("Не удалось загрузить популярное", "Не вдалося завантажити популярне"), style = MaterialTheme.typography.titleMedium)
                            state.error?.let { Text(it, color = Palette.TextDim) }
                            HRow { TvButton(tr("Повторить", "Повторити"), onClick = { vm.openCategory(def.id, force = true) }, primary = true) }
                        }
                    }
                }
            }
            if (def != null) {
                item(key = "footer") {
                    Column(Modifier.padding(top = 20.dp, start = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            tr(
                                "«Лучшие» — известные фильмы жанра с высокими оценками зрителей и критиков: раздачи найдутся при выборе фильма. " +
                                    "Ниже — что сейчас популярно на Rutor (по числу раздающих).",
                                "«Найкращі» — відомі фільми жанру з високими оцінками глядачів і критиків: роздачі знайдуться під час вибору фільму. " +
                                    "Нижче — що зараз популярне на Rutor (за кількістю тих, хто роздає).",
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = Palette.TextDim,
                        )
                        if (def.rows.isNotEmpty()) {
                            HRow(spacing = 16.dp) {
                                val time = remember(state.fetchedAt) {
                                    if (state.fetchedAt > 0) SimpleDateFormat("d MMM, HH:mm", Locale(Lang.code)).format(Date(state.fetchedAt)) else null
                                }
                                Text(
                                    when {
                                        state.loading -> tr("Обновляем списки…", "Оновлюємо списки…")
                                        time != null -> tr("Популярное обновлено $time", "Популярне оновлено $time") +
                                            (state.error?.let { tr(" (не удалось обновить: $it)", " (не вдалося оновити: $it)") } ?: "")
                                        else -> ""
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Palette.TextDim,
                                )
                                TvButton(tr("Обновить", "Оновити"), onClick = { vm.openCategory(def.id, force = true) })
                            }
                        }
                    }
                }
            }
        }
    }
}
