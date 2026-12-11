package com.torrkino.tv.data

import com.torrkino.tv.ui.Device
import com.torrkino.core.util.tr
import android.content.Context
import android.content.SharedPreferences
import com.torrkino.core.net.CookiePersistence
import com.torrkino.core.net.StoredCookie
import com.torrkino.core.search.Credentials
import com.torrkino.core.search.SortOrder
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Где держать кеш движка. */
enum class CacheLocation { RAM, USB }

/** Сколько данных набрать перед стартом воспроизведения. */
enum class BufferLevel(private val ru: String, private val uk: String, val megabytes: Int) {
    SMALL("Малый — быстрый старт", "Малий — швидкий старт", 32),
    MEDIUM("Средний", "Середній", 64),
    LARGE("Большой — меньше подвисаний", "Великий — менше зависань", 128),
    ;

    val label: String get() = tr(ru, uk)
}

/**
 * Настройки приложения. Хранятся в личной папке приложения на ТВ (другим приложениям недоступны).
 */
class AppPrefs(context: Context) {
    private val p: SharedPreferences = context.getSharedPreferences("torrkino", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    var cacheLocation: CacheLocation
        get() = runCatching { CacheLocation.valueOf(p.getString("cache_location", null) ?: "RAM") }.getOrDefault(CacheLocation.RAM)
        set(v) = p.edit().putString("cache_location", v.name).apply()

    /** Размер кеша на флешке, ГБ. */
    var usbCacheGb: Int
        get() = p.getInt("usb_cache_gb", 2)
        set(v) = p.edit().putInt("usb_cache_gb", v).apply()

    var bufferLevel: BufferLevel
        get() = runCatching { BufferLevel.valueOf(p.getString("buffer_level", null) ?: "MEDIUM") }.getOrDefault(BufferLevel.MEDIUM)
        set(v) = p.edit().putString("buffer_level", v.name).apply()

    // ----- трекеры

    fun isTrackerEnabled(id: String, default: Boolean): Boolean = p.getBoolean("tracker_enabled_$id", default)
    fun setTrackerEnabled(id: String, enabled: Boolean) = p.edit().putBoolean("tracker_enabled_$id", enabled).apply()

    fun credentials(trackerId: String): Credentials? {
        val u = p.getString("tracker_user_$trackerId", null)?.takeIf { it.isNotBlank() } ?: return null
        val pw = p.getString("tracker_pass_$trackerId", null) ?: return null
        return Credentials(u, pw)
    }

    fun setCredentials(trackerId: String, creds: Credentials?) {
        p.edit().apply {
            if (creds == null) {
                remove("tracker_user_$trackerId")
                remove("tracker_pass_$trackerId")
            } else {
                putString("tracker_user_$trackerId", creds.username)
                putString("tracker_pass_$trackerId", creds.password)
            }
        }.apply()
    }

    val cookiePersistence = object : CookiePersistence {
        override fun load(): List<StoredCookie> = runCatching {
            json.decodeFromString(ListSerializer(StoredCookie.serializer()), p.getString("cookies", "[]")!!)
        }.getOrDefault(emptyList())

        override fun save(cookies: List<StoredCookie>) {
            p.edit().putString("cookies", json.encodeToString(ListSerializer(StoredCookie.serializer()), cookies)).apply()
        }
    }

    // ----- фильтры поиска (запоминаются между поисками)

    var filterQualities: Set<String>
        get() = p.getStringSet("filter_qualities", emptySet())!!.toSet()
        set(v) = p.edit().putStringSet("filter_qualities", v).apply()

    var filterVoices: Set<String>
        get() = p.getStringSet("filter_voices", emptySet())!!.toSet()
        set(v) = p.edit().putStringSet("filter_voices", v).apply()

    /** Фильтр по языку озвучки (uk, ru). */
    var filterLanguages: Set<String>
        get() = p.getStringSet("filter_languages", emptySet())!!.toSet()
        set(v) = p.edit().putStringSet("filter_languages", v).apply()

    var sortOrder: SortOrder
        get() = runCatching { SortOrder.valueOf(p.getString("sort_order", null) ?: "SEEDERS") }.getOrDefault(SortOrder.SEEDERS)
        set(v) = p.edit().putString("sort_order", v.name).apply()

    var lastQuery: String
        get() = p.getString("last_query", "") ?: ""
        set(v) = p.edit().putString("last_query", v).apply()

    // ----- позиция просмотра: продолжить с того же места

    fun savedPosition(hash: String, fileId: Int): Long = p.getLong("pos_${hash}_$fileId", 0L)

    fun savePosition(hash: String, fileId: Int, positionMs: Long, durationMs: Long) {
        val key = "pos_${hash}_$fileId"
        val edit = p.edit()
        // Досмотрели почти до конца — начинать заново
        if (durationMs > 0 && positionMs > durationMs - 3 * 60_000) edit.remove(key) else edit.putLong(key, positionMs)
        edit.apply()
    }

    // ----- служебное

    /** Ряд новинок на Главной: скрывать фильмы, у которых есть только экранки (CAM, TS). */
    var hideCamNew: Boolean
        get() = p.getBoolean("hide_cam_new", true)
        set(v) = p.edit().putBoolean("hide_cam_new", v).apply()

    /** Вкладка «Категории»: какая категория открыта (id из catalog.json). */
    var lastCategory: String?
        get() = p.getString("last_category", null)
        set(v) = p.edit().putString("last_category", v).apply()

    /** Язык интерфейса: ru или uk. Пока не выбран — украинский, если телефон или ТВ настроен на украинский. */
    var language: String
        get() = p.getString("language", null)
            ?: if (java.util.Locale.getDefault().language == "uk") "uk" else "ru"
        set(v) = p.edit().putString("language", v).apply()

    /** Телефон: как держать экран в плеере — landscape (горизонтально), portrait (вертикально), auto (как держите телефон). */
    var playerOrientation: String
        get() = p.getString("player_orientation", null) ?: Device.ORIENT_LANDSCAPE
        set(v) = p.edit().putString("player_orientation", v).apply()

    /** Вид интерфейса: auto — по устройству, tv — телевизор, phone — телефон. */
    var uiMode: String
        get() = p.getString("ui_mode", null) ?: "auto"
        set(v) = p.edit().putString("ui_mode", v).apply()

    /** Режим экрана в плеере: fit — вписать, zoom — заполнить (края обрезаются), stretch — растянуть, original — 100%. */
    var videoScale: String
        get() = p.getString("video_scale", null) ?: "fit"
        set(v) = p.edit().putString("video_scale", v).apply()

    /** «Защищённый DNS» (DNS-over-HTTPS): обходит блокировку сайтов через DNS оператора. По умолчанию выключен. */
    var secureDns: Boolean
        get() = p.getBoolean("secure_dns", false)
        set(v) = p.edit().putBoolean("secure_dns", v).apply()

    /** User-Agent встроенного браузера: с ним сайт принимает cookie проверки Cloudflare. */
    var browserUserAgent: String?
        get() = p.getString("browser_ua", null)
        set(v) = p.edit().putString("browser_ua", v).apply()

    var lastConfigCheck: Long
        get() = p.getLong("last_config_check", 0)
        set(v) = p.edit().putLong("last_config_check", v).apply()

    var lastUpdateCheck: Long
        get() = p.getLong("last_update_check", 0)
        set(v) = p.edit().putLong("last_update_check", v).apply()

    /** Версия, обновление до которой пользователь отложил. */
    var skippedUpdate: Int
        get() = p.getInt("skipped_update", 0)
        set(v) = p.edit().putInt("skipped_update", v).apply()
}
