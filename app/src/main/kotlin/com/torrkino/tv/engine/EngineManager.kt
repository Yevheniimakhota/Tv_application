package com.torrkino.tv.engine

import com.torrkino.core.util.tr
import android.content.Context
import android.util.Log
import com.torrkino.core.search.UserFacingException
import com.torrkino.core.torrserver.EngineSettings
import com.torrkino.core.torrserver.TorrServerClient
import com.torrkino.tv.data.AppPrefs
import com.torrkino.tv.data.CacheLocation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.min

sealed interface EngineState {
    data object Stopped : EngineState
    data object Starting : EngineState
    data class Running(val version: String) : EngineState
    data class Failed(val message: String) : EngineState
}

/**
 * Встроенный торрент-движок TorrServer: запуск отдельным процессом, проверка, перезапуск при сбое,
 * применение настроек кеша.
 */
class EngineManager(
    private val context: Context,
    http: OkHttpClient,
    private val prefs: AppPrefs,
    private val scope: CoroutineScope,
) {
    val client = TorrServerClient(http)

    private val _state = MutableStateFlow<EngineState>(EngineState.Stopped)
    val state: StateFlow<EngineState> = _state

    /** Предупреждение для пользователя (например, флешка не найдена). */
    val warning = MutableStateFlow<String?>(null)

    private val mutex = Mutex()
    private var process: Process? = null
    private var applied: EngineSettings? = null
    private var watchdog: Job? = null

    private val dataDir = File(context.filesDir, "torrserver")
    private val stdoutLog = File(dataDir, "stdout.log")
    private val engineLog = File(dataDir, "torrserver.log")
    private val binary: File get() = File(context.applicationInfo.nativeLibraryDir, "libtorrserver.so")

    /** Запустить движок, если он не работает, и вернуть клиент. */
    suspend fun ensureRunning(): TorrServerClient = mutex.withLock {
        val alive = process?.isAlive == true
        if (alive && client.echo() != null) {
            applySettingsIfNeeded()
            return client
        }
        startLocked()
        client
    }

    /** Перезапуск по просьбе пользователя или после сбоя. */
    suspend fun restart() = mutex.withLock { startLocked() }

    /** Применить изменённые настройки кеша. */
    suspend fun reapplySettings() = mutex.withLock {
        if (process?.isAlive == true) applySettingsIfNeeded(force = true)
    }

    suspend fun stop() = mutex.withLock {
        watchdog?.cancel()
        withContext(Dispatchers.IO) { process?.let { kill(it) } }
        process = null
        applied = null
        _state.value = EngineState.Stopped
    }

    private suspend fun startLocked() {
        _state.value = EngineState.Starting
        try {
            withContext(Dispatchers.IO) { launchProcess() }
            applied = null
            applySettingsIfNeeded()
            _state.value = EngineState.Running(client.echo() ?: "?")
            startWatchdog()
        } catch (e: Exception) {
            Log.e(TAG, "engine start failed", e)
            val msg = (e as? UserFacingException)?.message ?: tr("Движок не запустился: ", "Рушій не запустився: ") + e.message
            _state.value = EngineState.Failed(msg)
            throw (e as? UserFacingException ?: UserFacingException(msg, e))
        }
    }

    private suspend fun launchProcess() {
        process?.let { kill(it) }
        process = null
        val bin = binary
        if (!bin.exists()) throw UserFacingException(tr("Движок не найден в приложении. Переустановите ТоррКино.", "Рушій не знайдено в застосунку. Перевстановіть ТоррКино."))
        dataDir.mkdirs()
        if (stdoutLog.length() > 512 * 1024) stdoutLog.delete()
        if (engineLog.length() > 1024 * 1024) engineLog.delete()

        val port = choosePort()
        client.baseUrl = "http://127.0.0.1:$port"

        val settings = desiredSettings()
        val memLimitMb = (if (settings.useDisk) 160 else settings.cacheSize / (1024 * 1024) + 140)
        val pb = ProcessBuilder(
            bin.absolutePath,
            "-p", port.toString(),
            "-i", "127.0.0.1",
            "-d", dataDir.absolutePath,
            "-l", engineLog.absolutePath,
        )
            .directory(dataDir)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(stdoutLog))
        pb.environment().apply {
            put("HOME", dataDir.absolutePath)
            put("TMPDIR", context.cacheDir.absolutePath)
            // Мягкий предел памяти для движка — важно для ТВ с 1–2 ГБ ОЗУ
            put("GOMEMLIMIT", "${memLimitMb}MiB")
        }
        val p = pb.start()
        process = p

        val deadline = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < deadline) {
            if (!p.isAlive) {
                throw UserFacingException(tr("Движок завершился при запуске (код ${p.exitValue()}).", "Рушій завершився під час запуску (код ${p.exitValue()}).") + "\n${logTail()}")
            }
            if (client.echo() != null) return
            delay(250)
        }
        kill(p)
        throw UserFacingException(tr("Движок не отвечает.", "Рушій не відповідає.") + "\n${logTail()}")
    }

    /** Порт для движка. Если порт занят нашим же «зависшим» движком — выключаем его. */
    private suspend fun choosePort(): Int {
        for (port in 18090..18099) {
            if (isPortFree(port)) return port
            val other = TorrServerClient(OkHttpClient(), "http://127.0.0.1:$port")
            if (other.echo() != null) {
                other.shutdown()
                repeat(20) {
                    delay(150)
                    if (isPortFree(port)) return port
                }
            }
        }
        return ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }

    private fun isPortFree(port: Int): Boolean = try {
        ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).use { true }
    } catch (e: Exception) {
        false
    }

    private fun kill(p: Process) {
        runCatching {
            p.destroy()
            if (!p.waitFor(2, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                p.waitFor(2, TimeUnit.SECONDS)
            }
        }
    }

    /** Настройки кеша по выбору пользователя и возможностям ТВ. */
    fun desiredSettings(): EngineSettings {
        val lowRam = StorageInfo.isLowRam(context)
        val usb = if (prefs.cacheLocation == CacheLocation.USB) StorageInfo.usbStorages(context).firstOrNull() else null
        warning.value = if (prefs.cacheLocation == CacheLocation.USB && usb == null) {
            tr("Флешка не найдена — кеш временно в памяти ТВ", "Флешку не знайдено — кеш тимчасово в пам'яті ТБ")
        } else {
            null
        }
        val mb = 1024L * 1024
        val cacheSize = if (usb != null) {
            min(prefs.usbCacheGb * 1024 * mb, (usb.freeBytes * 0.8).toLong()).coerceAtLeast(256 * mb)
        } else {
            if (lowRam) 64 * mb else 128 * mb
        }
        val wantedPreload = prefs.bufferLevel.megabytes * mb
        val preloadBytes = min(wantedPreload, (cacheSize * 0.6).toLong())
        val preloadPercent = ceil(preloadBytes * 100.0 / cacheSize).toInt().coerceIn(1, 100)
        return EngineSettings(
            cacheSize = cacheSize,
            preloadPercent = preloadPercent,
            readAheadPercent = 95,
            useDisk = usb != null,
            diskPath = (usb?.dir ?: File(context.cacheDir, "torrkino-cache")).absolutePath,
            disconnectTimeoutSec = 30,
            // Больше одновременных подключений — больше шансов найти быстрых раздающих
            connectionsLimit = if (lowRam) 30 else 55,
        )
    }

    private suspend fun applySettingsIfNeeded(force: Boolean = false) {
        val wanted = withContext(Dispatchers.IO) { desiredSettings() }
        if (!force && wanted == applied) return
        if (!wanted.useDisk) File(wanted.diskPath).mkdirs()
        client.applySettings(wanted)
        applied = wanted
    }

    /** Следит, чтобы движок работал, пока приложение на экране. */
    private fun startWatchdog() {
        watchdog?.cancel()
        watchdog = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(10_000)
                val p = process ?: break
                if (!p.isAlive && foreground()) {
                    Log.w(TAG, "engine died (exit ${runCatching { p.exitValue() }.getOrNull()}), restarting")
                    runCatching { restart() }
                    break // новый watchdog запустится после перезапуска
                }
            }
        }
    }

    private suspend fun foreground(): Boolean = withContext(Dispatchers.Main) {
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState
            .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    }

    /** Последние строки журнала движка (для сообщений об ошибках). */
    fun logTail(chars: Int = 1500): String {
        val f = listOf(engineLog, stdoutLog).filter { it.exists() }.maxByOrNull { it.lastModified() } ?: return ""
        val text = runCatching { f.readText() }.getOrDefault("")
        return text.takeLast(chars)
    }

    companion object {
        private const val TAG = "EngineManager"
    }
}
