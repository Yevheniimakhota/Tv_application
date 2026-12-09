package com.torrkino.core.catalog

import com.torrkino.core.util.genreLabel
import com.torrkino.core.util.tr
import com.torrkino.core.util.normalizeTitle
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/** Что пользователь смотрел — для рекомендаций. */
data class WatchedTitle(
    /** Ключ карточки (CatalogParser.itemKey). */
    val key: String,
    val title: String,
    val kind: String,
    val genres: List<String>,
    /** Когда смотрел (мс). */
    val watchedAt: Long,
)

/** Ряд рекомендаций: «Потому что вы смотрели «X»» и т. п. */
data class RecommendationRow(val title: String, val items: List<CatalogItem>)

/**
 * Рекомендации без внешних сервисов: по жанрам просмотренного.
 *  - каждому жанру из истории даётся вес; недавние просмотры весят больше (вес падает вдвое за [halfLifeDays] дней);
 *  - фильм-кандидат получает сумму весов своих жанров плюс немного за популярность (число сидов);
 *  - уже просмотренное не предлагается.
 */
class Recommender(
    private val halfLifeDays: Double = 45.0,
    private val maxItems: Int = 20,
) {
    fun recommend(
        history: List<WatchedTitle>,
        candidates: List<CatalogItem>,
        details: (CatalogItem) -> MovieDetails?,
        now: Long = System.currentTimeMillis(),
    ): List<RecommendationRow> {
        val withGenres = history.filter { it.genres.isNotEmpty() }
        if (withGenres.isEmpty()) return emptyList()

        val watchedKeys = history.map { it.key }.toSet()
        val watchedNames = history.map { normalizeTitle(it.title) }.toSet()
        val pool = candidates.distinctBy { it.key }.filter { c ->
            c.key !in watchedKeys && normalizeTitle(c.title) !in watchedNames
        }
        if (pool.isEmpty()) return emptyList()
        val genresOf = pool.associate { it.key to (details(it)?.genres ?: emptyList()) }

        // Вес жанров
        val weights = HashMap<String, Double>()
        var movieW = 0.0
        var seriesW = 0.0
        for (h in withGenres) {
            val ageDays = max(0.0, (now - h.watchedAt) / 86_400_000.0)
            val w = 0.5.pow(ageDays / halfLifeDays)
            val per = w / sqrt(h.genres.size.toDouble())
            h.genres.forEach { g -> weights[g] = (weights[g] ?: 0.0) + per }
            if (h.kind == "series") seriesW += w else movieW += w
        }
        val maxWeight = weights.values.maxOrNull() ?: return emptyList()
        val maxSeeds = pool.maxOf { it.seeders }.coerceAtLeast(1)
        val kindTotal = (movieW + seriesW).coerceAtLeast(1e-9)

        fun popularity(c: CatalogItem) = ln(1.0 + c.seeders) / ln(1.0 + maxSeeds)

        fun score(c: CatalogItem): Double {
            val g = genresOf[c.key].orEmpty()
            if (g.isEmpty()) return -1.0
            val affinity = g.sumOf { weights[it] ?: 0.0 } / (sqrt(g.size.toDouble()) * maxWeight)
            val kindPref = (if (c.kind == "series") seriesW else movieW) / kindTotal
            return 0.7 * affinity + 0.2 * popularity(c) + 0.1 * kindPref
        }

        val rows = ArrayList<RecommendationRow>()
        val main = pool.map { it to score(it) }.filter { it.second > 0.15 }
            .sortedByDescending { it.second }.map { it.first }.distinctTitles().take(maxItems)
        if (main.isNotEmpty()) rows += RecommendationRow(tr("Рекомендуем вам", "Рекомендуємо вам"), main)

        // «Потому что вы смотрели…» — для трёх последних разных просмотров
        val recent = withGenres.sortedByDescending { it.watchedAt }.distinctBy { it.key }.take(3)
        for (h in recent) {
            val need = minOf(2, h.genres.size)
            val similar = pool.mapNotNull { c ->
                val g = genresOf[c.key].orEmpty()
                val overlap = g.count { it in h.genres }
                if (overlap >= need && g.isNotEmpty()) Triple(c, overlap, popularity(c)) else null
            }.sortedWith(compareByDescending<Triple<CatalogItem, Int, Double>> { it.second }.thenByDescending { it.third })
                .map { it.first }.distinctTitles().take(maxItems)
            if (similar.size >= 3) rows += RecommendationRow(tr("Потому что вы смотрели «${h.title}»", "Бо ви дивилися «${h.title}»"), similar)
        }

        // Любимые жанры отдельными рядами
        val topGenres = weights.entries.sortedByDescending { it.value }.take(2).map { it.key }
        for (g in topGenres) {
            val items = pool.filter { g in genresOf[it.key].orEmpty() }.sortedByDescending { it.seeders }.distinctTitles().take(maxItems)
            if (items.size >= 3) rows += RecommendationRow(tr("Популярное: ", "Популярне: ") + genreLabel(g).replaceFirstChar { it.uppercase() }, items)
        }
        return rows
    }

    /** Похожие на фильм с жанрами [genres]: больше общих жанров — выше, при равенстве — популярнее. */
    fun similar(
        key: String,
        title: String,
        genres: List<String>,
        candidates: List<CatalogItem>,
        details: (CatalogItem) -> MovieDetails?,
        exclude: Set<String> = emptySet(),
    ): List<CatalogItem> {
        if (genres.isEmpty()) return emptyList()
        val need = minOf(2, genres.size)
        val name = normalizeTitle(title)
        return candidates.distinctBy { it.key }
            .filter { it.key != key && it.key !in exclude && normalizeTitle(it.title) != name }
            .mapNotNull { c ->
                val g = details(c)?.genres.orEmpty()
                val overlap = g.count { it in genres }
                if (overlap >= need) Triple(c, overlap, c.seeders) else null
            }
            .sortedWith(compareByDescending<Triple<CatalogItem, Int, Int>> { it.second }.thenByDescending { it.third })
            .map { it.first }
            .distinctTitles()
            .take(maxItems)
    }

    /**
     * Один и тот же сериал или фильм под разными годами («Рик и Морти» 2013 и сезон 2026) —
     * разные карточки, но в одном ряду достаточно одной: остаётся первая, то есть более подходящая.
     */
    private fun List<CatalogItem>.distinctTitles() = distinctBy { normalizeTitle(it.title) }
}
