package com.torrkino.tv

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.search.SearchService
import com.torrkino.core.search.TrackerClient
import com.torrkino.tv.data.AppPrefs
import com.torrkino.tv.data.ConfigRepository
import com.torrkino.tv.engine.EngineManager
import com.torrkino.tv.engine.PlaybackRepository
import com.torrkino.tv.update.AppUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class App : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        graph.onAppStart()
    }
}

val Context.graph: AppGraph get() = (applicationContext as App).graph

/** Все долгоживущие объекты приложения. */
class AppGraph(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val prefs = AppPrefs(app)
    val cookieJar = PersistentCookieJar(prefs.cookiePersistence)
    val http = defaultHttpClient(cookieJar)
    val configs = ConfigRepository(app, http, BuildConfig.UPDATE_REPO)
    val engine = EngineManager(app, http, prefs, scope)
    val playback = PlaybackRepository(this)
    val updater = AppUpdater(app, http)
    val search = SearchService({ trackerClients() })

    @Volatile
    private var clientsCache: Pair<ConfigRepository.Configs, List<TrackerClient>>? = null

    /** Клиенты трекеров по текущему конфигу (пересоздаются, когда конфиг обновился). */
    fun trackerClients(): List<TrackerClient> {
        val cfg = configs.configs.value
        clientsCache?.let { (c, list) -> if (c === cfg) return list }
        val list = cfg.trackers.trackers.map { def ->
            TrackerClient(def, http, cookieJar, { configs.configs.value.parser }, { prefs.credentials(def.id) })
        }
        clientsCache = cfg to list
        return list
    }

    /** id включённых пользователем трекеров. */
    fun enabledTrackerIds(): Set<String> =
        configs.configs.value.trackers.trackers.filter { prefs.isTrackerEnabled(it.id, it.enabled) }.map { it.id }.toSet()

    private var stopJob: Job? = null

    fun onAppStart() {
        scope.launch {
            val now = System.currentTimeMillis()
            if (now - prefs.lastConfigCheck > 6 * 3600_000L) {
                runCatching { configs.refresh() }
                prefs.lastConfigCheck = now
            }
        }
        // Когда приложение свернули, через 3 минуты выключаем движок, чтобы не занимать память ТВ
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                stopJob?.cancel()
                // Движок запускаем заранее, чтобы к выбору фильма он уже работал
                scope.launch { runCatching { engine.ensureRunning() }.onFailure { Log.w(TAG, "engine start", it) } }
            }

            override fun onStop(owner: LifecycleOwner) {
                stopJob?.cancel()
                stopJob = scope.launch {
                    delay(3 * 60_000L)
                    engine.stop()
                }
            }
        })
    }

    companion object {
        private const val TAG = "TorrKino"
    }
}
