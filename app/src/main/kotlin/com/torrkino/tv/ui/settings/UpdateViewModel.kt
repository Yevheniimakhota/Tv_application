package com.torrkino.tv.ui.settings

import com.torrkino.core.util.tr
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.torrkino.core.update.AppUpdate
import com.torrkino.tv.BuildConfig
import com.torrkino.tv.graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

sealed interface UpdateUi {
    data object Idle : UpdateUi
    data object Checking : UpdateUi
    data object UpToDate : UpdateUi
    data class Available(val update: AppUpdate) : UpdateUi
    data class Downloading(val update: AppUpdate, val progress: Float) : UpdateUi
    data class NeedPermission(val update: AppUpdate) : UpdateUi
    data object Installing : UpdateUi
    data class Error(val message: String) : UpdateUi
}

/** Обновление приложения: используется и в настройках, и в окне при запуске. */
class UpdateViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph
    private val updater = graph.updater

    private val _state = MutableStateFlow<UpdateUi>(UpdateUi.Idle)
    val state: StateFlow<UpdateUi> = _state

    /** Показывать ли окно «Доступна новая версия» на главном экране. */
    val showPrompt = MutableStateFlow(false)

    val versionName: String get() = updater.currentVersionName

    private var job: Job? = null

    /** Тихая проверка при запуске (не чаще раза в 12 часов). */
    fun checkOnStart() {
        // Отладочная сборка подписана другим ключом: релиз поверх неё не установится,
        // а окно с предложением перехватывало бы нажатия при проверке на эмуляторе.
        // Проверить вручную можно в Настройках.
        if (BuildConfig.DEBUG) return
        val now = System.currentTimeMillis()
        if (now - graph.prefs.lastUpdateCheck < 12 * 3600_000L) return
        job = viewModelScope.launch {
            val u = runCatching { updater.check() }.getOrNull()
            graph.prefs.lastUpdateCheck = now
            if (u != null && u.versionCode != graph.prefs.skippedUpdate) {
                _state.value = UpdateUi.Available(u)
                showPrompt.value = true
            }
        }
    }

    fun check() {
        job?.cancel()
        _state.value = UpdateUi.Checking
        job = viewModelScope.launch {
            _state.value = try {
                updater.check()?.let { UpdateUi.Available(it) } ?: UpdateUi.UpToDate
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UpdateUi.Error(tr("Не удалось проверить обновления: ", "Не вдалося перевірити оновлення: ") + e.message)
            }
        }
    }

    fun later(update: AppUpdate) {
        graph.prefs.skippedUpdate = update.versionCode
        showPrompt.value = false
    }

    fun install(update: AppUpdate) {
        if (!updater.canInstall()) {
            _state.value = UpdateUi.NeedPermission(update)
            return
        }
        job?.cancel()
        job = viewModelScope.launch {
            try {
                _state.value = UpdateUi.Downloading(update, 0f)
                val apk = updater.download(update) { p -> _state.value = UpdateUi.Downloading(update, p) }
                _state.value = UpdateUi.Installing
                updater.install(apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = UpdateUi.Error(tr("Обновление не удалось: ", "Оновлення не вдалося: ") + e.message)
            }
        }
    }

    fun openPermissionSettings() {
        updater.openInstallPermissionSettings()
    }
}
