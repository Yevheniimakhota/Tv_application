package com.torrkino.tv.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Раскладка интерфейса. [phone] — телефон или планшет (касания), [compact] — узкий экран
 * (телефон в вертикальном положении): кнопки переносятся на новую строку, карточка фильма — в столбик.
 */
@Immutable
data class UiLayout(val phone: Boolean = false, val compact: Boolean = false) {
    /**
     * Отступ содержимого от краёв экрана. На телевизоре он большой: края картинки у многих ТВ и проекторов
     * уходят за рамку. На телефоне — небольшой.
     */
    fun edge(tv: Dp): Dp = when {
        compact -> 12.dp
        phone -> minOf(tv, 24.dp)
        else -> tv
    }
}

val LocalUi = staticCompositionLocalOf { UiLayout() }
