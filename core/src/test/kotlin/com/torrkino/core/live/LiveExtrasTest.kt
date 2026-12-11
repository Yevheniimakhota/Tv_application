package com.torrkino.core.live

import com.torrkino.core.catalog.FilmRef
import com.torrkino.core.catalog.RatingService
import com.torrkino.core.catalog.TrailerFinder
import com.torrkino.core.catalog.parseCatalogConfig
import com.torrkino.core.net.defaultHttpClient
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.fail

/** На живых сайтах: оценки фильмов (Кинопоиск, IMDb из Cinemeta, Rotten Tomatoes из Wikidata) и трейлеры с YouTube. */
class LiveExtrasTest {
    private val cfg = parseCatalogConfig(File(System.getProperty("torrkino.configDir"), "catalog.json").readText())

    @Test
    fun ratings() = runBlocking {
        val report = StringBuilder()
        val films = listOf(
            "Матрица" to FilmRef("tt0133093", "301"),
            "Интерстеллар (только IMDb)" to FilmRef("tt0816692", null),
            "Брат (только Кинопоиск)" to FilmRef(null, "41519"),
            "Во все тяжкие (сериал)" to FilmRef("tt0903747", null, series = true),
        )
        // Каждый источник по отдельности — чтобы было видно, какой не отвечает
        val onlyKp = RatingService(defaultHttpClient(), { cfg.ratings.copy(imdbUrl = "", wikidata = false) }, { cfg.releaseDates.sparqlUrl }, null)
        val onlyImdb = RatingService(defaultHttpClient(), { cfg.ratings.copy(kinopoiskUrl = "", wikidata = false) }, { cfg.releaseDates.sparqlUrl }, null)
        val onlyWiki = RatingService(defaultHttpClient(), { cfg.ratings.copy(kinopoiskUrl = "", imdbUrl = "") }, { cfg.releaseDates.sparqlUrl }, null)
        val all = RatingService(defaultHttpClient(), { cfg.ratings }, { cfg.releaseDates.sparqlUrl }, null)
        val kp = onlyKp.load(films.map { it.second })
        val imdb = onlyImdb.load(films.map { it.second })
        val wiki = onlyWiki.load(films.map { it.second })
        val res = all.load(films.map { it.second })
        val kpOk = kp.values.count { it.kp != null }
        val imdbOk = imdb.values.count { it.imdb != null }
        val rtOk = wiki.values.count { it.rt != null }
        report.appendLine("Кинопоиск (${cfg.ratings.kinopoiskUrl}): оценок $kpOk")
        report.appendLine("IMDb (${cfg.ratings.imdbUrl}): оценок $imdbOk")
        report.appendLine("Rotten Tomatoes (Wikidata ${cfg.ratings.rottenTomatoesItem}): оценок $rtOk")
        for ((name, f) in films) {
            val r = res[f.key]
            report.appendLine("  • $name: Кинопоиск ${r?.kp} (${r?.kpVotes}), IMDb ${r?.imdb} (${r?.imdbVotes}), RT ${r?.rt}%")
        }
        println("\n===== Оценки =====\n$report")
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText("### Оценки фильмов\n```\n$report```\n") }
        if (kpOk == 0) println("⚠ Кинопоиск не ответил с сервера проверки (за рубежом бывает) — IMDb берётся из Cinemeta")
        if (imdbOk == 0) fail("Cinemeta не даёт оценок IMDb\n$report")
        if (rtOk == 0) fail("Wikidata не даёт оценок Rotten Tomatoes (проверьте rottenTomatoesItem)\n$report")
        if (res.values.count { it.imdb != null } < 3) fail("Мало оценок\n$report")
    }

    @Test
    fun trailers() = runBlocking {
        val finder = TrailerFinder(defaultHttpClient(), { cfg.trailers }, null)
        val report = StringBuilder()
        val cases = listOf(
            arrayOf("Интерстеллар", "Interstellar", 2014, false, false),
            arrayOf("Интерстеллар", "Interstellar", 2014, false, true),
            arrayOf("Дюна: Часть вторая", "Dune: Part Two", 2024, false, false),
            arrayOf("Во все тяжкие", "Breaking Bad", 2008, true, false),
        )
        var answered = 0
        var found = 0
        for (c in cases) {
            val list = finder.find(c[0] as String, c[1] as String, c[2] as Int, c[3] as Boolean, c[4] as Boolean)
            if (list != null) answered++
            if (!list.isNullOrEmpty()) found++
            report.appendLine("${c[0]} ${c[2]} ${if (c[4] as Boolean) "uk" else "ru"}: " +
                (list?.joinToString("; ") { "${it.title} [${it.seconds} c] https://youtu.be/${it.videoId}" } ?: "YouTube не ответил"))
            // Первый запрос (на языке интерфейса) ничего не дал — что вообще нашёл YouTube и почему не подошло
            val q = TrailerFinder.buildQueries(cfg.trailers, c[0] as String, c[1] as String, c[2] as Int, c[3] as Boolean, c[4] as Boolean).first()
            val raw = finder.searchVideos(q)
            if (raw != null && TrailerFinder.rank(raw, listOf(c[0] as String, c[1] as String), c[2] as Int, c[4] as Boolean).isEmpty()) {
                report.appendLine("    по запросу «$q» ничего не подошло, роликов ${raw.size}: " +
                    raw.take(10).joinToString("; ") { "${it.title} [${it.seconds} c]" })
            }
        }
        println("\n===== Трейлеры =====\n$report")
        System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText("### Трейлеры с YouTube\n```\n$report```\n") }
        if (answered == 0) {
            println("⚠ YouTube не ответил с сервера проверки")
            return@runBlocking
        }
        if (found * 2 < answered) fail("Трейлеры не находятся — проверьте разбор страницы поиска YouTube\n$report")
    }
}
