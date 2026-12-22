package com.torrkino.tv.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/**
 * Интерфейс на телевизоре рассчитан на экран 960×540 dp с обычным размером шрифта.
 * У многих ТВ и проекторов в настройках стоит крупный шрифт или другой масштаб экрана — тогда вкладки
 * не помещаются в строку, а ряды карточек обрезаются снизу. Поэтому на ТВ масштаб приводится к 960×540,
 * а системное увеличение шрифта не применяется (текст и так рассчитан на просмотр с дивана).
 */
fun tvDensity(base: Density, widthDp: Int, heightDp: Int): Density {
    val widthPx = widthDp * base.density
    val heightPx = heightDp * base.density
    // Экран «стоит» вертикально (так на ТВ не бывает) — масштаб не трогаем
    if (widthPx <= 0f || heightPx <= 0f || widthPx < heightPx) return Density(base.density, 1f)
    val d = minOf(widthPx / TV_WIDTH_DP, heightPx / TV_HEIGHT_DP)
    return Density(d, fontScale = 1f)
}

private const val TV_WIDTH_DP = 960f
private const val PREVIOUS_ROW_PEEK_DP = 28
private const val TV_HEIGHT_DP = 540f

/** Как прокручивать ряды карточек внутри списка рядов (обычное поведение платформы). */
@OptIn(ExperimentalFoundationApi::class)
private val LocalRowScrollSpec = staticCompositionLocalOf<BringIntoViewSpec?> { null }

/**
 * Список рядов карточек на ТВ: когда фокус переходит в другой ряд, этот ряд прокручивается к верху экрана
 * (его заголовок и карточки видны целиком, ниже выглядывает следующий ряд), а не останавливается
 * «впритык» у нижнего края с обрезанными подписями. На телефоне список листается пальцем — как обычно.
 *
 * Сверху остаётся видна нижняя строка предыдущего ряда. Это не только подсказка, что выше есть ещё ряды:
 * пока предыдущий ряд хоть немного на экране, «вверх» переходит на его карточку обычным путём. Если же он
 * целиком за краем, Compose достраивает его на лету, и в этом месте библиотеки бывает падение
 * («Place was called on a node which was placed already») и прыжок фокуса через ряд.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RowsScroll(content: @Composable () -> Unit) {
    if (LocalUi.current.phone) {
        content()
        return
    }
    val platform = LocalBringIntoViewSpec.current
    // Карточка — ниже заголовка ряда (≈ 36 dp) и запаса под увеличение в фокусе (10 dp),
    // а над заголовком — нижняя строка предыдущего ряда (≈ 28 dp)
    val pivot = with(LocalDensity.current) { (46 + PREVIOUS_ROW_PEEK_DP).dp.toPx() }
    val spec = remember(pivot) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - pivot
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, LocalRowScrollSpec provides platform, content = content)
}

/**
 * Страница с шапкой (карточка фильма): элемент в фокусе прокручивается ровно настолько, чтобы его было видно
 * целиком, а страница держится как можно ближе к началу. На Android TV система по умолчанию ставит элемент
 * в фокусе на треть высоты экрана — в карточке фильма это уводило вверх название и постер, как только фокус
 * вставал на кнопку «Выбрать раздачу и смотреть». Ряды карточек внутри страницы листаются, как обычно.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PageScroll(state: LazyListState, content: @Composable () -> Unit) {
    if (LocalUi.current.phone) {
        content()
        return
    }
    val platform = LocalBringIntoViewSpec.current
    val spec = remember(state) {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                // Насколько страница уже прокручена от начала (известно, пока виден первый элемент — шапка)
                if (state.firstVisibleItemIndex != 0 || size > containerSize) {
                    return super.calculateScrollDistance(offset, size, containerSize)
                }
                val scrolled = state.firstVisibleItemScrollOffset.toFloat()
                // Наименьшая прокрутка, при которой элемент виден целиком
                return maxOf(-scrolled, offset + size - containerSize)
            }
        }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, LocalRowScrollSpec provides platform, content = content)
}

/**
 * Как прокручивает Android TV (Leanback): элемент в фокусе — на 30 % высоты (ширины) от начала.
 * Нужен только отладочной сборке на эмуляторе: образ эмулятора — телефонный, и без этого проверка
 * не увидела бы, как экраны прокручиваются на настоящем телевизоре.
 */
@OptIn(ExperimentalFoundationApi::class)
val TvPivotSpec: BringIntoViewSpec = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val target = 0.3f * containerSize
        val leading = if (size <= containerSize && containerSize - target < size) containerSize - size else target
        return offset - leading
    }
}

/** true — ряд на телевизоре (внутри [RowsScroll] или [PageScroll]): он прокручивается сам и плавно. */
@Composable
fun isTvRow(): Boolean = LocalRowScrollSpec.current != null

/** Где в ряду стоит карточка в фокусе (доля ширины от начала) — как на Android TV. */
const val ROW_PIVOT = 0.3f

/** Сколько длится сдвиг ряда на одно нажатие, мс. Больше — плавнее, меньше — отзывчивее. */
const val ROW_SCROLL_MS = 350

/** Отключает системную прокрутку ряда: вместо неё работает своя анимация в PosterRow. */
@OptIn(ExperimentalFoundationApi::class)
private val NoScrollSpec: BringIntoViewSpec = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

/** Ряд карточек PosterRow: на телефоне — обычная прокрутка, на ТВ — см. [NoScrollSpec]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CardRowScroll(content: @Composable () -> Unit) {
    if (!isTvRow()) content() else CompositionLocalProvider(LocalBringIntoViewSpec provides NoScrollSpec, content = content)
}

/** Прочий горизонтальный ряд внутри [RowsScroll] (кнопки, фильтры): прокручивается, как обычно. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlatformScroll(content: @Composable () -> Unit) {
    val platform = LocalRowScrollSpec.current
    if (platform == null) content() else CompositionLocalProvider(LocalBringIntoViewSpec provides platform, content = content)
}
