package com.torrkino.tv.ui.search

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.speech.RecognizerIntent
import android.view.Display
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.torrkino.core.search.TorrentResult
import com.torrkino.core.util.formatSize
import com.torrkino.tv.ui.components.LocalUi
import com.torrkino.tv.ui.components.HRow
import com.torrkino.tv.ui.components.Tag
import com.torrkino.tv.ui.components.TvButton
import com.torrkino.tv.ui.components.TvChip
import com.torrkino.tv.ui.components.TvFocusable
import com.torrkino.tv.ui.theme.Palette
import kotlinx.coroutines.delay
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.rememberCoroutineScope
import androidx.activity.compose.BackHandler

@Composable
fun SearchScreen(
    vm: SearchViewModel,
    engineWarning: String?,
    /** Экран показан после возврата с раздачи — вернуть фокус на неё. */
    takeFocus: Boolean,
    onOpen: (TorrentResult) -> Unit,
    /** «Назад» из результатов: вернуться на карточку фильма, с которой начат поиск. */
    onBack: (() -> Unit)? = null,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val suggestions by vm.suggestions.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val searchFocus = remember { FocusRequester() }
    val firstResultFocus = remember { FocusRequester() }
    val returnFocus = remember { FocusRequester() }
    var studioDialog by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }
    // Значение поля с позицией курсора: нужно, чтобы «вправо» в конце текста переходило к кнопкам
    var field by remember { mutableStateOf(TextFieldValue(state.query, TextRange(state.query.length))) }
    LaunchedEffect(state.query) {
        if (state.query != field.text) field = TextFieldValue(state.query, TextRange(state.query.length))
    }
    val scope = rememberCoroutineScope()
    val tvSupports4k = remember { displaySupports4k(context) }
    val voiceLabelMap = remember(state.outcome) { vm.voiceLabels.toMap() }

    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val text = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (!text.isNullOrBlank()) vm.search(text)
    }
    val voiceIntent = remember {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            .putExtra(RecognizerIntent.EXTRA_PROMPT, "Скажите название фильма")
    }
    val voiceAvailable = remember { voiceIntent.resolveActivity(context.packageManager) != null }

    // Вернулись с раздачи — фокус обратно на неё
    LaunchedEffect(Unit) {
        if (!takeFocus) return@LaunchedEffect
        delay(50)
        val back = vm.lastOpenedKey != null && state.visible.any { it.key == vm.lastOpenedKey }
        runCatching { if (back) returnFocus.requestFocus() else searchFocus.requestFocus() }
    }
    // «Назад» в списке раздач — вернуться к строке поиска (второе «Назад» — на Главную)
    BackHandler(enabled = state.outcome != null && !searchFocused) {
        scope.launch { runCatching { vm.listState.scrollToItem(0) } }
        runCatching { searchFocus.requestFocus() }
    }
    // Поиск начат с карточки фильма — «Назад» возвращает к ней
    BackHandler(enabled = onBack != null) { onBack?.invoke() }
    // После нового поиска — фокус на первую раздачу (один раз на каждый поиск)
    LaunchedEffect(state.searchSerial) {
        if (state.searchSerial > vm.focusedSerial && state.visible.isNotEmpty()) {
            vm.focusedSerial = state.searchSerial
            keyboard?.hide()
            delay(150)
            runCatching { firstResultFocus.requestFocus() }
        }
    }

    Column(Modifier.fillMaxSize().padding(start = LocalUi.current.edge(36.dp), end = LocalUi.current.edge(36.dp), top = 8.dp, bottom = 12.dp)) {
        // ---------- верхняя панель
        val compact = LocalUi.current.compact
        // Телефон вертикально: строка поиска на всю ширину, кнопки — под ней
        HRow(spacing = if (compact) 8.dp else 14.dp, modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = field,
                onValueChange = {
                    field = it
                    vm.onType(it.text)
                },
                singleLine = true,
                placeholder = { Text("Название фильма или сериала") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    keyboard?.hide()
                    vm.search()
                }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color.White,
                    unfocusedBorderColor = Palette.TextDim,
                    focusedTextColor = Palette.Text,
                    unfocusedTextColor = Palette.Text,
                    cursorColor = Palette.Accent,
                ),
                textStyle = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .then(if (compact) Modifier.fillMaxWidth() else Modifier.weight(1f))
                    .onFocusChanged { searchFocused = it.hasFocus }
                    .focusRequester(searchFocus)
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (e.key) {
                            Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
                            Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
                            Key.DirectionRight ->
                                if (field.selection.end >= field.text.length) focusManager.moveFocus(FocusDirection.Right) else false
                            else -> false
                        }
                    },
            )
            TvButton("Найти", onClick = { keyboard?.hide(); vm.search() }, primary = true)
            if (voiceAvailable) {
                TvButton("🎤 Голосом", onClick = { runCatching { voiceLauncher.launch(voiceIntent) } })
            }
            // Последней — чтобы «вправо, ОК» из строки по-прежнему запускало поиск, а не стирало текст
            if (state.query.isNotEmpty() || state.outcome != null || state.error != null) {
                TvButton("✕ Очистить", onClick = {
                    vm.clear()
                    field = TextFieldValue("")
                    scope.launch {
                        runCatching { vm.listState.scrollToItem(0) }
                        delay(50)
                        runCatching { searchFocus.requestFocus() }
                    }
                })
            }
        }

        // ---------- подсказки названий
        if (suggestions.isNotEmpty() && !state.loading) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            ) {
                item {
                    Text("Может быть:", style = MaterialTheme.typography.labelLarge, color = Palette.TextDim)
                }
                items(suggestions) { s ->
                    TvChip(s.label, selected = false, onClick = {
                        keyboard?.hide()
                        field = TextFieldValue(s.title, TextRange(s.title.length))
                        vm.search(s.title)
                    })
                }
            }
        }

        // ---------- состояние трекеров
        val statusLine = buildString {
            state.outcome?.statuses?.forEach { st ->
                if (isNotEmpty()) append("   •   ")
                append(st.trackerName).append(": ")
                append(
                    when {
                        st.needsLogin -> "нужен вход (Настройки)"
                        st.error != null -> shortError(st.error!!)
                        st.note != null -> st.note!!
                        else -> "${st.found}"
                    },
                )
            }
            state.outcome?.foreignQuery?.let { append("   •   зарубежные — по «").append(it).append("»") }
        }
        if (statusLine.isNotEmpty() || engineWarning != null) {
            Text(
                listOfNotNull(statusLine.ifEmpty { null }, engineWarning).joinToString("    ⚠ "),
                style = MaterialTheme.typography.labelMedium,
                color = Palette.TextDim,
                modifier = Modifier.padding(top = 8.dp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        when {
            state.loading -> HRow(modifier = Modifier.padding(top = 40.dp)) {
                CircularProgressIndicator(color = Palette.Accent)
                Text("Ищем на трекерах…", style = MaterialTheme.typography.titleMedium)
            }

            state.outcome == null && state.error == null -> Column(Modifier.padding(top = 40.dp)) {
                Text("Введите название и нажмите «Найти».", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Поиск идёт сразу по всем включённым трекерам. Фильтры качества и озвучки запоминаются.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextDim,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            else -> LazyColumn(
                state = vm.listState,
                modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 8.dp, horizontal = 6.dp),
            ) {
                item(key = "filters") {
                    Filters(vm, state, onStudio = { studioDialog = true })
                }
                state.error?.let { err ->
                    item(key = "error") {
                        Text(err, style = MaterialTheme.typography.bodyLarge, color = Palette.Warn)
                    }
                }
                if (state.visible.isEmpty() && (state.outcome?.results?.isNotEmpty() == true)) {
                    item(key = "empty") {
                        Text(
                            "Под выбранные фильтры ничего не подходит. Снимите часть фильтров.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = Palette.Warn,
                        )
                    }
                }
                items(state.visible, key = { it.key }) { r ->
                    val isFirst = r.key == state.visible.first().key
                    val isReturn = r.key == vm.lastOpenedKey
                    var m: Modifier = Modifier.fillMaxWidth()
                    if (isFirst) m = m.focusRequester(firstResultFocus)
                    if (isReturn && !isFirst) m = m.focusRequester(returnFocus)
                    if (isReturn && isFirst) m = m.focusRequester(returnFocus)
                    ResultRow(
                        r = r,
                        voiceLabels = voiceLabelMap,
                        tvSupports4k = tvSupports4k,
                        modifier = m,
                        onClick = {
                            vm.lastOpenedKey = r.key
                            onOpen(r)
                        },
                    )
                }
            }
        }
    }

    if (studioDialog) {
        StudioDialog(
            studios = state.studios,
            selected = state.filter.studio,
            onSelect = {
                vm.setStudio(it)
                studioDialog = false
            },
            onDismiss = { studioDialog = false },
        )
    }
}

@Composable
private fun Filters(vm: SearchViewModel, state: SearchUiState, onStudio: () -> Unit) {
    val f = state.filter
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.card?.let { c ->
            FilterRow("Фильм") {
                item {
                    TvChip(
                        "Только «${c.title}»" + (if (c.kind != "series" && c.year != null) ", ${c.year}" else "") +
                            "   (нажмите — показать все раздачи)",
                        selected = true,
                        onClick = { vm.clearCard() },
                    )
                }
            }
        }
        FilterRow("Качество") {
            item { TvChip("Любое", selected = f.qualityIds.isEmpty(), onClick = { vm.toggleQuality(null) }) }
            items(vm.qualityLabels) { (id, label) ->
                TvChip(label, selected = id in f.qualityIds, onClick = { vm.toggleQuality(id) })
            }
        }
        FilterRow("Озвучка") {
            item { TvChip("Любая", selected = f.voiceIds.isEmpty(), onClick = { vm.toggleVoice(null) }) }
            items(vm.voiceLabels) { (id, label) ->
                TvChip(label, selected = id in f.voiceIds, onClick = { vm.toggleVoice(id) })
            }
        }
        FilterRow("Ещё") {
            item { TvChip("Студия: ${f.studio ?: "любая"}", selected = f.studio != null, onClick = onStudio) }
            item { TvChip(f.sort.label, selected = false, onClick = { vm.nextSort() }) }
            item { TvChip("Скрывать без сидов", selected = f.hideDead, onClick = { vm.toggleHideDead() }) }
        }
        val total = state.outcome?.results?.size ?: 0
        Text(
            "Показано ${state.visible.size} из $total" +
                if (f.voiceIds.isNotEmpty()) "   (раздачи без указания озвучки скрыты)" else "",
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextDim,
        )
    }
}

@Composable
private fun FilterRow(title: String, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = Palette.TextDim, modifier = Modifier.width(96.dp))
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
            content = content,
        )
    }
}

