package com.torrkino.tv.ui.settings

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.torrkino.core.net.CheckTarget
import com.torrkino.core.net.CheckVerdict
import com.torrkino.core.net.NetConfig
import com.torrkino.core.net.Probe
import com.torrkino.core.net.ProviderCheck
import com.torrkino.core.net.TargetCheck
import com.torrkino.core.util.tr
import com.torrkino.tv.AppGraph
import com.torrkino.tv.BuildConfig
import com.torrkino.tv.graph
import com.torrkino.tv.ui.components.HRow
import com.torrkino.tv.ui.components.TvButton
import com.torrkino.tv.ui.components.TvFocusable
import com.torrkino.tv.ui.components.TvSwitch
import com.torrkino.tv.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Что проверяет «Проверка связи»: интернет, GitHub (правила и обновления), все трекеры со всеми
 * зеркалами (сайт каталога — первым), сайты постеров и Wikidata. Вызывать не в главном потоке:
 * адреса постеров берутся из кэша на диске.
 */
fun AppGraph.connectionTargets(): List<CheckTarget> {
    val cfg = configs.configs.value
    val main = tr("Основное", "Основне")
    val trackers = tr("Трекеры", "Трекери")
    val posters = tr("Постеры", "Постери")
    val other = tr("Прочее", "Інше")
    val list = ArrayList<CheckTarget>()
    list += CheckTarget(
        "internet", main, tr("Интернет", "Інтернет"),
        listOf("https://connectivitycheck.gstatic.com/generate_204"),
        purpose = tr("есть ли вообще интернет", "чи є взагалі інтернет"),
    )
    list += CheckTarget(
        "github", main, "GitHub",
        listOf("https://raw.githubusercontent.com/${BuildConfig.UPDATE_REPO}/main/config/trackers.json"),
        purpose = tr("правила трекеров и обновления приложения", "правила трекерів і оновлення застосунку"),
    )
    val defs = cfg.trackers.trackers.sortedByDescending { it.id == cfg.catalog.tracker }
    for (def in defs) {
        val enabled = prefs.isTrackerEnabled(def.id, def.enabled)
        val purpose = buildString {
            append(
                if (def.id == cfg.catalog.tracker) tr("Главная, Новые фильмы, Категории и поиск", "Головна, Нові фільми, Категорії та пошук")
                else tr("поиск", "пошук"),
            )
            if (!enabled) append(tr(" · выключен", " · вимкнено"))
        }
        list += CheckTarget("tracker_${def.id}", trackers, def.name, def.mirrors.map { it.trimEnd('/') + "/" }, purpose = purpose)
    }
    for ((host, url) in catalog.posterSamples(5)) {
        list += CheckTarget("poster_$host", posters, host, listOf(url), purpose = tr("картинки фильмов", "картинки фільмів"))
    }
    list += CheckTarget(
        "wikidata", other, "Wikidata",
        listOf("https://query.wikidata.org/", "https://www.wikidata.org/"),
        purpose = tr("даты выхода и подсказки названий", "дати виходу та підказки назв"),
    )
    return list
}

private const val LOG_TAG = "TorrKinoNet"

/** «Проверка связи»: какие сайты открываются, какие нет и почему; поможет ли «Защищённый DNS». */
@Composable
fun ConnectionCheckDialog(onDismiss: () -> Unit) {
    val graph = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    var results by remember { mutableStateOf<List<TargetCheck>>(emptyList()) }
    var providers by remember { mutableStateOf<List<ProviderCheck>?>(null) }
    var total by remember { mutableIntStateOf(0) }
    var running by remember { mutableStateOf(false) }
    var secure by remember { mutableStateOf(NetConfig.secureDns) }
    var job by remember { mutableStateOf<Job?>(null) }
    val firstFocus = remember { FocusRequester() }

    fun start() {
        job?.cancel()
        job = scope.launch {
            running = true
            results = emptyList()
            providers = null
            val targets = withContext(Dispatchers.IO) { graph.connectionTargets() }
            total = targets.size
            val order = targets.withIndex().associate { it.value.id to it.index }
            val dns = async(Dispatchers.IO) { graph.secureDns.checkProviders() }
            graph.connectionChecker.check(targets) { r ->
                results = (results + r).sortedBy { order[it.target.id] ?: Int.MAX_VALUE }
            }
            providers = dns.await()
            running = false
            // Итог — в журнал (по нему проверяется работа на эмуляторе)
            providers?.forEach { Log.i(LOG_TAG, "doh ${it.provider.name}: ${if (it.ok) "ok ${it.ms} ms" else it.problem}") }
            results.forEach { r ->
                Log.i(LOG_TAG, "${r.target.name}: ${r.verdict} " + r.urls.joinToString { "${it.host} system=${it.system.problem ?: "ok"} secure=${it.secure?.problem ?: "ok"}" })
            }
        }
    }

    LaunchedEffect(Unit) {
        start()
        delay(150)
        runCatching { firstFocus.requestFocus() }
    }
    DisposableEffect(Unit) { onDispose { job?.cancel() } }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .widthIn(max = 900.dp)
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.92f)
                .background(Palette.Surface, RoundedCornerShape(16.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(tr("Проверка связи", "Перевірка зв'язку"), style = MaterialTheme.typography.titleLarge)
            HRow {
                TvButton(
                    tr("Закрыть", "Закрити"),
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(firstFocus),
                )
                TvButton(tr("Проверить снова", "Перевірити знову"), enabled = !running, onClick = { start() })
                TvSwitch(
                    tr("Защищённый DNS", "Захищений DNS"),
                    checked = secure,
                    onClick = {
                        graph.setSecureDns(!secure)
                        secure = !secure
                        start()
                    },
                    onLabel = tr("ВКЛ", "УВІМК"),
                    offLabel = tr("ВЫКЛ", "ВИМК"),
                )
            }
            Summary(results, total, running, secure, providers)
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(4.dp),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                itemsIndexed(results, key = { _, r -> r.target.id }) { i, r ->
                    if (i == 0 || results[i - 1].target.group != r.target.group) {
                        Text(
                            r.target.group,
                            style = MaterialTheme.typography.titleSmall,
                            color = Palette.TextDim,
                            modifier = Modifier.padding(top = if (i == 0) 0.dp else 8.dp, bottom = 2.dp),
                        )
                    }
                    ResultRow(r)
                }
            }
        }
    }
}

