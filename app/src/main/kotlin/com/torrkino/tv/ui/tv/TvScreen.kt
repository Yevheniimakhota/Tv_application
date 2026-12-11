package com.torrkino.tv.ui.tv

import com.torrkino.core.util.tr
import android.app.Application
import android.util.Log
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import com.torrkino.core.tv.NowNext
import com.torrkino.core.tv.TvChannel
import com.torrkino.core.tv.TvEpg
import com.torrkino.core.tv.TvGroup
import com.torrkino.core.tv.visibleGroups
import com.torrkino.tv.BuildConfig
import com.torrkino.tv.graph
import com.torrkino.tv.ui.components.RowsScroll
import com.torrkino.tv.ui.components.collectFocusVisibleAsState
import com.torrkino.tv.ui.components.LocalUi
import com.torrkino.tv.ui.components.FocusEntry
import com.torrkino.tv.ui.components.PosterRow
import com.torrkino.tv.ui.components.focusEntryModifier
import com.torrkino.tv.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Данные вкладки «ТВ»: каналы из tv.json и телепрограмма. */
class TvViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph

    val groups: StateFlow<List<TvGroup>> = graph.configs.configs
        .map { it.tv.visibleGroups() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, graph.configs.configs.value.tv.visibleGroups())

    val epg: StateFlow<TvEpg> = graph.tv.epg

    val list = LazyListState()
    private val rowStates = HashMap<String, LazyListState>()
    fun rowState(id: String): LazyListState = rowStates.getOrPut(id) { LazyListState() }

    /** Программа обновляется при каждом открытии вкладки (скачивается не чаще раза в 6 часов). */
    fun refresh() {
        viewModelScope.launch { graph.tv.refreshEpg() }
    }
}

/**
 * Вкладка «ТВ»: ряды каналов по странам. Канал открывается, как фильм, — в отдельном плеере;
 * «Назад» возвращает к списку. Переключения каналов внутри плеера нет — так меньше нагрузка на ТВ.
 */
@Composable
fun TvScreen(vm: TvViewModel, entry: FocusEntry, onOpen: (TvChannel) -> Unit) {
    val groups by vm.groups.collectAsStateWithLifecycle()
    val epg by vm.epg.collectAsStateWithLifecycle()
    // Текущее время для «Сейчас/Далее» — раз в 30 секунд
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }
    LaunchedEffect(Unit) { vm.refresh() }

    RowsScroll {
        LazyColumn(
            state = vm.list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = LocalUi.current.edge(28.dp), end = LocalUi.current.edge(28.dp), bottom = 40.dp),
        ) {
            if (groups.isEmpty()) {
                item(key = "empty") {
                    Text(
                        tr("Список каналов пуст. Каналы задаются в файле config/tv.json на GitHub.", "Список каналів порожній. Канали задаються у файлі config/tv.json на GitHub."),
                        style = MaterialTheme.typography.bodyLarge,
                        color = Palette.TextDim,
                        modifier = Modifier.padding(top = 24.dp, start = 8.dp),
                    )
                }
            }
            itemsIndexed(groups, key = { _, g -> "group:" + g.id }) { gi, group ->
                PosterRow(group.displayTitle, vm.rowState(group.id)) {
                    items(group.channels, key = { it.id }) { ch ->
                        val first = gi == 0 && ch === group.channels.first()
                        ChannelCard(
                            channel = ch,
                            nowNext = epg.nowNext(ch.id, now),
                            now = now,
                            onClick = { onOpen(ch) },
                            modifier = focusEntryModifier(entry.takeIf { first }),
                        )
                    }
                }
            }
            if (groups.isNotEmpty()) {
                item(key = "hint") {
                    Text(
                        tr(
                            "Только официальные бесплатные трансляции. Каналы TVP в прямом эфире доступны в Польше; " +
                                "часть украинских каналов идёт через официальные эфиры на YouTube.",
                            "Лише офіційні безкоштовні трансляції. Канали TVP у прямому ефірі доступні в Польщі; " +
                                "частина українських каналів іде через офіційні ефіри на YouTube.",
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = Palette.TextDim,
                        modifier = Modifier.padding(top = 14.dp, start = 8.dp),
                    )
                }
            }
        }
    }
}

private val CardWidth = 232.dp
private val TileHeight = 118.dp

/** Карточка канала. Все карточки одной высоты: строки «Сейчас» и «Далее» есть всегда, даже пустые. */
@Composable
private fun ChannelCard(channel: TvChannel, nowNext: NowNext?, now: Long, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectFocusVisibleAsState()
    val scale by animateFloatAsState(if (focused) 1.07f else 1f, label = "channelScale")
    if (BuildConfig.DEBUG) LaunchedEffect(focused) { if (focused) Log.d("TorrKinoFocus", "card ${channel.name}") }
    val shape = RoundedCornerShape(10.dp)
    val current = nowNext?.now
    val next = nowNext?.next
    Column(
        modifier = modifier
            .width(CardWidth)
            .scale(scale)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(
            Modifier
                .size(CardWidth, TileHeight)
                .clip(shape)
                .background(tileColor(channel.id), shape)
                .border(if (focused) 3.dp else 0.dp, if (focused) Color.White else Color.Transparent, shape),
        ) {
            if (channel.logo != null) {
                AsyncImage(
                    model = channel.logo,
                    contentDescription = channel.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(18.dp),
                )
            } else {
                Text(
                    channel.name,
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 12.dp),
                )
            }
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(Palette.Accent)
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            ) {
                Text("LIVE", style = MaterialTheme.typography.labelSmall, color = Color.White)
            }
        }
        Text(
            current?.title ?: channel.note?.replaceFirstChar { it.uppercase() } ?: tr("Прямой эфир", "Прямий ефір"),
            style = MaterialTheme.typography.labelLarge,
            color = if (focused) Palette.Text else Palette.TextDim,
            maxLines = 1,
            minLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // Сколько прошло от текущей передачи
        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(if (current != null) Color(0x33FFFFFF) else Color.Transparent)) {
            if (current != null) {
                Box(Modifier.fillMaxWidth(current.progress(now).coerceAtLeast(0.02f)).height(4.dp).background(Palette.Accent))
            }
        }
        Text(
            next?.let { tr("Далее", "Далі") + " ${formatTime(it.start)} · ${it.title}" }.orEmpty(),
            style = MaterialTheme.typography.labelSmall,
            color = Palette.TextDim,
            maxLines = 1,
            minLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Цвет плитки канала — постоянный для каждого канала, тёмный, чтобы белый текст читался. */
private fun tileColor(id: String): Color {
    val colors = listOf(
        Color(0xFF283593), Color(0xFF00695C), Color(0xFF6A1B9A), Color(0xFF1565C0), Color(0xFF8E2B28),
        Color(0xFF2E7D32), Color(0xFF4E342E), Color(0xFF37474F), Color(0xFFAD1457), Color(0xFF00838F),
    )
    return colors[Math.floorMod(id.hashCode(), colors.size)]
}

internal fun formatTime(ms: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