@Composable
private fun ResultRow(
    r: TorrentResult,
    voiceLabels: Map<String, String>,
    tvSupports4k: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    TvFocusable(onClick = onClick, modifier = modifier, focusScale = 1.015f) { _ ->
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                r.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            HRow(spacing = 8.dp) {
                r.info.qualityLabel?.let { Tag(it, color = Palette.ChipSelected) }
                if (r.info.hdr) Tag("HDR")
                if (r.info.qualityId == "2160p" && !tvSupports4k) Tag("экран не 4K", color = Palette.Warn, textColor = Color.Black)
                r.info.sourceLabel?.let { Tag(it, color = if (r.info.sourceId == "cam") Palette.Warn else Palette.Chip) }
                r.info.voiceIds.mapNotNull { voiceLabels[it] }.take(3).forEach { Tag(it) }
                r.info.studios.take(3).forEach { Tag(it) }
                Spacer(Modifier.weight(1f))
                Text(formatSize(r.sizeBytes), style = MaterialTheme.typography.labelLarge)
                val seeds = r.seeders ?: 0
                Text(
                    "▲ ${r.seeders ?: "?"}",
                    style = MaterialTheme.typography.labelLarge,
                    color = when {
                        seeds >= 20 -> Palette.Good
                        seeds >= 5 -> Palette.Warn
                        else -> Palette.Bad
                    },
                )
                Text(r.trackerName, style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
            }
        }
    }
}

