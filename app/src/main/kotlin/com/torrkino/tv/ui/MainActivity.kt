package com.torrkino.tv.ui

import com.torrkino.core.util.Lang
import com.torrkino.core.util.tr
import android.content.Context
import android.content.pm.PackageManager
import com.torrkino.tv.applyAppLanguage
import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.torrkino.core.catalog.CatalogItem
import com.torrkino.core.search.PlaySource
import com.torrkino.core.search.TorrentResult
import com.torrkino.core.torrserver.TorrentFile
import com.torrkino.tv.AppGraph
import com.torrkino.tv.BuildConfig
import com.torrkino.tv.data.CardInfo
import com.torrkino.tv.data.WatchEntry
import com.torrkino.tv.engine.OpenedTorrent
import com.torrkino.tv.graph
import com.torrkino.tv.player.LivePlayerActivity
import com.torrkino.tv.player.PlayerActivity
import com.torrkino.tv.ui.components.FocusEntry
import com.torrkino.tv.ui.components.HRow
import com.torrkino.tv.ui.components.LocalUi
import com.torrkino.tv.ui.components.tvDensity
import com.torrkino.tv.ui.components.TvPivotSpec
import com.torrkino.tv.ui.components.TvFocusable
import com.torrkino.tv.ui.components.UiLayout
import com.torrkino.tv.ui.details.DetailsScreen
import com.torrkino.tv.ui.home.CatalogViewModel
import com.torrkino.tv.ui.home.CategoriesScreen
import com.torrkino.tv.ui.home.ForYouScreen
import com.torrkino.tv.ui.home.HomeScreen
import com.torrkino.tv.ui.home.toCardInfo
import com.torrkino.tv.ui.search.SearchScreen
import com.torrkino.tv.ui.search.SearchViewModel
import com.torrkino.tv.ui.settings.SettingsScreen
import com.torrkino.tv.ui.settings.UpdatePromptDialog
import com.torrkino.tv.ui.settings.UpdateViewModel
import com.torrkino.tv.ui.theme.Palette
import com.torrkino.tv.ui.theme.TorrKinoTheme
import com.torrkino.tv.ui.torrent.TorrentScreen
import com.torrkino.tv.ui.tv.TvScreen
import com.torrkino.tv.ui.tv.TvViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class Tab(private val ru: String, private val uk: String) {
    HOME("Главная", "Головна"),
    CATEGORIES("Категории", "Категорії"),
    FOR_YOU("Для вас", "Для вас"),
    TV("ТВ", "ТБ"),
    SEARCH("Поиск", "Пошук"),
    SETTINGS("Настройки", "Налаштування"),
    ;

    val title: String get() = tr(ru, uk)
}

/** Экраны поверх вкладок. «Назад» закрывает верхний. */
private sealed interface Screen {
    data class Details(val item: CatalogItem) : Screen
    data class Torrent(val result: TorrentResult, val card: CardInfo?) : Screen
    data class Resume(val entry: WatchEntry) : Screen
}

