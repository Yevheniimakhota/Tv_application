package com.torrkino.tv

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.torrkino.core.catalog.CatalogService
import com.torrkino.core.catalog.RatingService
import com.torrkino.core.catalog.ReleaseDateService
import com.torrkino.core.catalog.TrailerFinder
import com.torrkino.core.catalog.Recommender
import com.torrkino.core.net.CLOUDFLARE_COOKIE
import com.torrkino.core.net.ConnectionChecker
import com.torrkino.core.net.DohDns
import com.torrkino.core.net.NetConfig
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.SwitchableDns
import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.search.SearchService
import com.torrkino.core.search.TrackerClient
import com.torrkino.core.suggest.TitleSuggester
import com.torrkino.core.util.Lang
import com.torrkino.tv.data.AppPrefs
import com.torrkino.tv.data.ConfigRepository
import com.torrkino.tv.data.TvRepository
import com.torrkino.tv.data.WatchHistory
import com.torrkino.tv.engine.EngineManager
import com.torrkino.tv.engine.PlaybackRepository
import com.torrkino.tv.update.AppUpdater
import com.torrkino.tv.web.WebViewSolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

class App : Application(), SingletonImageLoader.Factory {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        AppPrefs(this).let {
            Lang.code = it.language
            NetConfig.secureDns = it.secureDns
        }
        graph = AppGraph(this)
        graph.onAppStart()
    }

    /** Загрузчик постеров: картинки уменьшаются под размер карточки, хранятся на диске (до 80 МБ). */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.12).build() }
            .diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve("posters").toOkioPath())
                    .maxSizeBytes(80L * 1024 * 1024)
                    .build()
            }
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { graph.imageHttp })) }
            .build()
}

val Context.graph: AppGraph get() = (applicationContext as App).graph

/**
 * Язык экранов: системные надписи (меню плеера, подсказки кнопок) — на языке приложения, а не телефона.
 * Вызывать в attachBaseContext каждого экрана.
 */
fun Activity.applyAppLanguage() {
    applyOverrideConfiguration(Configuration().apply { setLocale(Locale(Lang.code)) })
}

/** Все долгоживущие объекты приложения. */
class AppGraph(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val prefs = AppPrefs(app)
    val cookieJar = PersistentCookieJar(prefs.cookiePersistence)

    /** «Защищённый DNS» (DNS-over-HTTPS): адреса сайтов — у Cloudflare или Google, а не у оператора. */
    val secureDns = DohDns()

    /** DNS всех клиентов приложения: обычный или защищённый — по настройке. */
    private val dns = SwitchableDns(secureDns)

    /** Соединения общие для всех клиентов: при смене DNS закрываются разом. */
    private val connectionPool = ConnectionPool()

    // Сайтам, где пройдена проверка браузера, представляемся тем же браузером: иначе cookie проверки не действует
    val http = defaultHttpClient(cookieJar, dns, connectionPool) { url ->
        if (cookieJar.has(url, CLOUDFLARE_COOKIE)) prefs.browserUserAgent else null
    }

    /** Клиент без cookie трекеров: телеканалы, подсказки, постеры, даты выхода. */
    private val plainHttp = defaultHttpClient(dns = dns, connectionPool = connectionPool)

    /** Включить или выключить «Защищённый DNS». Открытые соединения закрываются, чтобы адреса узнались заново. */
    fun setSecureDns(enabled: Boolean) {
        prefs.secureDns = enabled
        NetConfig.secureDns = enabled
        secureDns.clear()
        // Закрытие соединений — работа с сетью: не в главном потоке (иначе Android завершит приложение)
        scope.launch(Dispatchers.IO) { runCatching { connectionPool.evictAll() } }
        Log.i("TorrKinoNet", "secure dns = $enabled")
    }

    /** «Проверка связи»: открывает нужные сайты через обычный и через защищённый DNS. */
    val connectionChecker: ConnectionChecker by lazy { ConnectionChecker(plainHttp, secureDns) }

    /** Невидимый встроенный браузер для проверки Cloudflare. */
    val solver = WebViewSolver(app, cookieJar, prefs)
    val configs = ConfigRepository(app, http, BuildConfig.UPDATE_REPO)
    val engine = EngineManager(app, http, prefs, scope)
    val playback = PlaybackRepository(this)
    val updater = AppUpdater(app, http)
    val search = SearchService({ trackerClients() })
    val history = WatchHistory(app)

    /** Телеканалы: свой HTTP-клиент, без cookie трекеров. */
    val tv: TvRepository by lazy {
        TvRepository(app, plainHttp, BuildConfig.UPDATE_REPO) { configs.configs.value.tv }
    }

    /** Подсказки названий при вводе (Wikidata): отдельный клиент без cookie трекеров. */
    val suggester: TitleSuggester by lazy { TitleSuggester(plainHttp) }

    /** Для постеров: отдельный клиент без cookie трекеров. */
    val imageHttp: OkHttpClient by lazy {
        plainHttp.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    /** Витрина Главной и описания фильмов (кэш — в папке приложения). */
    val catalog = CatalogService(
        config = { configs.configs.value.catalog },
        client = { catalogClient() },
        qualityOrder = { configs.configs.value.parser.qualityOrder },
        cacheDir = File(app.filesDir, "catalog"),
    )

    /** Даты выхода фильмов (Wikidata): отдельный клиент без cookie трекеров. */
    val releaseDates: ReleaseDateService by lazy {
        ReleaseDateService(plainHttp, { configs.configs.value.catalog.releaseDates }, File(app.filesDir, "catalog"))
    }

    /** Оценки фильмов: Кинопоиск, IMDb, Rotten Tomatoes. */
    val ratings: RatingService by lazy {
        RatingService(
            plainHttp,
            { configs.configs.value.catalog.ratings },
            { configs.configs.value.catalog.releaseDates.sparqlUrl },
            File(app.filesDir, "catalog"),
        )
    }

    /** Трейлеры с YouTube. */
    val trailers: TrailerFinder by lazy {
        TrailerFinder(plainHttp, { configs.configs.value.catalog.trailers }, File(app.filesDir, "catalog"))
    }

    /** Клиент трекера, с которого берётся витрина (без учёта того, включён ли он для поиска). */
    private fun catalogClient(): TrackerClient? {
        val id = configs.configs.value.catalog.tracker
        return trackerClients().firstOrNull { it.def.id == id }
    }

    val recommender = Recommender()

    @Volatile
    private var clientsCache: Pair<ConfigRepository.Configs, List<TrackerClient>>? = null

    /** Клиенты трекеров по текущему конфигу (пересоздаются, когда конфиг обновился). */
    fun trackerClients(): List<TrackerClient> {
        val cfg = configs.configs.value
        clientsCache?.let { (c, list) -> if (c === cfg) return list }
        val list = cfg.trackers.trackers.map { def ->
            TrackerClient(def, http, cookieJar, { configs.configs.value.parser }, { prefs.credentials(def.id) }, solver)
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
