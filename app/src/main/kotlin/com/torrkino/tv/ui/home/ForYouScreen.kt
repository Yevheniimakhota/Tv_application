package com.torrkino.tv.ui.home

import com.torrkino.core.util.genreLabel
import com.torrkino.core.util.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.torrkino.core.catalog.CatalogItem
import com.torrkino.tv.data.WatchEntry
import com.torrkino.tv.ui.components.RowsScroll
import com.torrkino.tv.ui.components.LocalUi
import com.torrkino.tv.ui.components.FocusEntry
import com.torrkino.tv.ui.components.PosterCard
import com.torrkino.tv.ui.components.PosterRow
import com.torrkino.tv.ui.components.focusEntryModifier
import com.torrkino.tv.ui.theme.Palette
import kotlinx.coroutines.delay

/**
 * «Для вас»: продолжить просмотр, рекомендации по жанрам просмотренного, история.
 */
@Composable
fun ForYouScreen(
    vm: CatalogViewModel,
    takeFocus: Boolean,
    entry: FocusEntry,
    onOpen: (CatalogItem) -> Unit,
    onResume: (WatchEntry) -> Unit,
) {
    val history by vm.history.collectAsStateWithLifecycle()
    val recommendations by vm.recommendations.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val resume = remember(history) { history.filter { it.canResume }.take(15) }
    val returnFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        if (takeFocus && vm.lastOpened["foryou"] != null) {
            delay(80)
            runCatching { returnFocus.requestFocus() }
        }
    }

    RowsScroll {
        LazyColumn(
            state = vm.forYouList,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = LocalUi.current.edge(28.dp), end = LocalUi.current.edge(28.dp), bottom = 40.dp),
        ) {
            if (resume.isNotEmpty()) {
                item(key = "resume") { ResumeRow(vm, "foryou", resume, returnFocus, entry, onResume) }
            }
            if (history.isEmpty()) {
                item(key = "empty") {
                    Column(Modifier.padding(top = 30.dp, start = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(tr("Здесь появятся рекомендации", "Тут з'являться рекомендації"), style = MaterialTheme.typography.titleLarge)
                        Text(
                            tr(
                                "Посмотрите что-нибудь — с Главной или через Поиск. ТоррКино запомнит жанры " +
                                    "и подберёт похожие фильмы из того, что сейчас популярно.",
                                "Перегляньте щось — з Головної або через Пошук. ТоррКино запам'ятає жанри " +
                                    "й добере схожі фільми з того, що зараз популярне.",
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = Palette.TextDim,
                        )
                    }
                }
            } else if (recommendations.isEmpty()) {
                item(key = "wait") {
                    Text(
                        if (state.loading) tr("Подбираем рекомендации…", "Добираємо рекомендації…")
                        else tr(
                            "Пока не из чего выбрать: жанры просмотренного ещё не известны или популярное не загрузилось.",
                            "Поки немає з чого обрати: жанри переглянутого ще невідомі або популярне не завантажилося.",
                        ),
                        style = MaterialTheme.typography.bodyLarge,
                        color = Palette.TextDim,
                        modifier = Modifier.padding(top = 24.dp, start = 8.dp),
                    )
                }
            }
            itemsIndexed(recommendations, key = { i, r -> "reco$i:${r.title}" }) { i, row ->
                PosterRow(row.title, vm.rowState("reco$i:${row.title}")) {
                    val first = if (i == 0 && resume.isEmpty()) entry else null
                    catalogCards(vm, "foryou", "reco$i", row.items, returnFocus, first, onOpen)
                }
            }
            if (history.isNotEmpty()) {
                item(key = "history") {
                    PosterRow(tr("Вы смотрели", "Ви дивилися"), vm.rowState("history")) {
                        itemsIndexed(history.take(30), key = { _, it -> "h:" + it.key }) { i, e ->
                            PosterCard(
                                title = e.title,
                                subtitle = listOfNotNull(e.year?.toString(), e.genres.firstOrNull()?.let(::genreLabel)).joinToString(" · "),
                                posterUrl = e.posterUrl,
                                onClick = {
                                    vm.lastOpened["foryou"] = "h:" + e.key
                                    onOpen(e.toCatalogItem())
                                },
                                modifier = focusEntryModifier(
                                    entry.takeIf { i == 0 && resume.isEmpty() && recommendations.isEmpty() },
                                ).then(
                                    if ("h:" + e.key == vm.lastOpened["foryou"]) Modifier.focusRequester(returnFocus) else Modifier,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}
