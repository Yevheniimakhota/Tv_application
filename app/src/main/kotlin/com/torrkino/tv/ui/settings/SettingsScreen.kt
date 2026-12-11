package com.torrkino.tv.ui.settings

import com.torrkino.core.util.Lang
import com.torrkino.core.util.tr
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
import com.torrkino.tv.ui.components.TvSwitch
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
    var showCheck by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val firstFocus = remember { FocusRequester() }
    // Вход через встроенный браузер (сайт включил проверку Cloudflare)
    var browserFor by remember { mutableStateOf<TrackerDefinition?>(null) }
    val browserLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val name = browserFor?.name ?: ""
        message = if (res.resultCode == Activity.RESULT_OK) tr("$name: вход выполнен", "$name: вхід виконано") else tr("$name: вход через браузер не завершён", "$name: вхід через браузер не завершено")
        browserFor = null
        tick++
    }
    fun openBrowser(def: TrackerDefinition) {
        browserFor = def
        runCatching { browserLauncher.launch(BrowserActivity.intent(context, def.id)) }
            .onFailure { message = tr("Не удалось открыть встроенный браузер: ", "Не вдалося відкрити вбудований браузер: ") + it.message }
    }

    LaunchedEffect(Unit) {
        if (!takeFocus) return@LaunchedEffect
        delay(50)
        runCatching { firstFocus.requestFocus() }
    }

    fun applyEngine() {
        tick++
        scope.launch {
            message = tr("Применяем настройки движка…", "Застосовуємо налаштування рушія…")
            message = runCatching { graph.engine.reapplySettings() }
                .fold({ tr("Настройки применены", "Налаштування застосовано") }, { tr("Ошибка: ", "Помилка: ") + it.message })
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

        // ---------------- язык
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle("Язык · Мова")
                HRow {
                    listOf(Lang.RU to "Русский", Lang.UK to "Українська").forEachIndexed { i, (id, label) ->
                        TvChip(
                            label,
                            selected = Lang.code == id,
                            onClick = {
                                if (Lang.code != id) {
                                    prefs.language = id
                                    Lang.code = id
                                    // Все надписи берутся при построении экрана — пересобрать его
                                    (context as? Activity)?.recreate()
                                }
                            },
                            modifier = if (i == 0) Modifier.focusRequester(firstFocus) else Modifier,
                        )
                    }
                }
                Text(
                    tr(
                        "Названия фильмов и описания показываются так, как они написаны на трекерах (по-русски).",
                        "Назви фільмів та описи показуються так, як вони написані на трекерах (російською).",
                    ),
                    color = Palette.TextDim,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        // ---------------- сеть
        item(key = "network") {
            val t = tick
            val secure = remember(t) { prefs.secureDns }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle(tr("Сеть", "Мережа"))
                HRow {
                    TvSwitch(
                        tr("Защищённый DNS", "Захищений DNS"),
                        checked = secure,
                        onClick = {
                            graph.setSecureDns(!secure)
                            tick++
                            message = if (!secure) {
                                tr(
                                    "Защищённый DNS включён. Если Главная не загрузилась — нажмите на ней «Повторить».",
                                    "Захищений DNS увімкнено. Якщо Головна не завантажилася — натисніть на ній «Повторити».",
                                )
                            } else {
                                tr("Защищённый DNS выключен", "Захищений DNS вимкнено")
                            }
                        },
                        onLabel = tr("ВКЛ", "УВІМК"),
                        offLabel = tr("ВЫКЛ", "ВИМК"),
                    )
                    TvButton(tr("Проверка связи", "Перевірка зв'язку"), onClick = { showCheck = true })
                }
                Text(
                    tr(
                        "Если сайты не открываются (например, в Украине мобильные операторы блокируют российские сайты), " +
                            "включите «Защищённый DNS»: адреса сайтов будут узнаваться у Cloudflare или Google по шифрованному " +
                            "каналу, а не у оператора. «Проверка связи» покажет, какие сайты открываются, почему не открываются " +
                            "остальные и поможет ли защищённый DNS. Если сайт заблокирован по адресу, поможет только VPN.",
                        "Якщо сайти не відкриваються (наприклад, в Україні мобільні оператори блокують російські сайти), " +
                            "увімкніть «Захищений DNS»: адреси сайтів визначатимуться через Cloudflare або Google шифрованим " +
                            "каналом, а не через оператора. «Перевірка зв'язку» покаже, які сайти відкриваються, чому не відкриваються " +
                            "інші та чи допоможе захищений DNS. Якщо сайт заблоковано за адресою, допоможе лише VPN.",
                    ),
                    color = Palette.TextDim,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        // ---------------- кеш
        item {
            val t = tick
            val usb = remember(t) { StorageInfo.usbStorages(context).firstOrNull() }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle(tr("Кеш и буфер", "Кеш і буфер"))
                Text(
                    tr(
                        "Кеш — место, куда движок заранее докачивает фильм. На флешке кеш больше, " +
                            "поэтому просмотр идёт ровнее и перемотка быстрее.",
                        "Кеш — місце, куди рушій заздалегідь докачує фільм. На флешці кеш більший, " +
                            "тому перегляд іде рівніше, а перемотування швидше.",
                    ),
                    color = Palette.TextDim,
                )
                HRow {
                    TvChip(
                        tr("Память ТВ", "Пам'ять ТБ"),
                        selected = prefs.cacheLocation == CacheLocation.RAM,
                        onClick = { prefs.cacheLocation = CacheLocation.RAM; applyEngine() },
                    )
                    TvChip(
                        tr("USB-флешка", "USB-флешка"),
                        selected = prefs.cacheLocation == CacheLocation.USB,
                        onClick = { prefs.cacheLocation = CacheLocation.USB; applyEngine() },
                    )
                    Text(
                        if (usb != null) tr("Флешка найдена: свободно ", "Флешку знайдено: вільно ") + formatSize(usb.freeBytes) else tr("Флешка не найдена", "Флешку не знайдено"),
                        color = if (usb != null) Palette.Good else Palette.TextDim,
                    )
                }
                if (prefs.cacheLocation == CacheLocation.USB) {
                    HRow {
                        Text(tr("Размер кеша на флешке:", "Розмір кешу на флешці:"), color = Palette.TextDim)
                        listOf(1, 2, 4, 8).forEach { gb ->
                            TvChip("$gb ГБ", selected = prefs.usbCacheGb == gb, onClick = { prefs.usbCacheGb = gb; applyEngine() })
                        }
                    }
                }
                HRow {
                    Text(tr("Буфер перед стартом:", "Буфер перед стартом:"), color = Palette.TextDim)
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
            val detected = remember { if (Device.looksLikeTv(context)) tr("телевизор", "телевізор") else tr("телефон", "телефон") }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle(tr("Экран", "Екран"))
                HRow {
                    Text(tr("Вид интерфейса:", "Вигляд інтерфейсу:"), color = Palette.TextDim)
                    listOf(
                        Device.MODE_AUTO to tr("Автоматически ($detected)", "Автоматично ($detected)"),
                        Device.MODE_TV to tr("Телевизор", "Телевізор"),
                        Device.MODE_PHONE to tr("Телефон", "Телефон"),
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
                    tr(
                        "Телевизор — крупно, управление пультом, всегда горизонтально. Телефон — компактно, для пальцев, " +
                            "экран поворачивается вслед за телефоном; видео всегда горизонтально.",
                        "Телевізор — великим, керування пультом, завжди горизонтально. Телефон — компактно, для пальців, " +
                            "екран повертається разом із телефоном; відео завжди горизонтально.",
                    ),
                    color = Palette.TextDim,
                    style = MaterialTheme.typography.bodyMedium,
                )
                HRow {
                    Text(tr("Видео в плеере:", "Відео в плеєрі:"), color = Palette.TextDim)
                    VideoScale.entries.forEach { v ->
                        TvChip(v.label, selected = scale == v, onClick = { prefs.videoScale = v.id; tick++ })
                    }
                }
                Text(
                    "${scale.label}: ${scale.hint}. " + tr(
                        "Во время просмотра режим меняется кнопкой «⛶ Экран» на панели плеера " +
                            "(с пульта — «вверх» с кнопок панели), на телефоне — ещё и щипком двумя пальцами.",
                        "Під час перегляду режим змінюється кнопкою «⛶ Екран» на панелі плеєра " +
                            "(з пульта — «вгору» з кнопок панелі), на телефоні — ще й щипком двома пальцями.",
                    ),
                    color = Palette.TextDim,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        // ---------------- трекеры
        item { SectionTitle(tr("Трекеры", "Трекери")) }
        configs.trackers.trackers.forEach { def ->
            item(key = "tracker_${def.id}") {
                val t = tick
                val enabled = remember(t) { prefs.isTrackerEnabled(def.id, def.enabled) }
                val creds = remember(t) { prefs.credentials(def.id) }
                val loggedIn = remember(t) { graph.trackerClients().firstOrNull { it.def.id == def.id }?.hasSession() == true }
                HRow {
                    Text(def.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(150.dp))
                    TvChip(
                        if (enabled) tr("Включён", "Увімкнено") else tr("Выключен", "Вимкнено"),
                        selected = enabled,
                        onClick = { prefs.setTrackerEnabled(def.id, !enabled); tick++ },
                    )
                    if (def.login != null) {
                        TvButton(if (creds == null) tr("Войти…", "Увійти…") else tr("Аккаунт: ", "Акаунт: ") + creds.username, onClick = { loginFor = def })
                        TvButton(tr("Через браузер", "Через браузер"), onClick = { openBrowser(def) })
                    }
                    Text(
                        when {
                            def.login == null -> def.displayNote ?: tr("вход не нужен", "вхід не потрібен")
                            loggedIn -> tr("вход выполнен", "вхід виконано")
                            creds != null -> tr("логин сохранён, вход при поиске", "логін збережено, вхід під час пошуку")
                            def.requiresLogin -> tr("нужен вход для поиска", "потрібен вхід для пошуку")
                            else -> tr("вход не обязателен; если раздача не открывается — войдите", "вхід не обов'язковий; якщо роздача не відкривається — увійдіть")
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
                SectionTitle(tr("История просмотров", "Історія переглядів"))
                Text(
                    tr(
                        "По истории работают «Продолжить просмотр» и рекомендации во вкладке «Для вас». " +
                            "Хранится только на этом устройстве. Сейчас в истории: ${history.size}.",
                        "За історією працюють «Продовжити перегляд» і рекомендації на вкладці «Для вас». " +
                            "Зберігається лише на цьому пристрої. Зараз в історії: ${history.size}.",
                    ),
                    color = Palette.TextDim,
                )
                HRow {
                    TvButton(tr("Очистить историю", "Очистити історію"), enabled = history.isNotEmpty(), onClick = {
                        graph.history.clear()
                        message = tr("История просмотров очищена", "Історію переглядів очищено")
                    })
                }
            }
        }

        // ---------------- обновления
        item {
            Column {
                SectionTitle(tr("Обновление приложения", "Оновлення застосунку"))
                UpdatePanel(updateVm, showCheckButton = true)
            }
        }

        // ---------------- движок и конфиги
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionTitle(tr("Движок и правила трекеров", "Рушій і правила трекерів"))
                Text(
                    when (val s = engineState) {
                        is EngineState.Running -> tr("Движок TorrServer работает (${s.version})", "Рушій TorrServer працює (${s.version})")
                        EngineState.Starting -> tr("Движок запускается…", "Рушій запускається…")
                        EngineState.Stopped -> tr("Движок остановлен (запустится при поиске/просмотре)", "Рушій зупинено (запуститься під час пошуку/перегляду)")
                        is EngineState.Failed -> tr("Ошибка движка: ", "Помилка рушія: ") + s.message
                    },
                    color = if (engineState is EngineState.Failed) Palette.Bad else Palette.Text,
                )
                Text(
                    tr(
                        "Правила трекеров: версия ${configs.trackers.version}, словари раздач: версия ${configs.tags.version}, " +
                            "витрина: версия ${configs.catalog.version}",
                        "Правила трекерів: версія ${configs.trackers.version}, словники роздач: версія ${configs.tags.version}, " +
                            "вітрина: версія ${configs.catalog.version}",
                    ),
                    color = Palette.TextDim,
                )
                HRow {
                    TvButton(tr("Перезапустить движок", "Перезапустити рушій"), onClick = {
                        scope.launch {
                            message = tr("Перезапуск движка…", "Перезапуск рушія…")
                            message = runCatching { graph.engine.restart() }
                                .fold({ tr("Движок перезапущен", "Рушій перезапущено") }, { tr("Ошибка: ", "Помилка: ") + it.message })
                        }
                    })
                    TvButton(tr("Обновить правила трекеров", "Оновити правила трекерів"), onClick = {
                        scope.launch {
                            message = tr("Проверяем правила на GitHub…", "Перевіряємо правила на GitHub…")
                            message = runCatching { graph.configs.refresh() }.fold(
                                { if (it) tr("Правила обновлены", "Правила оновлено") else tr("Новых правил нет", "Нових правил немає") },
                                { tr("Ошибка: ", "Помилка: ") + it.message },
                            )
                        }
                    })
                }
            }
        }

        item {
            Text(
                tr(
                    "ТоррКино — программа для личного использования: поиск по трекерам и просмотр через торрент-движок TorrServer. " +
                        "За содержание того, что вы смотрите, отвечаете вы.",
                    "ТоррКино — програма для особистого використання: пошук по трекерах і перегляд через торент-рушій TorrServer. " +
                        "За зміст того, що ви дивитеся, відповідаєте ви.",
                ),
                color = Palette.TextDim,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 18.dp, bottom = 30.dp),
            )
        }
    }

    if (showCheck) ConnectionCheckDialog(onDismiss = { showCheck = false; tick++ })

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
            Text(tr("Вход: ", "Вхід: ") + def.name, style = MaterialTheme.typography.titleLarge)
            Text(
                tr(
                    "Логин и пароль хранятся только на этом устройстве. Если сайт включил проверку браузера " +
                        "(Cloudflare), нажмите «Через браузер»: откроется сайт, логин и пароль подставятся сами.",
                    "Логін і пароль зберігаються лише на цьому пристрої. Якщо сайт увімкнув перевірку браузера " +
                        "(Cloudflare), натисніть «Через браузер»: відкриється сайт, логін і пароль підставляться самі.",
                ),
                color = Palette.TextDim,
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                value = user,
                onValueChange = { user = it },
                label = { Text(tr("Логин", "Логін")) },
                singleLine = true,
                colors = fieldColors,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
            OutlinedTextField(
                value = pass,
                onValueChange = { pass = it },
                label = { Text(tr("Пароль", "Пароль")) },
                singleLine = true,
                colors = fieldColors,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
            status?.let { Text(it, color = if (it.startsWith("✓")) Palette.Good else Palette.Warn) }
            HRow {
                TvButton(if (busy) tr("Входим…", "Входимо…") else tr("Войти", "Увійти"), enabled = !busy && user.isNotBlank() && pass.isNotEmpty(), primary = true, onClick = {
                    val client = graph.trackerClients().firstOrNull { it.def.id == def.id } ?: return@TvButton
                    busy = true
                    status = null
                    scope.launch {
                        val creds = Credentials(user.trim(), pass)
                        val r = runCatching { client.login(creds) }.getOrElse { LoginResult.Failure(it.message ?: tr("ошибка", "помилка")) }
                        busy = false
                        status = when {
                            r == LoginResult.Success -> {
                                graph.prefs.setCredentials(def.id, creds)
                                tr("✓ Вход выполнен", "✓ Вхід виконано")
                            }
                            r is LoginResult.Failure && r.needsBrowser -> {
                                // Логин и пароль сохраняем: браузер подставит их в форму сам
                                graph.prefs.setCredentials(def.id, creds)
                                tr("Сайт просит проверку браузера — открываем встроенный браузер…", "Сайт просить перевірку браузера — відкриваємо вбудований браузер…")
                            }
                            r is LoginResult.Failure -> tr("Не удалось войти: ", "Не вдалося увійти: ") + r.message
                            else -> null
                        }
                        if (r is LoginResult.Failure && r.needsBrowser) {
                            delay(1200)
                            onBrowser()
                        }
                    }
                })
                TvButton(tr("Через браузер", "Через браузер"), onClick = {
                    if (user.isNotBlank() && pass.isNotEmpty()) graph.prefs.setCredentials(def.id, Credentials(user.trim(), pass))
                    onBrowser()
                })
                if (initial != null) TvButton(tr("Выйти", "Вийти"), onClick = onLogout)
                TvButton(tr("Закрыть", "Закрити"), onClick = onDismiss)
            }
        }
    }
}
