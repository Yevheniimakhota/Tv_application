package com.torrkino.tv.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.torrkino.core.search.TorrentResult
import com.torrkino.tv.graph
import com.torrkino.tv.player.PlayerActivity
import com.torrkino.tv.ui.search.SearchScreen
import com.torrkino.tv.ui.search.SearchViewModel
import com.torrkino.tv.ui.settings.SettingsScreen
import com.torrkino.tv.ui.settings.UpdatePromptDialog
import com.torrkino.tv.ui.settings.UpdateViewModel
import com.torrkino.tv.ui.theme.Palette
import com.torrkino.tv.ui.theme.TorrKinoTheme
import com.torrkino.tv.ui.torrent.TorrentScreen

private sealed interface Screen {
    data object Search : Screen
    data class Torrent(val result: TorrentResult) : Screen
    data object Settings : Screen
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            TorrKinoTheme {
                Box(Modifier.fillMaxSize().background(Palette.Background)) {
                    AppRoot()
                }
            }
        }
    }
}

@Composable
private fun AppRoot() {
    val context = LocalContext.current
    val graph = context.graph
    val searchVm: SearchViewModel = viewModel()
    val updateVm: UpdateViewModel = viewModel()
    var stack by remember { mutableStateOf(listOf<Screen>(Screen.Search)) }
    val engineWarning by graph.engine.warning.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { updateVm.checkOnStart() }

    BackHandler(enabled = stack.size > 1) { stack = stack.dropLast(1) }

    when (val screen = stack.last()) {
        Screen.Search -> SearchScreen(
            vm = searchVm,
            engineWarning = engineWarning,
            onOpen = { stack = stack + Screen.Torrent(it) },
            onSettings = { stack = stack + Screen.Settings },
        )

        is Screen.Torrent -> TorrentScreen(
            result = screen.result,
            onPlay = { opened, file, replace ->
                context.startActivity(PlayerActivity.intent(context, opened.hash, file.id, file.fileName, opened.title))
                // Один файл в раздаче — после плеера вернёмся сразу к поиску
                if (replace) stack = stack.dropLast(1)
            },
            onBack = { stack = stack.dropLast(1) },
        )

        Screen.Settings -> SettingsScreen(updateVm)
    }

    UpdatePromptDialog(updateVm)
}
