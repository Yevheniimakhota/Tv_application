package com.torrkino.core.catalog

import kotlinx.serialization.Serializable

/** Карточка фильма или сериала на витрине: все его раздачи из списка, объединённые в одну. */
@Serializable
data class CatalogItem(
    /** Ключ: тип, нормализованное название и год. Одинаков для всех раздач одного фильма. */
    val key: String,
    /** Название (русское, как на трекере). */
    val title: String,
    /** Оригинальное название латиницей, если есть. */
    val originalTitle: String? = null,
    val year: Int? = null,
    /** "movie" или "series". */
    val kind: String = "movie",
    /** Сиды всех раздач вместе — мера популярности. */
    val seeders: Int = 0,
    /** Сколько раздач этого фильма в списке. */
    val releases: Int = 1,
    /** Страница самой живой раздачи: оттуда берутся постер, жанры, описание. */
    val detailsUrl: String? = null,
    /** Лучшее качество среди раздач (1080p, 2160p...). */
    val bestQuality: String? = null,
)

/** Ряд витрины. */
@Serializable
data class CatalogRow(
    val id: String,
    val title: String,
    val kind: String,
    val home: Boolean,
    val items: List<CatalogItem>,
)

@Serializable
data class Fact(val label: String, val value: String)

/** Описание фильма со страницы раздачи. */
@Serializable
data class MovieDetails(
    val posterUrl: String? = null,
    val genres: List<String> = emptyList(),
    val description: String? = null,
    val rating: Double? = null,
    val votes: Int? = null,
    val imdbId: String? = null,
    val kinopoiskId: String? = null,
    val facts: List<Fact> = emptyList(),
    /** Когда получено (мс), для срока хранения в кэше. */
    val fetchedAt: Long = 0,
)
