package com.torrkino.tv.ui.components

import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager

/**
 * Показывать ли рамку фокуса. На телевизоре — всегда, когда элемент в фокусе.
 * На телефоне — только если управляют стрелками (клавиатура, пульт); после касания пальцем рамки нет,
 * иначе подсвечивались бы кнопки, на которые приложение само ставит фокус.
 */
@Composable
fun InteractionSource.collectFocusVisibleAsState(): State<Boolean> {
    val focused = collectIsFocusedAsState()
    val phone = LocalUi.current.phone
    val modes = LocalInputModeManager.current
    return remember(focused, phone, modes) {
        derivedStateOf { focused.value && (!phone || modes.inputMode == InputMode.Keyboard) }
    }
}
