package com.torrkino.core.catalog

import com.torrkino.core.config.ConfigJson
import com.torrkino.core.util.Lang
import kotlinx.serialization.Serializable

/**
 * Витрина «Главной»: какие списки популярного брать с трекера. Файл config/catalog.json.
 * Строки раздач разбираются по правилам трекера из trackers.json (поле tracker),
 * раздачи одного фильма объединяются в одну карточку.
 */
@Serializable
data class CatalogConfig(
    /** Увеличивайте при каждом изменении файла. */
    val version: Int,
    /** id трекера из trackers.json: его зеркала и правила полей используются для списков. */
    val tracker: String = "rutor",
    /** CSS-селектор строк раздач на страницах списков. */
    val rows: String = "tr:has(a[href^='magnet:'])",
    /** Сколько фильмов в одном ряду. */
    val maxItemsPerRow: Int = 20,
    /** Раздачи с этими словами в названии не попадают на витрину (трейлеры, сборники...). */
    val excludeWords: List<String> = emptyList(),
    val sections: List<CatalogSection>,
    val details: DetailsRules = DetailsRules(),
    /** Вкладка «Категории»: жанры и разделы. */
    val categories: List<CategoryDef> = emptyList(),
    /** Даты выхода фильмов (премьера) для карточек. */
    val releaseDates: ReleaseDatesConfig = ReleaseDatesConfig(),
    /** Оценки фильмов: Кинопоиск, IMDb, Rotten Tomatoes. */
    val ratings: RatingsConfig = RatingsConfig(),
    /** Трейлеры с YouTube. */
    val trailers: TrailersConfig = TrailersConfig(),
)

@Serializable
data class CatalogSection(
    /** Постоянный идентификатор ряда. */
    val id: String,
    /** Заголовок ряда на Главной. */
    val title: String,
    /** Он же по-украински (если не задан — как title). */
    val titleUk: String? = null,
    /** Страница сайта со списком. */
    val path: String,
    /** Текст заголовка (h2) на странице, после которого идёт нужная таблица. Пусто — вся страница. */
    val header: String? = null,
    /** "movie" — фильмы (раздачи объединяются по названию и году), "series" — сериалы. */
    val kind: String = "movie",
    /** Показывать ряд на Главной. false — только как источник рекомендаций. */
    val home: Boolean = true,
    /** Не повторять фильмы, которые уже есть в рядах выше (чтобы ряды не дублировали друг друга). */
    val skipShown: Boolean = false,
    /** Вкладка ряда: не задано — Главная; иначе ряд не показывается на Главной (только в рекомендациях). */
    val tab: String? = null,
    /** Продолжение списка на следующих страницах сайта (раздачи идут подряд после path). */
    val morePaths: List<String> = emptyList(),
    /** Только фильмы последних лет: год выхода ≥ текущий год − recentYears. Раздачи без года не берутся. */
    val recentYears: Int? = null,
    /** Без сериалов: раздачи с сезоном или номерами серий пропускаются. */
    val skipSeries: Boolean = false,
    /** Сколько фильмов в ряду, если нужно не maxItemsPerRow. */
    val maxItems: Int? = null,
    /** Упорядочить фильмы по сидам (для страниц, где раздачи идут по дате). */
    val sortBySeeders: Boolean = false,
    /** Упорядочить по дате появления раздачи, от свежих (когда ряд собран из нескольких разделов сайта). */
    val sortByDate: Boolean = false,
    /** Ряд новинок: на карточках — дата выхода фильма, экранки (CAM) можно скрыть. */
    val newReleases: Boolean = false,
) {
    /** Заголовок на языке интерфейса. */
    val displayTitle: String get() = if (Lang.isUk) titleUk ?: title else title
}

/**
 * Категория на вкладке «Категории» (жанр или раздел): подборка лучших фильмов из этого файла
 * и ряды популярного с трекера. Ряды грузятся, когда категорию открыли.
 */