class MainActivity : ComponentActivity() {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val handled = super.dispatchKeyEvent(event)
        // Отладочная сборка: нажатия пульта и обработаны ли они (для проверки на эмуляторе)
        if (BuildConfig.DEBUG && event.action == KeyEvent.ACTION_DOWN) {
            Log.d("TorrKinoKey", "${KeyEvent.keyCodeToString(event.keyCode)} handled=$handled")
        }
        return handled
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        applyAppLanguage()
    }

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Отладочная сборка: вид интерфейса задаётся при запуске (проверка вида «телефон» на эмуляторе)
        if (BuildConfig.DEBUG) intent.getStringExtra("debug_ui_mode")?.let { graph.prefs.uiMode = it }
        // Отладочная сборка: язык интерфейса при запуске (снимки на украинском на эмуляторе)
        if (BuildConfig.DEBUG) intent.getStringExtra("debug_lang")?.let { graph.prefs.language = it; Lang.code = it }
        val tv = Device.isTv(this)
        Device.applyOrientation(this, video = false)
        // Телефон: экранная клавиатура сдвигает интерфейс, а не закрывает результаты поиска
        if (!tv) window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        setContent {
            val conf = LocalConfiguration.current
            val width = conf.screenWidthDp
            val ui = remember(tv, width) { UiLayout(phone = !tv, compact = !tv && width < 600) }
            // Телевизор: масштаб 960×540 dp и обычный шрифт, что бы ни стояло в настройках экрана ТВ
            val base = LocalDensity.current
            val density = remember(tv, base, width, conf.screenHeightDp) {
                if (tv) tvDensity(base, width, conf.screenHeightDp) else base
            }
            // Отладочная сборка на эмуляторе в виде ТВ: прокрутка, как на настоящем Android TV
            val platformScroll = LocalBringIntoViewSpec.current
            val scrollSpec = remember(tv) { if (tv && emulateTvScroll()) TvPivotSpec else platformScroll }
            TorrKinoTheme(phone = !tv) {
                CompositionLocalProvider(LocalUi provides ui, LocalDensity provides density, LocalBringIntoViewSpec provides scrollSpec) {
                    Box(Modifier.fillMaxSize().background(Palette.Background)) {
                        AppRoot()
                    }
                }
            }
        }
    }
}

/** Отладочная сборка без Leanback (эмулятор с телефонным образом) — показать прокрутку Android TV. */
private fun Context.emulateTvScroll(): Boolean =
    BuildConfig.DEBUG && !packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

