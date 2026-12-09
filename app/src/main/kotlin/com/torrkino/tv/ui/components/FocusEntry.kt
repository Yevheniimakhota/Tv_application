package com.torrkino.tv.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester

/**
 * Куда попадает фокус, когда с панели вкладок нажали «вниз»: на первую карточку первого ряда,
 * а не на ту, что оказалась ближе к вкладке по горизонтали.
 * Пока такой карточки на экране нет (загрузка, вкладка без рядов) — обычный переход по направлению.
 */
class FocusEntry {
    val requester = FocusRequester()
    private var attached by mutableIntStateOf(0)

    /** Для Modifier.focusRestorer(...) у содержимого вкладки. */
    val fallback: FocusRequester get() = if (attached > 0) requester else FocusRequester.Default

    internal fun attach() { attached++ }
    internal fun detach() { attached-- }
}

/** Пометить элемент как точку входа. entry = null — обычный элемент. */
@Composable
fun focusEntryModifier(entry: FocusEntry?): Modifier {
    if (entry == null) return Modifier
    DisposableEffect(entry) {
        entry.attach()
        onDispose { entry.detach() }
    }
    return Modifier.focusRequester(entry.requester)
}