@Composable
private fun Summary(results: List<TargetCheck>, total: Int, running: Boolean, secure: Boolean, providers: List<ProviderCheck>?) {
    val ok = results.count { it.ok }
    val needDns = results.count { it.verdict == CheckVerdict.NEEDS_SECURE_DNS }
    val blocked = results.count { it.verdict == CheckVerdict.BLOCKED }
    val down = results.count { it.verdict == CheckVerdict.DOWN }
    val internet = results.firstOrNull { it.target.id == "internet" }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (running) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(color = Palette.Accent, strokeWidth = 3.dp, modifier = Modifier.size(22.dp))
                Text(tr("Проверяем сайты: ${results.size} из $total…", "Перевіряємо сайти: ${results.size} з $total…"))
            }
        }
        val (text, color) = when {
            running && results.isEmpty() -> null to Palette.Text
            internet != null && !internet.ok && ok == 0 ->
                tr(
                    "Интернета нет: не открылся ни один сайт. Проверьте Wi-Fi или мобильный интернет.",
                    "Інтернету немає: не відкрився жоден сайт. Перевірте Wi-Fi або мобільний інтернет.",
                ) to Palette.Bad
            needDns > 0 && !secure ->
                tr(
                    "Ваш оператор блокирует сайты ($needDns) через DNS. Включите «Защищённый DNS» (кнопка выше) — они откроются.",
                    "Ваш оператор блокує сайти ($needDns) через DNS. Увімкніть «Захищений DNS» (кнопка вище) — вони відкриються.",
                ) to Palette.Warn
            blocked > 0 ->
                tr(
                    "Часть сайтов ($blocked) заблокирована оператором так, что защищённый DNS не помогает: они откроются только через VPN. Остальное работает.",
                    "Частину сайтів ($blocked) заблоковано оператором так, що захищений DNS не допомагає: вони відкриються лише через VPN. Решта працює.",
                ) to Palette.Warn
            !running && down > 0 ->
                tr(
                    "Работают $ok из ${results.size}. Не открываются: $down (возможно, сайт временно не работает).",
                    "Працюють $ok з ${results.size}. Не відкриваються: $down (можливо, сайт тимчасово не працює).",
                ) to Palette.Warn
            !running -> tr("Всё работает: $ok из ${results.size}.", "Усе працює: $ok з ${results.size}.") to Palette.Good
            else -> null to Palette.Text
        }
        text?.let { Text(it, color = color, style = MaterialTheme.typography.titleSmall) }
        providers?.let { list ->
            Text(
                tr("Защищённый DNS: ", "Захищений DNS: ") +
                    (if (secure) tr("включён", "увімкнено") else tr("выключен", "вимкнено")) + " · " +
                    list.joinToString(" · ") { p ->
                        p.provider.name + " " + if (p.ok) "✅ ${p.ms} " + tr("мс", "мс") else "❌ " + (p.problem?.label ?: "")
                    },
                color = Palette.TextDim,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ResultRow(r: TargetCheck) {
    val (icon, color) = when (r.verdict) {
        CheckVerdict.OK, CheckVerdict.OK_WITH_SECURE_DNS -> "✅" to Palette.Good
        CheckVerdict.NEEDS_SECURE_DNS -> "⚠️" to Palette.Warn
        CheckVerdict.BLOCKED, CheckVerdict.DOWN -> "❌" to Palette.Bad
    }
    // Строка фокусируемая: так список листается пультом
    TvFocusable(
        onClick = {},
        modifier = Modifier.fillMaxWidth(),
        color = Color.Transparent,
        focusScale = 1f,
        padding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) { _ ->
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                "$icon  ${r.target.name} — ${r.summary}",
                color = if (r.ok) Palette.Text else color,
                style = MaterialTheme.typography.bodyLarge,
            )
            r.target.purpose?.let { Text(it, color = Palette.TextDim, style = MaterialTheme.typography.bodySmall) }
            // Подробности по адресам: что ответил сайт через обычный DNS и через защищённый
            for (u in r.urls) {
                Text(
                    "${u.label}: " + tr("обычный DNS — ", "звичайний DNS — ") + probeText(u.system) +
                        (u.secure?.let { tr(" · защищённый — ", " · захищений — ") + probeText(it) } ?: ""),
                    color = Palette.TextDim,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

private fun probeText(p: Probe): String = (if (p.ok) "✓ " else "✗ ") + p.label
