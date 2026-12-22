package com.torrkino.tv.ui.components

import android.util.Log
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.torrkino.core.catalog.ratingLabel
import com.torrkino.tv.BuildConfig
import com.torrkino.tv.ui.theme.Palette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

val PosterWidth = 124.dp
val PosterHeight = 186.dp

/** Цвет оценки (из 10), как принято на сайтах с оценками: хорошая — зелёная, плохая — красная. */
fun ratingColor(v: Double): Color = when {
    v >= 7.0 -> Color(0xFF2E9E44)
    v >= 5.0 -> Color(0xFF6E6E6E)
    else -> Color(0xFFC62828)
}

/**
 * Карточка фильма: постер, название, подпись. При фокусе увеличивается и получает белую рамку.
 * progress — полоска «сколько просмотрено» (0..1) для «Продолжить просмотр»; rating — оценка в углу постера.
 */
@Composable
fun PosterCard(
    title: String,
    subtitle: String?,
    posterUrl: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    progress: Float? = null,
    badge: String? = null,
    rating: Double? = null,
    width: Dp = PosterWidth,
    height: Dp = PosterHeight,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectFocusVisibleAsState()
    val pressed by interaction.collectIsPressedAsState()
    // Пульт: в фокусе карточка крупнее; палец: при нажатии чуть «проседает»
    // Значение читается только при отрисовке (graphicsLayer): карточка не пересобирается на каждом кадре
    val scale = animateFloatAsState(if (focused) 1.08f else if (pressed) 0.96f else 1f, label = "posterScale")
    // Отладочная сборка: куда перешёл фокус (для проверки на эмуляторе)
    if (BuildConfig.DEBUG) LaunchedEffect(focused) { if (focused) Log.d("TorrKinoFocus", "card $title") }
    val shape = RoundedCornerShape(10.dp)
    val row = LocalRow.current
    val place = remember { Place() }
    Column(
        modifier = modifier
            .width(width)
            .onPlaced { place.coordinates = it }
            .onFocusChanged { if (it.isFocused) row?.scrollTo(place.coordinates) }
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier
                .size(width, height)
                .clip(shape)
                .background(Palette.Surface, shape)
                .border(if (focused) 3.dp else 0.dp, if (focused) Color.White else Color.Transparent, shape),
        ) {
            // Пока постера нет (или он не загрузился) — название на цветном фоне
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = Palette.TextDim,
                textAlign = TextAlign.Center,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(10.dp),
            )
            if (posterUrl != null) {
                AsyncImage(
                    model = posterUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (rating != null) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(ratingColor(rating))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Text(ratingLabel(rating), style = MaterialTheme.typography.labelMedium, color = Color.White)
                }
            }
            if (badge != null) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xCC000000))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Text(badge, style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
            }
            if (progress != null) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(5.dp)
                        .background(Color(0x99000000)),
                ) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0.02f, 1f)).height(5.dp).background(Palette.Accent))
                }
            }
        }
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = if (focused) Palette.Text else Palette.TextDim,
            // Все карточки одной высоты (название — всегда две строки, подпись — всегда одна):
            // иначе «вниз» с короткой карточки уводит фокус на соседнюю высокую в том же ряду
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            subtitle.orEmpty(),
            style = MaterialTheme.typography.labelSmall,
            color = Palette.TextDim,
            minLines = 1,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Положение карточки; обычное поле, чтобы его запись не вызывала перерисовку. */
private class Place {
    var coordinates: LayoutCoordinates? = null
}

/** Плавный сдвиг ряда на ТВ: карточка в фокусе встаёт на [ROW_PIVOT] ширины ряда. */
private class RowScroller(private val state: LazyListState, private val scope: CoroutineScope) {
    var coordinates: LayoutCoordinates? = null

    fun scrollTo(card: LayoutCoordinates?) {
        val row = coordinates?.takeIf { it.isAttached } ?: return
        val target = card?.takeIf { it.isAttached } ?: return
        val distance = row.localPositionOf(target, Offset.Zero).x - row.size.width * ROW_PIVOT
        // Новое нажатие отменяет прежнюю анимацию и продолжает с того места, где ряд сейчас
        scope.launch { state.animateScrollBy(distance, tween(ROW_SCROLL_MS, easing = LinearOutSlowInEasing)) }
    }
}

private val LocalRow = staticCompositionLocalOf<RowScroller?> { null }

/** Ряд карточек с заголовком. */
@Composable
fun PosterRow(
    title: String,
    state: LazyListState,
    modifier: Modifier = Modifier,
    content: LazyListScope.() -> Unit,
) {
    Column(modifier) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = Palette.Text,
            modifier = Modifier.padding(start = 8.dp, top = 10.dp, bottom = 4.dp),
        )
        val scope = rememberCoroutineScope()
        val tv = isTvRow()
        val scroller = remember(state, scope, tv) { if (tv) RowScroller(state, scope) else null }
        CompositionLocalProvider(LocalRow provides scroller) {
            CardRowScroll {
                LazyRow(
                    state = state,
                    modifier = Modifier.onPlaced { scroller?.coordinates = it },
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    // Запас по краям, чтобы увеличенная карточка в фокусе не обрезалась
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    content = content,
                )
            }
        }
    }
}