@Composable
private fun AppRoot() {
    val context = LocalContext.current
    val graph = context.graph
    val searchVm: SearchViewModel = viewModel()
    val catalogVm: CatalogViewModel = viewModel()
    val updateVm: UpdateViewModel = viewModel()
    val tvVm: TvViewModel = viewModel()
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var stack by remember { mutableStateOf(listOf<Screen>()) }
    // true — вкладка показана после «Назад» с верхнего экрана: вернуть фокус на открытый элемент
    var restoreFocus by remember { mutableStateOf(false) }
    // Поиск начат с карточки фильма: «Назад» из поиска вернёт к ней
    var searchOrigin by remember { mutableStateOf<Pair<CatalogItem, Tab>?>(null) }
    val tabFocus = remember { Tab.entries.associateWith { FocusRequester() } }
    // «Вниз» с вкладок — на первую карточку (или на ту, с которой ушли наверх)
    val contentEntry = remember { FocusEntry() }
    var tabsFocused by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val engineWarning by graph.engine.warning.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { updateVm.checkOnStart() }

    fun push(s: Screen) {
        if (s is Screen.Details) catalogVm.lastOpened.remove("details:${s.item.key}")
        tabsFocused = false
        stack = stack + s
    }

    fun pop() {
        stack = stack.dropLast(1)
        restoreFocus = true
    }

    fun play(opened: OpenedTorrent, file: TorrentFile, trackerName: String?, card: CardInfo?) {
        recordPlay(graph, opened, file, trackerName, card)
        context.startActivity(PlayerActivity.intent(context, opened.hash, file.id, file.fileName, opened.title))
    }

    BackHandler(enabled = stack.isNotEmpty()) { pop() }
    // На вкладке, кроме Главной, «Назад» — на Главную
    BackHandler(enabled = stack.isEmpty() && tab != Tab.HOME) {
        tab = Tab.HOME
        restoreFocus = false
        searchOrigin = null
        runCatching { tabFocus.getValue(Tab.HOME).requestFocus() }
    }
    // На Главной: из рядов — наверх к вкладкам, с вкладок — выход из приложения
    BackHandler(enabled = stack.isEmpty() && tab == Tab.HOME) {
        if (tabsFocused) {
            (context as? Activity)?.finish()
        } else {
            runCatching { tabFocus.getValue(Tab.HOME).requestFocus() }
            scope.launch { runCatching { catalogVm.homeList.animateScrollToItem(0) } }
        }
    }

    val top = stack.lastOrNull()
    if (top == null) {
        Column(Modifier.fillMaxSize()) {
            TabBar(
                selected = tab,
                focus = tabFocus,
                onFocus = { tabsFocused = it },
                onSelect = {
                    if (it != tab) {
                        tab = it
                        restoreFocus = false
                        searchOrigin = null
                    }
                },
            )
            Box(Modifier.fillMaxSize().focusRestorer(contentEntry.fallback)) {
                when (tab) {
                    Tab.HOME -> HomeScreen(
                        vm = catalogVm,
                        takeFocus = restoreFocus,
                        entry = contentEntry,
                        onOpen = { push(Screen.Details(it)) },
                    )

                    Tab.CATEGORIES -> CategoriesScreen(
                        vm = catalogVm,
                        takeFocus = restoreFocus,
                        entry = contentEntry,
                        onOpen = { push(Screen.Details(it)) },
                    )

                    Tab.FOR_YOU -> ForYouScreen(
                        vm = catalogVm,
                        takeFocus = restoreFocus,
                        entry = contentEntry,
                        onOpen = { push(Screen.Details(it)) },
                        onResume = { push(Screen.Resume(it)) },
                    )

                    Tab.TV -> TvScreen(
                        vm = tvVm,
                        entry = contentEntry,
                        onOpen = { context.startActivity(LivePlayerActivity.intent(context, it.id)) },
                    )

                    Tab.SEARCH -> SearchScreen(
                        vm = searchVm,
                        engineWarning = engineWarning,
                        takeFocus = restoreFocus,
                        onOpen = { push(Screen.Torrent(it, searchVm.state.value.card)) },
                        onBack = searchOrigin?.let { (item, from) ->
                            {
                                searchOrigin = null
                                tab = from
                                stack = listOf(Screen.Details(item))
                            }
                        },
                    )

                    Tab.SETTINGS -> SettingsScreen(updateVm, takeFocus = restoreFocus)
                }
            }
        }
        // Запуск и переходы по вкладкам: фокус на выбранной вкладке
        LaunchedEffect(Unit) {
            if (!restoreFocus) {
                delay(80)
                runCatching { tabFocus.getValue(tab).requestFocus() }
            }
        }
    } else {
        when (top) {
            is Screen.Details -> DetailsScreen(
                item = top.item,
                vm = catalogVm,
                onChooseRelease = { item ->
                    searchOrigin = item to tab
                    stack = emptyList()
                    restoreFocus = false
                    tab = Tab.SEARCH
                    searchVm.searchFor(catalogVm.cardInfo(item))
                },
                onResume = { push(Screen.Resume(it)) },
                onOpen = { push(Screen.Details(it)) },
            )

            is Screen.Torrent -> TorrentScreen(
                result = top.result,
                onPlay = { opened, file, replace ->
                    play(opened, file, top.result.trackerName, top.card)
                    // Один файл в раздаче — после плеера вернёмся сразу к списку
                    if (replace) pop()
                },
                onBack = { pop() },
            )

            is Screen.Resume -> {
                val e = top.entry
                TorrentScreen(
                    title = e.title,
                    subtitle = tr("Продолжение просмотра", "Продовження перегляду") + " • ${e.releaseTitle}",
                    openKey = e.hash,
                    open = { progress -> graph.playback.reopen(e, progress) },
                    preferFileId = e.fileId,
                    onPlay = { opened, file, replace ->
                        play(opened, file, e.trackerName, e.toCardInfo())
                        if (replace) pop()
                    },
                    onBack = { pop() },
                )
            }
        }
    }

    UpdatePromptDialog(updateVm)
}

