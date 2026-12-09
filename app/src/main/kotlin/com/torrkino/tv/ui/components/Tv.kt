package com.torrkino.tv.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.torrkino.tv.ui.theme.Palette

/**
 * Базовый элемент для пульта: при фокусе увеличивается и получает белую рамку.
 * Нажатие — кнопка OK на пульте.
 */
@Composable
fun TvFocusable(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: RoundedCornerShape = RoundedCornerShape(12.dp),
    color: Color = Palette.Surface,
    focusedColor: Color = Palette.SurfaceFocused,
    focusScale: Float = 1.04f,
    padding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
    content: @Composable (focused: Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectFocusVisibleAsState()
    // Касание на телефоне: фокуса нет, поэтому подсвечиваем элемент, пока на него нажимают
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (focused) focusScale else 1f, label = "focusScale")
    Box(
        modifier = modifier
            .scale(scale)
            .clip(shape)
            .background(if (focused || pressed) focusedColor else color, shape)
            .border(BorderStroke(if (focused) 3.dp else 0.dp, if (focused) Color.White else Color.Transparent), shape)
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
            .padding(padding),
    ) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) Palette.Text else Palette.TextDim) {
            content(focused)
        }
    }
}

@Composable
fun TvButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
) {
    TvFocusable(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        color = if (primary) Palette.Accent else Palette.Chip,
        focusedColor = if (primary) Palette.Accent else Palette.SurfaceFocused,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = LocalContentColor.current)
    }
}

/** Переключаемый фильтр-«чип». */
@Composable
fun TvChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvFocusable(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = if (selected) Palette.ChipSelected else Palette.Chip,
        focusedColor = if (selected) Palette.Accent else Palette.SurfaceFocused,
        padding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(
            (if (selected) "✓ " else "") + text,
            style = MaterialTheme.typography.labelLarge,
            color = LocalContentColor.current,
        )
    }
}

/** Маленькая плашка-метка: 1080p, Дубляж, LostFilm. */
@Composable
fun Tag(text: String, color: Color = Palette.Chip, textColor: Color = Palette.Text) {
    Box(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelMedium, color = textColor)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleLarge,
        color = Palette.Text,
        modifier = modifier.padding(top = 18.dp, bottom = 8.dp),
    )
}

/**
 * Ряд элементов. На узком экране (телефон вертикально) — с переносом на следующую строку,
 * чтобы кнопки не обрезались; [wrap] = false — всегда в одну строку.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HRow(
    spacing: Dp = 10.dp,
    modifier: Modifier = Modifier,
    wrap: Boolean = LocalUi.current.compact,
    content: @Composable RowScope.() -> Unit,
) {
    if (wrap) {
        FlowRow(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) { content() }
    } else {
        Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}

/** Сообщение на весь экран: ошибка, ожидание, пустой результат. */
@Composable
fun CenterMessage(title: String, details: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Box(Modifier.padding(LocalUi.current.edge(48.dp)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = Palette.Text)
            if (!details.isNullOrBlank()) {
                Text(details, style = MaterialTheme.typography.bodyLarge, color = Palette.TextDim)
            }
            HRow(spacing = 16.dp, content = actions)
        }
    }
}
