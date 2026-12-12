package com.torrkino.tv.ui.search

import com.torrkino.core.net.NetConfig
import com.torrkino.core.util.tr
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.speech.RecognizerIntent
import android.view.Display
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.torrkino.core.search.TorrentResult
import com.torrkino.core.util.formatSize
import com.torrkino.tv.ui.components.LocalUi
import com.torrkino.tv.ui.components.HRow
import com.torrkino.tv.ui.components.Tag
import com.torrkino.tv.ui.components.TvButton
import com.torrkino.tv.ui.components.TvChip
import com.torrkino.tv.ui.components.TvFocusable
import com.torrkino.tv.ui.components.TvSwitch
import com.torrkino.core.search.Facet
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
    var searchFocused by remember { mutableStateOf(false) }
    // Значение поля с позицией курсора: нужно, чтобы «вправо» в конце текста переходило к кнопкам
    var field by remember { mutableStateOf(TextFieldValue(state.query, TextRange(state.query.length))) }
    // Текст из модели — только когда его поменяло само приложение. По state.query нельзя:
    // при быстром наборе оно приходит с опозданием и откатывало поле, теряя буквы («Big Buk Bunny»).
    LaunchedEffect(state.queryEdit) {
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
            .putExtra(RecognizerIntent.EXTRA_PROMPT, tr("Скажите название фильма", "Скажіть назву фільму російською або англійською"))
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
                placeholder = { Text(tr("Название фильма или сериала", "Назва фільму або серіалу")) },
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
            TvButton(tr("Найти", "Знайти"), onClick = { keyboard?.hide(); vm.search() }, primary = true)
            if (voiceAvailable) {
                TvButton(tr("🎤 Голосом", "🎤 Голосом"), onClick = { runCatching { voiceLauncher.launch(voiceIntent) } })
            }
            // Последней — чтобы «вправо, ОК» из строки по-прежнему запускало поиск, а не стирало текст
            if (state.query.isNotEmpty() || state.outcome != null || state.error != null) {
                TvButton(tr("✕ Очистить", "✕ Очистити"), onClick = {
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
                    Text(tr("Может быть:", "Можливо:"), style = MaterialTheme.typography.labelLarge, color = Palette.TextDim)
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
                        st.needsLogin -> tr("нужен вход (Настройки)", "потрібен вхід (Налаштування)")
                        st.error != null -> shortError(st.error!!)
                        st.note != null -> st.note!!
                        else -> "${st.found}"
                    },
                )
            }
            state.outcome?.foreignQuery?.let { append(tr("   •   зарубежные — по «", "   •   зарубіжні — за «")).append(it).append("»") }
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

        // Оператор блокирует трекеры: подсказать, что делать
        val blockedCount = state.outcome?.statuses?.count { it.error?.contains("заблок") == true } ?: 0
        if (blockedCount > 0) {
            Text(
                if (NetConfig.secureDns) {
                    tr(
                        "⚠ Похоже, ваш оператор блокирует часть трекеров ($blockedCount) — защищённый DNS не помог. Они откроются через VPN; остальные работают.",
                        "⚠ Схоже, ваш оператор блокує частину трекерів ($blockedCount) — захищений DNS не допоміг. Вони відкриються через VPN; решта працює.",
                    )
                } else {
                    tr(
                        "⚠ Похоже, ваш оператор блокирует часть трекеров ($blockedCount). Включите «Защищённый DNS» в Настройках (раздел «Сеть»); там же — «Проверка связи».",
                        "⚠ Схоже, ваш оператор блокує частину трекерів ($blockedCount). Увімкніть «Захищений DNS» у Налаштуваннях (розділ «Мережа»); там же — «Перевірка зв'язку».",
                    )
                },
                style = MaterialTheme.typography.labelMedium,
                color = Palette.Warn,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        when {
            state.loading -> HRow(modifier = Modifier.padding(top = 40.dp)) {
                CircularProgressIndicator(color = Palette.Accent)
                Text(tr("Ищем на трекерах…", "Шукаємо на трекерах…"), style = MaterialTheme.typography.titleMedium)
            }

            state.outcome == null && state.error == null -> Column(Modifier.padding(top = 40.dp)) {
                Text(tr("Введите название и нажмите «Найти».", "Введіть назву й натисніть «Знайти»."), style = MaterialTheme.typography.titleMedium)
                Text(
                    tr(
                        "Поиск идёт сразу по всем включённым трекерам. Фильтры качества и озвучки запоминаются.",
                        "Пошук іде одразу по всіх увімкнених трекерах. Більшість трекерів російськомовні — шукайте назву російською або англійською; Toloka шукає українською. " +
                            "Фільтри якості та озвучення запам'ятовуються.",
                    ),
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
                    Filters(vm, state)
                }
                state.error?.let { err ->
                    item(key = "error") {
                        Text(err, style = MaterialTheme.typography.bodyLarge, color = Palette.Warn)
                    }
                }
                if (state.visible.isEmpty() && (state.outcome?.results?.isNotEmpty() == true)) {
                    item(key = "empty") {
                        Text(
                            tr("Под выбранные фильтры ничего не подходит. Снимите часть фильтров.", "Під вибрані фільтри нічого не підходить. Зніміть частину фільтрів."),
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
}

/** Сколько студий показывать кнопками (самые частые в результатах). */
private const val MAX_STUDIOS = 14

@Composable
private fun Filters(vm: SearchViewModel, state: SearchUiState) {
    val f = state.filter
    val c = state.counts
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.card?.let { card ->
            FilterRow(tr("Фильм", "Фільм")) {
                item {
                    TvChip(
                        tr("Только «${card.title}»", "Лише «${card.title}»") + (if (card.kind != "series" && card.year != null) ", ${card.year}" else "") +
                            tr("   (нажмите — показать все раздачи)", "   (натисніть — показати всі роздачі)"),
                        selected = true,
                        onClick = { vm.clearCard() },
                    )
                }
            }
        }
        FilterSummary(vm, state)
        FilterRow(tr("Качество", "Якість")) {
            item { TvChip(tr("Любое", "Будь-яка"), selected = f.qualityIds.isEmpty(), onClick = { vm.toggleQuality(null) }, count = c.total(Facet.QUALITY)) }
            items(vm.qualityLabels) { (id, label) ->
                TvChip(label, selected = id in f.qualityIds, onClick = { vm.toggleQuality(id) }, count = c.count(Facet.QUALITY, id))
            }
        }
        val languages = vm.languageLabels
        if (languages.isNotEmpty()) {
            FilterRow(tr("Язык", "Мова")) {
                item { TvChip(tr("Любой", "Будь-яка"), selected = f.languageIds.isEmpty(), onClick = { vm.toggleLanguage(null) }, count = c.total(Facet.LANGUAGE)) }
                items(languages) { (id, label) ->
                    TvChip(label, selected = id in f.languageIds, onClick = { vm.toggleLanguage(id) }, count = c.count(Facet.LANGUAGE, id))
                }
            }
        }
        FilterRow(tr("Озвучка", "Озвучення")) {
            item { TvChip(tr("Любая", "Будь-яке"), selected = f.voiceIds.isEmpty(), onClick = { vm.toggleVoice(null) }, count = c.total(Facet.VOICE)) }
            items(vm.voiceLabels) { (id, label) ->
                TvChip(label, selected = id in f.voiceIds, onClick = { vm.toggleVoice(id) }, count = c.count(Facet.VOICE, id))
            }
        }
        // Студии — кнопками: выбранные и самые частые в найденных раздачах
        val studios = f.studios.toList() + c.ranked(Facet.STUDIO).filter { it !in f.studios }.take(MAX_STUDIOS)
        FilterRow(tr("Студия", "Студія")) {
            item { TvChip(tr("Любая", "Будь-яка"), selected = f.studios.isEmpty(), onClick = { vm.toggleStudio(null) }, count = c.total(Facet.STUDIO)) }
            if (studios.isEmpty()) {
                item {
                    Text(
                        tr("в названиях найденных раздач студии не указаны", "у назвах знайдених роздач студії не вказано"),
                        style = MaterialTheme.typography.labelLarge,
                        color = Palette.TextDim,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
            items(studios) { name ->
                TvChip(name, selected = name in f.studios, onClick = { vm.toggleStudio(name) }, count = c.count(Facet.STUDIO, name))
            }
        }
        FilterRow(tr("Ещё", "Ще")) {
            item {
                TvChip(
                    tr("Сортировка: ", "Сортування: ") + f.sort.label.lowercase() + "  ▸",
                    selected = false,
                    onClick = { vm.nextSort() },
                )
            }
            item {
                TvSwitch(
                    tr("Скрывать без сидов", "Приховувати без сідів"),
                    checked = f.hideDead,
                    onClick = { vm.toggleHideDead() },
                    onLabel = tr("ВКЛ", "УВІМК"),
                    offLabel = tr("ВЫКЛ", "ВИМК"),
                )
            }
        }
    }
}

/** Что сейчас включено в фильтре, кнопка «Сбросить» и сколько раздач показано. */
@Composable
private fun FilterSummary(vm: SearchViewModel, state: SearchUiState) {
    val f = state.filter
    val on = buildList {
        addAll(vm.qualityLabels.filter { it.first in f.qualityIds }.map { it.second })
        addAll(vm.languageLabels.filter { it.first in f.languageIds }.map { it.second })
        addAll(vm.voiceLabels.filter { it.first in f.voiceIds }.map { it.second })
        addAll(f.studios)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            if (on.isEmpty()) {
                tr("Фильтры выключены — показаны все раздачи", "Фільтри вимкнено — показано всі роздачі")
            } else {
                tr("Включено: ", "Увімкнено: ") + on.joinToString(" · ")
            },
            style = MaterialTheme.typography.titleMedium,
            color = if (on.isEmpty()) Palette.TextDim else Palette.Text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (f.isNarrowed) {
            TvChip(tr("✕ Сбросить фильтры", "✕ Скинути фільтри"), selected = false, onClick = { vm.resetFilters() })
        }
    }
    val hidden = when {
        f.languageIds.isNotEmpty() -> tr("   (раздачи, где язык озвучки не указан, скрыты)", "   (роздачі, де мову озвучення не вказано, приховано)")
        f.voiceIds.isNotEmpty() -> tr("   (раздачи без указания озвучки скрыты)", "   (роздачі без зазначеного озвучення приховано)")
        else -> ""
    }
    Text(
        tr("Показано ${state.visible.size} из ${state.total}", "Показано ${state.visible.size} з ${state.total}") + hidden,
        style = MaterialTheme.typography.labelMedium,
        color = Palette.TextDim,
    )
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
                if (r.info.qualityId == "2160p" && !tvSupports4k) Tag(tr("экран не 4K", "екран не 4K"), color = Palette.Warn, textColor = Color.Black)
                r.info.sourceLabel?.let { Tag(it, color = if (r.info.sourceId == "cam") Palette.Warn else Palette.Chip) }
                if ("uk" in r.info.languages) Tag("УКР", color = Palette.UkBlue, textColor = Palette.UkYellow)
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

private fun displaySupports4k(context: Context): Boolean = runCatching {
    val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    val d = dm.getDisplay(Display.DEFAULT_DISPLAY)
    d.supportedModes.maxOf { maxOf(it.physicalWidth, it.physicalHeight) } >= 3200
}.getOrDefault(false)

/** Короткая причина ошибки трекера для строки состояния. */
private fun shortError(message: String): String {
    val m = message.lowercase()
    return when {
        // Сообщения бывают на обоих языках интерфейса
        "через браузер" in m -> tr("нужен вход через браузер (Настройки)", "потрібен вхід через браузер (Налаштування)")
        "cloudflare" in m || "проверку браузера" in m || "перевірку браузера" in m -> tr("проверка Cloudflare", "перевірка Cloudflare")
        "заблок" in m -> tr("заблокирован оператором", "заблоковано оператором")
        "недоступ" in m || "timeout" in m || "timed out" in m || "connect" in m -> tr("сайт недоступен", "сайт недоступний")
        "логин" in m || "логін" in m || "вход" in m || "вхід" in m || "парол" in m -> tr("ошибка входа", "помилка входу")
        else -> tr("ошибка", "помилка")
    }
}