@Serializable
data class CategoryDef(
    /** Постоянный идентификатор (запоминается выбранная категория). */
    val id: String,
    /** Название на кнопке: «Комедии». */
    val title: String,
    val titleUk: String? = null,
    /** "movie" — фильмы, "series" — сериалы. */
    val kind: String = "movie",
    /** Заголовок ряда лучших: «Лучшие комедии». */
    val bestTitle: String? = null,
    val bestTitleUk: String? = null,
    /** Лучшие фильмы жанра, по порядку. Постер и раздачи находятся поиском на трекере по названию и году. */
    val best: List<BestFilm> = emptyList(),
    /** Ряды с трекера (как sections): популярное в этом жанре. */
    val rows: List<CatalogSection> = emptyList(),
) {
    val displayTitle: String get() = if (Lang.isUk) titleUk ?: title else title
    val displayBestTitle: String
        get() = (if (Lang.isUk) bestTitleUk ?: bestTitle else bestTitle)
            ?: ((if (Lang.isUk) "Найкращі: " else "Лучшие: ") + displayTitle.lowercase())
}

/** Фильм из подборки: русское название (как на трекерах), оригинальное и год. */
@Serializable
data class BestFilm(
    val title: String,
    val original: String? = null,
    val year: Int? = null,
)

/**
 * Где брать даты выхода фильмов: Wikidata (SPARQL) по IMDb ID или ID Кинопоиска со страницы раздачи.
 * enabled = false — на карточках только год из названия.
 */
@Serializable
data class ReleaseDatesConfig(
    val enabled: Boolean = true,
    val sparqlUrl: String = "https://query.wikidata.org/sparql",
    /** Сколько фильмов спрашивать одним запросом. */
    val batchSize: Int = 40,
)

/**
 * Откуда брать оценки фильмов (без ключей и регистрации). {id} — ID фильма, {type} — movie или series.
 * Rotten Tomatoes и недостающие ID (IMDb ↔ Кинопоиск) — из Wikidata (адрес — releaseDates.sparqlUrl).
 */
@Serializable
data class RatingsConfig(
    val enabled: Boolean = true,
    /** Оценки Кинопоиска и IMDb по ID Кинопоиска (XML). */
    val kinopoiskUrl: String = "https://rating.kinopoisk.ru/{id}.xml",
    /** Оценка IMDb по IMDb ID (JSON, поле meta.imdbRating), если Кинопоиск её не дал или недоступен. */
    val imdbUrl: String = "https://v3-cinemeta.strem.io/meta/{type}/{id}.json",
    /** Rotten Tomatoes из Wikidata (элемент Wikidata «Rotten Tomatoes» — для квалификатора «чья оценка»). */
    val wikidata: Boolean = true,
    val rottenTomatoesItem: String = "Q105584",
    /** Сколько фильмов спрашивать одновременно. */
    val parallel: Int = 4,
)

/** Как достать описание фильма со страницы раздачи. */
@Serializable
data class DetailsRules(
    /** Блок с описанием раздачи (CSS). */
    val container: String = "#details tr:first-child > td:nth-child(2)",
    /** Постер: первая картинка в блоке (CSS внутри блока). */
    val poster: String? = "img",
    /** Ссылки-жанры (CSS внутри блока). */
    val genres: String? = "a[href^='/tag/']",
    /** Регулярное выражение для описания по тексту блока (группа 1). */
    val description: String? = null,
    /** Элемент с оценкой (CSS на всей странице). */
    val rating: String? = null,
    /** Регулярное выражение оценки: группа 1 — оценка, группа 2 — число голосов. */
    val ratingRegex: String? = null,
    /** Ссылка на IMDb (CSS внутри блока). */
    val imdb: String? = null,
    /** Ссылка на Кинопоиск (CSS внутри блока). */
    val kinopoisk: String? = null,
    /** Короткие сведения: страна, режиссёр, актёры... (регулярные выражения по тексту блока). */
    val facts: List<FactRule> = emptyList(),
)

@Serializable
data class FactRule(val label: String, val regex: String)

fun parseCatalogConfig(text: String): CatalogConfig = ConfigJson.decodeFromString(CatalogConfig.serializer(), text)
