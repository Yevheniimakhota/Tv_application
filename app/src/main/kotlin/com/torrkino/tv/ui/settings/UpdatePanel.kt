package com.torrkino.tv.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.torrkino.core.util.formatSize
import com.torrkino.tv.ui.components.HRow
import com.torrkino.tv.ui.components.TvButton
import com.torrkino.tv.ui.theme.Palette
import kotlinx.coroutines.delay

/** Блок «Обновление» — в настройках и в окне при запуске. */
@Composable
fun UpdatePanel(vm: UpdateViewModel, showCheckButton: Boolean, onLater: (() -> Unit)? = null) {
    val state by vm.state.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Установлена версия ${vm.versionName}", style = MaterialTheme.typography.bodyLarge)
        when (val s = state) {
            UpdateUi.Idle -> Unit
            UpdateUi.Checking -> Text("Проверяем…", color = Palette.TextDim)
            UpdateUi.UpToDate -> Text("У вас последняя версия", color = Palette.Good)
            is UpdateUi.Available -> {
                Text(
                    "Доступна версия ${s.update.versionName} (${formatSize(s.update.apkSize)})",
                    style = MaterialTheme.typography.titleMedium,
                    color = Palette.Warn,
                )
                if (s.update.notes.isNotBlank()) {
                    Text(s.update.notes.take(400), style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
                }
                HRow {
                    TvButton("Обновить", onClick = { vm.install(s.update) }, primary = true)
                    if (onLater != null) TvButton("Позже", onClick = { vm.later(s.update); onLater() })
                }
            }
            is UpdateUi.Downloading -> {
                Text("Скачивание… ${(s.progress * 100).toInt()}%")
                LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.width(360.dp), color = Palette.Accent)
            }
            is UpdateUi.NeedPermission -> {
                Text(
                    "Разрешите ТоррКино устанавливать приложения: в открывшихся настройках включите " +
                        "«Разрешить из этого источника» (или «Неизвестные источники» → ТоррКино), затем вернитесь и нажмите «Обновить».",
                    style = MaterialTheme.typography.bodyMedium,
                )
                HRow {
                    TvButton("Открыть настройки", onClick = { vm.openPermissionSettings() }, primary = true)
                    TvButton("Обновить", onClick = { vm.install(s.update) })
                }
            }
            UpdateUi.Installing -> Text("Открываем установщик… Подтвердите установку.", color = Palette.Good)
            is UpdateUi.Error -> Text(s.message, color = Palette.Bad)
        }
        if (showCheckButton) {
            TvButton("Проверить обновления", onClick = { vm.check() })
        }
    }
}

/** Окно при запуске, если на GitHub есть новая версия. */
@Composable
fun UpdatePromptDialog(vm: UpdateViewModel) {
    val show by vm.showPrompt.collectAsStateWithLifecycle()
    if (!show) return
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(100)
        runCatching { focus.requestFocus() }
    }
    Dialog(onDismissRequest = { vm.showPrompt.value = false }) {
        Column(
            Modifier
                .width(560.dp)
                .background(Palette.Surface, RoundedCornerShape(16.dp))
                .padding(24.dp)
                .focusRequester(focus),
        ) {
            Text("Новая версия ТоррКино", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 12.dp))
            Column(Modifier.fillMaxWidth()) {
                UpdatePanel(vm, showCheckButton = false, onLater = { vm.showPrompt.value = false })
            }
        }
    }
}
