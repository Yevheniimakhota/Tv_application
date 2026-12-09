package com.torrkino.core.catalog

import com.torrkino.core.config.ConfigJson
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
    /** Вкладка ряда: не задано — Главная, "new" — «Новые фильмы». */
    val tab: String? = null,
    /** Продолжение списка на следующих страницах сайта (раздачи идут подряд после path). */
    val morePaths: List<String> = emptyList(),
    /** Только фильмы последних лет: год выхода ≥ текущий год − recentYears. Раздачи без года не берутся. */
    val recentYears: Int? = null,
    /** Без сериалов: раздачи с сезоном или номерами серий пропускаются. */
    val skipSeries: Boolean = false,
    /** Сколько фильмов в ряду, если нужно не maxItemsPerRow. */
    val maxItems: Int? = null,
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
