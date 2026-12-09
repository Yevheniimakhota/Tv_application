package com.torrkino.core.catalog

import com.torrkino.core.search.TorrentResult
import com.torrkino.core.util.normalizeTitle
import com.torrkino.core.util.splitReleaseTitle
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/** Разбор страниц трекера для витрины. Без сети — удобно проверять на сохранённых страницах. */
class CatalogParser(private val config: CatalogConfig) {

    private val exclude: List<Regex> = config.excludeWords.mapNotNull {
        runCatching { Regex("(?<![\\p{L}\\d])${Regex.escape(it)}(?![\\p{L}\\d])", RegexOption.IGNORE_CASE) }.getOrNull()
    }

    /** Часть страницы с нужным списком: таблица после заголовка с текстом header (или вся страница). */
    fun sectionRoot(doc: Document, header: String?): Element? {
        if (header.isNullOrBlank()) return doc
        val h = doc.select("h1, h2, h3, legend").firstOrNull { it.text().contains(header, ignoreCase = true) } ?: return null
        var next = h.nextElementSibling()
        while (next != null && next.tagName() !in setOf("table", "div")) {
            if (next.tagName().matches(Regex("h[1-3]"))) return null
            next = next.nextElementSibling()
        }
        return next
    }

    /**
     * Объединить раздачи одного фильма в карточку. Порядок — как на сайте (сначала популярные).
     * qualityOrder — порядок качеств из release_tags.json (0 = лучшее).
     */
    fun group(results: List<TorrentResult>, kind: String, qualityOrder: Map<String, Int>): List<CatalogItem> {
        class Acc(
            val key: String,
            var title: String,
            var original: String?,
            val year: Int?,
            var seeders: Int = 0,
            var releases: Int = 0,
            var best: TorrentResult? = null,
            var quality: String? = null,
            var added: String? = null,
            var camOnly: Boolean = true,
        )
        val map = LinkedHashMap<String, Acc>()
        for (r in results) {
            if (r.info.isVideo == false) continue
            if (exclude.any { it.containsMatchIn(r.title) }) continue
            val parts = splitReleaseTitle(r.title)
            val norm = normalizeTitle(parts.main)
            if (norm.isEmpty()) continue
            val key = itemKey(kind, parts.main, parts.year)
            val acc = map.getOrPut(key) { Acc(key, parts.main, parts.original, parts.year) }
            if (acc.original == null) acc.original = parts.original
            acc.seeders += r.seeders ?: 0
            acc.releases++
            // Списки новинок идут от свежих к старым: дата первой встреченной раздачи — самая свежая
            if (acc.added == null) acc.added = r.date
            if (r.info.sourceId != "cam") acc.camOnly = false
            if (r.detailsUrl != null && (acc.best == null || (r.seeders ?: 0) > (acc.best?.seeders ?: 0))) acc.best = r
            val q = r.info.qualityId
            if (q != null && (acc.quality == null || (qualityOrder[q] ?: 99) < (qualityOrder[acc.quality] ?: 99))) acc.quality = q
        }
        return map.values.map {
            CatalogItem(
                key = it.key,
                title = it.title,
                originalTitle = it.original,
                year = it.year,
                kind = kind,
                seeders = it.seeders,
                releases = it.releases,
                detailsUrl = it.best?.detailsUrl,
                bestQuality = it.quality,
                addedAt = it.added,
                camOnly = it.camOnly,
            )
        }
    }

    /** Описание фильма со страницы раздачи. */
    fun parseDetails(doc: Document, now: Long = System.currentTimeMillis()): MovieDetails {
        val rules = config.details
        val box = doc.selectFirst(rules.container) ?: doc.body()
        val text = textWithBreaks(box)

        val poster = rules.poster?.let { sel ->
            box.select(sel).firstOrNull { img ->
                val src = img.absUrl("src").ifEmpty { img.attr("src") }
                src.startsWith("http") && !src.endsWith(".gif", ignoreCase = true) &&
                    listOf("imdb", "kinopoisk", "/rating/").none { src.contains(it, ignoreCase = true) }
            }?.let { it.absUrl("src").ifEmpty { it.attr("src") } }
        }
        val genres = rules.genres?.let { sel ->
            box.select(sel).map { it.text().trim().lowercase() }.filter { it.isNotEmpty() && it.length < 30 }.distinct().take(6)
        } ?: emptyList()
        val description = rules.description?.let { rx -> regex(rx)?.find(text)?.groupValues?.getOrNull(1) }
            ?.let(::clean)?.take(700)

        var rating: Double? = null
        var votes: Int? = null
        rules.rating?.let { sel ->
            val t = doc.selectFirst(sel)?.text()?.let(::clean)
            val m = t?.let { s -> rules.ratingRegex?.let { regex(it)?.find(s) } }
            rating = m?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            votes = m?.groupValues?.getOrNull(2)?.toIntOrNull()
        }
        val imdb = rules.imdb?.let { sel -> box.selectFirst(sel)?.attr("href") }
            ?.let { Regex("""(tt\d{5,})""").find(it)?.groupValues?.get(1) }
        val kp = rules.kinopoisk?.let { sel -> box.selectFirst(sel)?.attr("href") }
            ?.let { Regex("""/film/(\d+)""").find(it)?.groupValues?.get(1) }
        val facts = rules.facts.mapNotNull { f ->
            regex(f.regex)?.find(text)?.groupValues?.getOrNull(1)?.let(::clean)?.takeIf { it.isNotEmpty() }
                ?.let { Fact(f.label, it.take(200)) }
        }
        return MovieDetails(
            posterUrl = poster,
            genres = genres,
            description = description,
            rating = rating,
            votes = votes,
            imdbId = imdb,
            kinopoiskId = kp,
            facts = facts,
            fetchedAt = now,
        )
    }

    private fun regex(p: String): Regex? = runCatching { Regex(p, RegexOption.IGNORE_CASE) }.getOrNull()

    private fun clean(s: String): String = s.replace(' ', ' ').replace(Regex("""[ \t]+"""), " ").trim()

    /** Текст блока, где <br> превращён в перевод строки. */
    private fun textWithBreaks(el: Element): String {
        val c = el.clone()
        c.select("br").forEach { it.after(TextNode("\n")) }
        c.select("script, style, textarea").remove()
        return c.wholeText()
    }

    companion object {
        /** Ключ карточки: тип + нормализованное название + год. */
        fun itemKey(kind: String, title: String, year: Int?): String = "$kind:${normalizeTitle(title)}:${year ?: ""}"
    }
}
