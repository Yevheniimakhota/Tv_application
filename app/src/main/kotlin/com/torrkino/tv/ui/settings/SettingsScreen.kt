package com.torrkino.tv.ui.settings

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.torrkino.core.config.TrackerDefinition
import com.torrkino.core.search.Credentials
import com.torrkino.core.search.LoginResult
import com.torrkino.core.util.formatSize
import com.torrkino.tv.data.BufferLevel
import com.torrkino.tv.data.CacheLocation
import com.torrkino.tv.engine.EngineState
import com.torrkino.tv.engine.StorageInfo
import com.torrkino.tv.graph
import com.torrkino.tv.player.VideoScale
import com.torrkino.tv.ui.Device
import com.torrkino.tv.ui.components.LocalUi
import com.torrkino.tv.ui.components.HRow
import com.torrkino.tv.ui.components.SectionTitle
import com.torrkino.tv.ui.components.TvButton
import com.torrkino.tv.ui.components.TvChip
import com.torrkino.tv.ui.theme.Palette
import com.torrkino.tv.web.BrowserActivity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(updateVm: UpdateViewModel, takeFocus: Boolean = false) {
    val context = LocalContext.current
    val graph = context.graph
    val prefs = graph.prefs
    val scope = rememberCoroutineScope()
    // Счётчик для перерисовки после изменения настроек (они хранятся в SharedPreferences)
    var tick by remember { mutableIntStateOf(0) }
    val engineState by graph.engine.state.collectAsStateWithLifecycle()
    val engineWarning by graph.engine.warning.collectAsStateWithLifecycle()
    val configs by graph.configs.configs.collectAsStateWithLifecycle()
    var loginFor by remember { mutableStateOf<TrackerDefinition?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val firstFocus = remember { FocusRequester() }
    // Вход через встроенный браузер (сайт включил проверку Cloudflare)
    var browserFor by remember { mutableStateOf<TrackerDefinition?>(null) }
    val browserLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val name = browserFor?.name ?: ""
        message = if (res.resultCode == Activity.RESULT_OK) "$name: вход выполнен" else "$name: вход через браузер не завершён"
        browserFor = null
        tick++
    }
    fun openBrowser(def: TrackerDefinition) {
        browserFor = def
        runCatching { browserLauncher.launch(BrowserActivity.intent(context, def.id)) }
            .onFailure { message = "Не удалось открыть встроенный браузер: ${it.message}" }
    }

    LaunchedEffect(Unit) {
        if (!takeFocus) return@LaunchedEffect
        delay(50)
        runCatching { firstFocus.requestFocus() }
    }

    fun applyEngine() {
        tick++
        scope.launch {
            message = "Применяем настройки движка…"
            message = runCatching { graph.engine.reapplySettings() }
                .fold({ "Настройки применены" }, { "Ошибка: ${it.message}" })
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = LocalUi.current.edge(40.dp), vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(6.dp),
    ) {
        message?.let { m ->
            item { Text(m, color = Palette.Warn) }
        }

        // ---------------- кеш
        item {
            val t = tick
            val usb = remember(t) { StorageInfo.usbStorages(context).firstOrNull() }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle("Кеш и буфер")
                Text(
                    "Кеш — место, куда движок заранее докачивает фильм. На флешке кеш больше, " +
                        "поэтому просмотр идёт ровнее и перемотка быстрее.",
                    color = Palette.TextDim,
                )
                HRow {
                    TvChip(
                        "Память ТВ",
                        selected = prefs.cacheLocation == CacheLocation.RAM,
                        onClick = { prefs.cacheLocation = CacheLocation.RAM; applyEngine() },
                        modifier = Modifier.focusRequester(firstFocus),
                    )
                    TvChip(
                        "USB-флешка",
                        selected = prefs.cacheLocation == CacheLocation.USB,
                        onClick = { prefs.cacheLocation = CacheLocation.USB; applyEngine() },
                    )
                    Text(
                        if (usb != null) "Флешка найдена: свободно ${formatSize(usb.freeBytes)}" else "Флешка не найдена",
                        color = if (usb != null) Palette.Good else Palette.TextDim,
                    )
                }
                if (prefs.cacheLocation == CacheLocation.USB) {
                    HRow {
                        Text("Размер кеша на флешке:", color = Palette.TextDim)
                        listOf(1, 2, 4, 8).forEach { gb ->
                            TvChip("$gb ГБ", selected = prefs.usbCacheGb == gb, onClick = { prefs.usbCacheGb = gb; applyEngine() })
                        }
                    }
                }
                HRow {
                    Text("Буфер перед стартом:", color = Palette.TextDim)
                    BufferLevel.entries.forEach { level ->
                        TvChip(level.label, selected = prefs.bufferLevel == level, onClick = { prefs.bufferLevel = level; applyEngine() })
                    }
                }
                engineWarning?.let { Text("⚠ $it", color = Palette.Warn) }
            }
        }

        // ---------------- экран
        item {
            val t = tick
            val mode = remember(t) { prefs.uiMode }
            val scale = remember(t) { VideoScale.of(prefs.videoScale) }
            val detected = remember { if (Device.looksLikeTv(context)) "телевизор" else "телефон" }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle("Экран")
                HRow {
                    Text("Вид интерфейса:", color = Palette.TextDim)
                    listOf(
                        Device.MODE_AUTO to "Автоматически ($detected)",
                        Device.MODE_TV to "Телевизор",
                        Device.MODE_PHONE to "Телефон",
                    ).forEach { (id, label) ->
                        TvChip(label, selected = mode == id, onClick = {
                            if (mode != id) {
                                prefs.uiMode = id
                                tick++
                                // Шрифты, отступы и поворот экрана выбираются при запуске окна
                                (context as? Activity)?.recreate()
                            }
                        })
                    }
                }
                Text(
                    "Телевизор — крупно, управление пультом, всегда горизонтально. Телефон — компактно, для пальцев, " +
                        "экран поворачивается вслед за телефоном; видео всегда горизонтально.",
                    color = Palette.TextDim,
                    style = MaterialTheme.typography.bodyMedium,
                )
                HRow {
                    Text("Видео в плеере:", color = Palette.TextDim)
                    VideoScale.entries.forEach { v ->
                        TvChip(v.label, selected = scale == v, onClick = { prefs.videoScale = v.id; tick++ })
                    }
                }
                Text(
                    "${scale.label}: ${scale.hint}. Во время просмотра режим меняется кнопкой «⛶ Экран» на панели плеера " +
                        "(с пульта — «вверх» с кнопок панели), на телефоне — ещё и щипком двумя пальцами.",
                    color = Palette.TextDim,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        // ---------------- трекеры
        item { SectionTitle("Трекеры") }
        configs.trackers.trackers.forEach { def ->
            item(key = "tracker_${def.id}") {
                val t = tick
                val enabled = remember(t) { prefs.isTrackerEnabled(def.id, def.enabled) }
                val creds = remember(t) { prefs.credentials(def.id) }
                val loggedIn = remember(t) { graph.trackerClients().firstOrNull { it.def.id == def.id }?.hasSession() == true }
                HRow {
                    Text(def.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(150.dp))
                    TvChip(
                        if (enabled) "Включён" else "Выключен",
                        selected = enabled,
                        onClick = { prefs.setTrackerEnabled(def.id, !enabled); tick++ },
                    )
                    if (def.login != null) {
                        TvButton(if (creds == null) "Войти…" else "Аккаунт: ${creds.username}", onClick = { loginFor = def })
                        TvButton("Через браузер", onClick = { openBrowser(def) })
                    }
                    Text(
                        when {
                            def.login == null -> def.note ?: "вход не нужен"
                            loggedIn -> "вход выполнен"
                            creds != null -> "логин сохранён, вход при поиске"
                            def.requiresLogin -> "нужен вход для поиска"
                            else -> "вход не обязателен; если раздача не открывается — войдите"
                        },
                        color = if (loggedIn || def.login == null) Palette.Good else Palette.TextDim,
                        maxLines = 2,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // ---------------- история
        item {
            val history by graph.history.entries.collectAsStateWithLifecycle()
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle("История просмотров")
                Text(
                    "По истории работают «Продолжить просмотр» и рекомендации во вкладке «Для вас». " +
                        "Хранится только на этом телевизоре. Сейчас в истории: ${history.size}.",
                    color = Palette.TextDim,
                )
                HRow {
                    TvButton("Очистить историю", enabled = history.isNotEmpty(), onClick = {
                        graph.history.clear()
                        message = "История просмотров очищена"
                    })
                }
            }
        }

        // ---------------- обновления
        item {
            Column {
                SectionTitle("Обновление приложения")
                UpdatePanel(updateVm, showCheckButton = true)
            }
        }

        // ---------------- движок и конфиги
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle("Движок и правила трекеров")
                Text(
                    when (val s = engineState) {
                        is EngineState.Running -> "Движок TorrServer работает (${s.version})"
                        EngineState.Starting -> "Движок запускается…"
                        EngineState.Stopped -> "Движок остановлен (запустится при поиске/просмотре)"
                        is EngineState.Failed -> "Ошибка движка: ${s.message}"
                    },
                    color = if (engineState is EngineState.Failed) Palette.Bad else Palette.Text,
                )
                Text(
                    "Правила трекеров: версия ${configs.trackers.version}, словари раздач: версия ${configs.tags.version}, " +
                        "витрина: версия ${configs.catalog.version}",
                    color = Palette.TextDim,
                )
                HRow {
                    TvButton("Перезапустить движок", onClick = {
                        scope.launch {
                            message = "Перезапуск движка…"
                            message = runCatching { graph.engine.restart() }.fold({ "Движок перезапущен" }, { "Ошибка: ${it.message}" })
                        }
                    })
                    TvButton("Обновить правила трекеров", onClick = {
                        scope.launch {
                            message = "Проверяем правила на GitHub…"
                            message = runCatching { graph.configs.refresh() }
                                .fold({ if (it) "Правила обновлены" else "Новых правил нет" }, { "Ошибка: ${it.message}" })
                        }
                    })
                }
            }
        }

        item {
            Text(
                "ТоррКино — программа для личного использования: поиск по трекерам и просмотр через торрент-движок TorrServer. " +
                    "За содержание того, что вы смотрите, отвечаете вы.",
                color = Palette.TextDim,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 18.dp, bottom = 30.dp),
            )
        }
    }

    loginFor?.let { def ->
        LoginDialog(
            def = def,
            initial = prefs.credentials(def.id),
            onDismiss = { loginFor = null; tick++ },
            onBrowser = {
                loginFor = null
                openBrowser(def)
            },
            onLogout = {
                prefs.setCredentials(def.id, null)
                graph.trackerClients().firstOrNull { it.def.id == def.id }?.logout()
                loginFor = null
                tick++
            },
        )
    }
}

@Composable
private fun LoginDialog(
    def: TrackerDefinition,
    initial: Credentials?,
    onDismiss: () -> Unit,
    onLogout: () -> Unit,
    /** Открыть встроенный браузер: сайт требует проверку, обычный вход не проходит. */
    onBrowser: () -> Unit,
) {
    val graph = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    var user by remember { mutableStateOf(initial?.username ?: "") }
    var pass by remember { mutableStateOf(initial?.password ?: "") }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(100)
        runCatching { focus.requestFocus() }
    }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Color.White,
        unfocusedBorderColor = Palette.TextDim,
        focusedTextColor = Palette.Text,
        unfocusedTextColor = Palette.Text,
        focusedLabelColor = Palette.Text,
        unfocusedLabelColor = Palette.TextDim,
    )
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .width(680.dp)
                .background(Palette.Surface, RoundedCornerShape(16.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Вход: ${def.name}", style = MaterialTheme.typography.titleLarge)
            Text(
                "Логин и пароль хранятся только на этом устройстве. Если сайт включил проверку браузера " +
                    "(Cloudflare), нажмите «Через браузер»: откроется сайт, логин и пароль подставятся сами.",
                color = Palette.TextDim,
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                value = user,
                onValueChange = { user = it },
                label = { Text("Логин") },
                singleLine = true,
                colors = fieldColors,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
            OutlinedTextField(
                value = pass,
                onValueChange = { pass = it },
                label = { Text("Пароль") },
                singleLine = true,
                colors = fieldColors,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
            status?.let { Text(it, color = if (it.startsWith("✓")) Palette.Good else Palette.Warn) }
            HRow {
                TvButton(if (busy) "Входим…" else "Войти", enabled = !busy && user.isNotBlank() && pass.isNotEmpty(), primary = true, onClick = {
                    val client = graph.trackerClients().firstOrNull { it.def.id == def.id } ?: return@TvButton
                    busy = true
                    status = null
                    scope.launch {
                        val creds = Credentials(user.trim(), pass)
                        val r = runCatching { client.login(creds) }.getOrElse { LoginResult.Failure(it.message ?: "ошибка") }
                        busy = false
                        status = when {
                            r == LoginResult.Success -> {
                                graph.prefs.setCredentials(def.id, creds)
                                "✓ Вход выполнен"
                            }
                            r is LoginResult.Failure && r.needsBrowser -> {
                                // Логин и пароль сохраняем: браузер подставит их в форму сам
                                graph.prefs.setCredentials(def.id, creds)
                                "Сайт просит проверку браузера — открываем встроенный браузер…"
                            }
                            r is LoginResult.Failure -> "Не удалось войти: ${r.message}"
                            else -> null
                        }
                        if (r is LoginResult.Failure && r.needsBrowser) {
                            delay(1200)
                            onBrowser()
                        }
                    }
                })
                TvButton("Через браузер", onClick = {
                    if (user.isNotBlank() && pass.isNotEmpty()) graph.prefs.setCredentials(def.id, Credentials(user.trim(), pass))
                    onBrowser()
                })
                if (initial != null) TvButton("Выйти", onClick = onLogout)
                TvButton("Закрыть", onClick = onDismiss)
            }
        }
    }
}