/** Верхняя панель: название и вкладки. Вкладка открывается, когда на ней задержался фокус (или по OK). */
@OptIn(ExperimentalComposeUiApi::class)
@Suppress("DEPRECATION") // focusProperties.enter: направление перехода нужно, чтобы не трогать прямой requestFocus
@Composable
private fun TabBar(
    selected: Tab,
    focus: Map<Tab, FocusRequester>,
    onFocus: (Boolean) -> Unit,
    onSelect: (Tab) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Job?>(null) }
    val ui = LocalUi.current
    val edge = ui.edge(36.dp)
    // Вкладки — всегда в одну строку. Если не помещаются (телефон, крупный шрифт), ряд прокручивается:
    // пальцем или сам, когда фокус уходит на вкладку за краем экрана
    val scroll = Modifier.horizontalScroll(rememberScrollState())
    HRow(
        spacing = if (ui.compact) 6.dp else 10.dp,
        wrap = false,
        modifier = Modifier
            .fillMaxWidth()
            .then(scroll)
            .padding(start = edge, end = edge, top = if (ui.phone) 8.dp else 14.dp, bottom = 6.dp),
    ) {
        Text(
            "ТоррКино",
            style = MaterialTheme.typography.headlineSmall,
            color = Palette.Accent,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(end = if (ui.compact) 6.dp else 18.dp),
        )
        // Сверху из списка фокус попадает на текущую вкладку, а не на ближайшую к карточке.
        // Только при переходе стрелками: прямой requestFocus (например, «Назад» → «Главная») не перенаправляется.
        HRow(
            spacing = if (ui.compact) 4.dp else 10.dp,
            wrap = false,
            modifier = Modifier
                .onFocusChanged { onFocus(it.hasFocus) }
                .focusProperties {
                    enter = { dir -> if (dir == FocusDirection.Enter) FocusRequester.Default else focus.getValue(selected) }
                }
                .focusGroup(),
        ) {
            Tab.entries.forEach { t ->
                val isSel = t == selected
                TvFocusable(
                    onClick = {
                        pending?.cancel()
                        onSelect(t)
                    },
                    shape = RoundedCornerShape(50),
                    color = if (isSel) Palette.ChipSelected else Color.Transparent,
                    focusedColor = if (isSel) Palette.Accent else Palette.SurfaceFocused,
                    padding = if (ui.compact) PaddingValues(horizontal = 12.dp, vertical = 8.dp) else PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    modifier = Modifier
                        .focusRequester(focus.getValue(t))
                        .onFocusChanged { st ->
                            pending?.cancel()
                            if (BuildConfig.DEBUG && st.isFocused) Log.d("TorrKinoFocus", "tab ${t.title}")
                            if (st.isFocused && t != selected) {
                                pending = scope.launch {
                                    delay(350)
                                    onSelect(t)
                                }
                            }
                        },
                ) {
                    Text(t.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/** Запомнить просмотр в истории; жанры и постер для фильмов из поиска находятся в фоне. */
private fun recordPlay(graph: AppGraph, opened: OpenedTorrent, file: TorrentFile, trackerName: String?, card: CardInfo?) {
    val src = opened.source
    val torrentPath = (src as? PlaySource.TorrentFile)?.let { graph.history.storeTorrent(opened.hash, it.bytes) }
    val magnet = (src as? PlaySource.Magnet)?.uri
    val entry = graph.history.recordPlay(
        releaseTitle = opened.title,
        trackerName = trackerName,
        hash = opened.hash,
        fileId = file.id,
        fileName = file.fileName,
        magnet = magnet,
        torrentFile = torrentPath,
        card = card,
    )
    if (entry.genres.isEmpty() || entry.posterUrl == null) {
        graph.scope.launch(Dispatchers.Default) {
            runCatching { graph.catalog.detailsForTitle(opened.title) }.getOrNull()?.let { (_, d) ->
                graph.history.enrich(entry.key, d.genres, d.posterUrl)
            }
        }
    }
}