@Composable
private fun StudioDialog(studios: List<String>, selected: String?, onSelect: (String?) -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .width(460.dp)
                .background(Palette.Surface, RoundedCornerShape(16.dp))
                .padding(20.dp),
        ) {
            TvFocusable(onClick = { onSelect(null) }, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Text(if (selected == null) "✓ Любая студия" else "Любая студия")
            }
            if (studios.isEmpty()) {
                Text("В результатах не найдено названий студий", color = Palette.TextDim)
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(4.dp)) {
                items(studios) { s ->
                    TvFocusable(onClick = { onSelect(s) }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (s == selected) "✓ $s" else s)
                    }
                }
            }
        }
    }
}

private fun displaySupports4k(context: Context): Boolean = runCatching {
    val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    val d = dm.getDisplay(Display.DEFAULT_DISPLAY)
    d.supportedModes.maxOf { maxOf(it.physicalWidth, it.physicalHeight) } >= 3200
}.getOrDefault(false)

/** Короткая причина ошибки трекера для строки состояния. */
private fun shortError(message: String): String {
    val m = message.lowercase()
    return when {
        "через браузер" in m -> "нужен вход через браузер (Настройки)"
        "cloudflare" in m || "проверку браузера" in m -> "проверка Cloudflare"
        "недоступ" in m || "timeout" in m || "timed out" in m || "connect" in m -> "сайт недоступен"
        "логин" in m || "вход" in m || "парол" in m -> "ошибка входа"
        else -> "ошибка"
    }
}
