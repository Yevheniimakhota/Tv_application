package com.torrkino.core.config

import com.torrkino.core.util.Lang
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Описание трекеров. Файл config/trackers.json.
 *
 * Всё, что относится к конкретному сайту (адреса, CSS-селекторы, поля формы входа), хранится в этом
 * файле, а не в коде. Если трекер поменял вёрстку, достаточно поправить JSON в репозитории:
 * приложения скачают новую версию сами.
 */
@Serializable
data class TrackersConfig(
    /** Увеличивайте при каждом изменении файла: приложение берёт файл с наибольшей версией. */
    val version: Int,
    val trackers: List<TrackerDefinition>,
)

@Serializable
data class TrackerDefinition(
    /** Короткий постоянный идентификатор: rutor, rutracker, ... */
    val id: String,
    /** Название для интерфейса. */
    val name: String,
    /** Включён ли трекер по умолчанию. Пользователь может выключить его в настройках. */
    val enabled: Boolean = true,
    /** Нужен ли вход по логину и паролю для поиска/скачивания. */
    val requiresLogin: Boolean = false,
    /** Адреса сайта (зеркала). Пробуются по порядку, пока один не ответит. */
    val mirrors: List<String>,
    /** Кодировка страниц: UTF-8 или windows-1251. */
    val encoding: String = "UTF-8",
    val login: LoginDefinition? = null,
    val search: SearchDefinition,
    /** Как получить торрент для воспроизведения, если в строке результата нет magnet-ссылки. */
    val resolve: ResolveDefinition? = null,
    /** Запрос для автоматической проверки в GitHub Actions (например, английский для зарубежных трекеров). */
    val testQuery: String? = null,
    /** Пояснение для экрана настроек. */
    val note: String? = null,
    /** Оно же по-украински (если не задано — как note). */
    val noteUk: String? = null,
    /**
     * Язык названий раздач: "ru" — русские трекеры; "en" — зарубежные. Зарубежным трекерам
     * русский запрос не подходит: приложение ищет на них по оригинальному названию фильма
     * (берёт его из русских результатов, например «Интерстеллар / Interstellar»).
     */
    val language: String = "ru",
) {
    /** Пояснение на языке интерфейса. */
    val displayNote: String? get() = if (Lang.isUk) noteUk ?: note else note
}

@Serializable
data class LoginDefinition(
    /** Путь формы входа, например /forum/login.php */
    val path: String,
    /**
     * Поля формы. Подстановки: {username}, {password}.
     * Пример: {"login_username": "{username}", "login_password": "{password}", "login": "Вход"}
     */
    val fields: Map<String, String>,
    /** Имя cookie, которая появляется после успешного входа. */
    val successCookie: String? = null,
    /** Селектор, который есть на странице после успешного входа (например, ссылка «Выход»). */
    val successSelector: String? = null,
    /** Селектор элемента с текстом ошибки на странице входа (неверный пароль, капча...). */
    val errorSelector: String? = null,
    /** Если на странице есть этот селектор — сайт просит капчу. */
    val captchaSelector: String? = null,
)

@Serializable
data class SearchDefinition(
    /**
     * Формат ответа: "html" — страница сайта (поля — CSS-селекторы),
     * "json" — ответ API (поля — пути к значениям через точку, например "info.sizeName").
     */
    val type: String = "html",
    /**
     * Путь поиска. Подстановки: {query} — поисковая фраза (кодируется в кодировке трекера).
     * Пример: /search/0/0/100/2/{query}
     */
    val path: String,
    /** "GET" (по умолчанию) или "POST". */
    val method: String = "GET",
    /**
     * Тело POST-запроса. Подстановка {query}: для JSON экранируется как строка JSON,
     * для формы — кодируется как параметр.
     */
    val body: String? = null,
    /** Тип тела POST-запроса. */
    val contentType: String = "application/json",
    /** Как кодировать {query}: "query" — как параметр URL (пробел = +), "path" — как часть пути (пробел = %20). */
    val queryStyle: String = "query",
    /** Кодировка поискового запроса. По умолчанию — кодировка страниц трекера. */
    val queryEncoding: String? = null,
    /** Строки с результатами: CSS-селектор (html) или путь к массиву (json, пусто — весь ответ). */
    val rows: String = "",
    val fields: ResultFields,
    /** Если на странице результатов найден этот селектор — значит, сессия истекла и нужно войти заново. */
    val loginRequiredSelector: String? = null,
)

@Serializable
data class ResultFields(
    val title: FieldRule,
    /** Ссылка на страницу раздачи. */
    val details: FieldRule? = null,
    /** Magnet-ссылка, если есть прямо в результатах. */
    val magnet: FieldRule? = null,
    /** Ссылка на .torrent-файл (может требовать вход). */
    val torrentUrl: FieldRule? = null,
    /** Размер. Понимает "1.46 GB", "746,3 МБ" и число байт. */
    val size: FieldRule? = null,
    val seeders: FieldRule? = null,
    val leechers: FieldRule? = null,
    val date: FieldRule? = null,
    /** Раздел трекера (например «Зарубежное кино (HD)»). Помогает отсеять не-видео. */
    val category: FieldRule? = null,
    /** Для сборников: с какого трекера раздача (показывается рядом с названием сборника). */
    val source: FieldRule? = null,
    /** Дополнительный текст для распознавания озвучки и качества (не показывается). */
    val extra: FieldRule? = null,
)

/**
 * Правило извлечения значения из строки результата.
 *  - selector: CSS-селектор внутри строки (пусто — сама строка);
 *    для json-источников — путь к значению через точку ("Title", "info.voices"); массив склеивается через запятую;
 *  - attr: имя атрибута (пусто — текст элемента). "abs:href" даёт абсолютную ссылку;
 *  - regex: регулярное выражение; берётся первая группа (или всё совпадение);
 *  - format: шаблон результата, {value} заменяется на найденное значение,
 *    например "/forum/dl.php?t={value}".
 */
@Serializable
data class FieldRule(
    val selector: String? = null,
    val attr: String? = null,
    val regex: String? = null,
    val format: String? = null,
)

/**
 * Способы получить ссылку для воспроизведения, если magnet-ссылки нет в результатах поиска.
 * Пробуются по порядку: сначала magnet со страницы раздачи, потом скачивание .torrent.
 */
@Serializable
data class ResolveDefinition(
    /**
     * Открыть страницу (по умолчанию — страницу раздачи) и найти magnet-ссылку или info-hash.
     * Подстановка {value} в url — значение поля details.
     */
    val pageUrl: String? = null,
    /** Взять id из ссылки на раздачу этим регулярным выражением (группа 1) и подставить в pageUrl как {id}. */
    val idRegex: String? = null,
    val magnetSelector: String? = null,
    /** Регулярное выражение для info-hash (40 hex-символов) в тексте страницы, группа 1. */
    val hashRegex: String? = null,
    /** Можно ли скачивать .torrent (поле torrentUrl), если magnet не нашёлся. */
    val allowTorrentDownload: Boolean = true,
    /**
     * Сначала пробовать скачать .torrent, а magnet — только если не вышло.
     * С .torrent движок сразу знает список файлов, и просмотр начинается быстрее.
     */
    val preferTorrentFile: Boolean = false,
)

val ConfigJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    prettyPrint = true
    encodeDefaults = false
}

fun parseTrackersConfig(text: String): TrackersConfig = ConfigJson.decodeFromString(TrackersConfig.serializer(), text)
