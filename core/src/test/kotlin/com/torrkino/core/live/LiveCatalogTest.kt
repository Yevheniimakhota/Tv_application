package com.torrkino.core.live

import com.torrkino.core.TestConfigs
import com.torrkino.core.catalog.CatalogService
import com.torrkino.core.catalog.ReleaseDateService
import com.torrkino.core.catalog.releaseKey
import com.torrkino.core.catalog.parseCatalogConfig
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.search.TrackerClient
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.fail

/** Витрина «Главной» на живом сайте: ряды находятся, у фильмов есть постеры и жанры. */
class LiveCatalogTest {
    @Test
    fun catalog() = runBlocking {
        val cfg = parseCatalogConfig(File(System.getProperty("torrkino.configDir"), "catalog.json").readText())
        val jar = PersistentCookieJar()
        val client = TrackerClient(TestConfigs.tracker(cfg.tracker), defaultHttpClient(jar), jar, { TestConfigs.parser }, { null })
        val service = CatalogService({ cfg }, { client }, { TestConfigs.parser.qualityOrder }, cacheDir = null)
        val snap = service.rows(force = true)
        val report = StringBuilder()
        report.appendLine("Ошибка: ${snap.error}")
        var problems = 0
        for (s in cfg.sections) {
            val row = snap.rows.firstOrNull { it.id == s.id }
            if (row == null) {
                // Во вкладке «Новые фильмы» ряд может быть пустым: свежих раздач этого года пока нет
                if (s.tab != null) {
                    report.appendLine("⚠ ${s.title} (${s.path}): новых фильмов не нашлось")
                    continue
                }
                problems++
                report.appendLine("❌ ${s.title} (${s.path} ${s.header ?: ""}): ряд не найден")
                continue
            }
            report.appendLine("✅ ${row.title}: ${row.items.size} — " + row.items.take(6).joinToString("; ") { "${it.title} (${it.year}) s=${it.seeders} x${it.releases}" })
        }
        val sample = snap.rows.flatMap { it.items.take(2) }.distinctBy { it.key }.take(8)
        service.loadDetails(sample, parallel = 3)
        var withPoster = 0
        var withGenres = 0
        for (it in sample) {
            val d = service.cachedDetails(it.detailsUrl)
            if (d?.posterUrl != null) withPoster++
            if (!d?.genres.isNullOrEmpty()) withGenres++
            report.appendLine(
                "   • ${it.title}: постер=${d?.posterUrl?.take(70)}, жанры=${d?.genres}, оценка=${d?.rating}/${d?.votes}, " +
                    "imdb=${d?.imdbId}, описание=${d?.description?.take(60)}, ${d?.facts?.joinToString { f -> f.label + ": " + f.value.take(30) }}",
            )
        }
        report.appendLine("С постером $withPoster из ${sample.size}, с жанрами $withGenres из ${sample.size}")
        // Похожие фильмы по названию раздачи с другого трекера
        val byTitle = service.detailsForTitle("Интерстеллар / Interstellar (Кристофер Нолан) [2014, США, BDRip 1080p]")
        report.appendLine("По названию «Интерстеллар»: ${byTitle?.first?.title} ${byTitle?.second?.genres}")

        // Даты выхода (Wikidata) для фильмов с IMDb / Кинопоиском на странице раздачи
        val dates = ReleaseDateService(defaultHttpClient(), { cfg.releaseDates }, null)
        val keys = sample.mapNotNull { service.cachedDetails(it.detailsUrl)?.releaseKey() }
        val found = dates.load(keys)
        report.appendLine("Даты выхода: найдено ${found.size} из ${keys.size} — " + sample.joinToString("; ") { i ->
            val k = service.cachedDetails(i.detailsUrl)?.releaseKey()
            "${i.title}: ${k ?: "нет ID"} → ${k?.let { found[it]?.date } ?: "—"}"
        })

        // Вкладка «Категории»: популярное по жанрам и подборки лучших
        var catProblems = 0
        for (c in cfg.categories) {
            val cat = service.category(c.id, force = true)
            if (cat.rows.isEmpty() && c.rows.isNotEmpty()) {
                catProblems++
                report.appendLine("❌ Категория ${c.title}: ${cat.error ?: "рядов нет"} (${c.rows.joinToString { it.path }})")
            } else {
                report.appendLine("✅ Категория ${c.title}: " + cat.rows.joinToString(" | ") { r ->
                    "${r.title} ${r.items.size} — " + r.items.take(4).joinToString("; ") { "${it.title} (${it.year}) s=${it.seeders}" }
                })
            }
        }
        // Подборки: по 3 первых фильма нескольких категорий ищутся на трекере
        val bestSample = cfg.categories.filter { it.best.isNotEmpty() }.take(5).flatMap { service.bestItems(it).take(3) }
        service.resolveBest(bestSample, parallel = 2)
        val resolved = cfg.categories.flatMap { service.bestItems(it) }.filter { it.key in bestSample.map { b -> b.key } }
        val resolvedCount = resolved.count { it.detailsUrl != null }
        report.appendLine("Подборки: найдено на трекере $resolvedCount из ${bestSample.size} — " +
            resolved.joinToString("; ") { "${it.title} ${it.year}: ${if (it.detailsUrl != null) "${it.bestQuality} s=${it.seeders}" else "не найден"}" })

        println("\n===== Витрина =====\n$report")
        System.getenv("GITHUB_STEP_SUMMARY")?.let { path ->
            File(path).appendText("### Витрина «Главной»\n```\n$report```\n")
        }
        if (snap.rows.isEmpty()) {
            if (snap.error?.contains("недоступен") == true) return@runBlocking // сайт закрыт с этого сервера
            fail("Витрина пуста\n$report")
        }
        if (problems > cfg.sections.size / 2 || withGenres * 2 < sample.size) fail("Проблемы с витриной\n$report")
        if (catProblems > cfg.categories.size / 2) fail("Не грузится больше половины категорий\n$report")
        if (resolvedCount * 2 < bestSample.size) fail("Фильмы подборок не находятся на трекере\n$report")
    }
}
