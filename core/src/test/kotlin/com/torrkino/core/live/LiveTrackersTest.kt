package com.torrkino.core.live

import com.torrkino.core.TestConfigs
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.search.CloudflareChallengeException
import com.torrkino.core.search.Credentials
import com.torrkino.core.search.LoginResult
import com.torrkino.core.search.PlaySource
import com.torrkino.core.search.SearchService
import com.torrkino.core.search.TrackerClient
import com.torrkino.core.util.formatSize
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Проверка парсеров на живых сайтах. Запуск: ./gradlew :core:liveTest
 * Логины для трекеров берутся из переменных окружения TRACKER_<ID>_USER / TRACKER_<ID>_PASS
 * (в GitHub — из секретов репозитория). Без логина трекер, которому он нужен, пропускается.
 */
class LiveTrackersTest {
    private val query = System.getenv("LIVE_QUERY") ?: "Дюна"

    private fun creds(id: String): Credentials? {
        val u = System.getenv("TRACKER_${id.uppercase()}_USER")?.takeIf { it.isNotBlank() } ?: return null
        val p = System.getenv("TRACKER_${id.uppercase()}_PASS")?.takeIf { it.isNotBlank() } ?: return null
        return Credentials(u, p)
    }

    @Test
    fun allTrackers() = runBlocking {
        val report = StringBuilder()
        var failures = 0
        for (def in TestConfigs.trackers.trackers) {
            val c = creds(def.id)
            if (def.requiresLogin && c == null) {
                report.appendLine("⏭  ${def.name}: пропущен (нет логина в секретах)")
                continue
            }
            val jar = PersistentCookieJar()
            val client = TrackerClient(def, defaultHttpClient(jar), jar, { TestConfigs.parser }, { c })
            try {
                if (c != null) {
                    val lr = client.login(c)
                    report.appendLine("   ${def.name}: вход — $lr")
                    if (lr is LoginResult.Failure) failures++
                }
                val q = def.testQuery ?: query
                val res = client.search(q)
                val withSize = res.count { it.sizeBytes != null }
                val withSeeds = res.count { it.seeders != null }
                val withLink = res.count { it.magnet != null || it.torrentUrl != null || it.detailsUrl != null }
                val ok = res.isNotEmpty() && withSize * 2 >= res.size && withSeeds * 2 >= res.size && withLink == res.size
                report.appendLine(
                    "${if (ok) "✅" else "❌"} ${def.name} («$q»): найдено ${res.size}, с размером $withSize, с сидами $withSeeds, " +
                        "со ссылкой $withLink, сидов всего ${res.sumOf { it.seeders ?: 0 }}, максимум ${res.maxOfOrNull { it.seeders ?: 0 }}",
                )
                res.take(5).forEach { r ->
                    report.appendLine(
                        "     • ${r.title.take(110)} | ${formatSize(r.sizeBytes)} | S:${r.seeders} L:${r.leechers} | " +
                            "${r.info.qualityLabel} ${r.info.voiceIds} ${r.info.studios} язык=${r.info.languages} | cat=${r.category}",
                    )
                }
                val byLanguage = res.flatMap { it.info.languages }.groupingBy { it }.eachCount()
                report.appendLine("     язык озвучки: $byLanguage, не определён — ${res.count { it.info.languages.isEmpty() }}")
                if (!ok) failures++
                // Получение торрента для самой живой раздачи (у трекеров, где для этого нужен вход, — только с логином)
                val first = res.maxByOrNull { it.seeders ?: 0 }
                if (first != null && (c != null || !def.requiresLogin)) {
                    try {
                        val desc = when (val src = client.resolve(first)) {
                            is PlaySource.Magnet -> "magnet ${src.uri.take(60)}…"
                            is PlaySource.TorrentFile -> ".torrent ${src.bytes.size} байт"
                        }
                        report.appendLine("     → получение торрента: $desc")
                    } catch (e: Exception) {
                        report.appendLine("     ⚠ получение торрента без входа не удалось: ${e.message}")
                    }
                }
            } catch (e: Exception) {
                if (e.message?.contains("сайт недоступен") == true || e is CloudflareChallengeException) {
                    // С серверов GitHub часть трекеров закрыта (Cloudflare, блокировки) — это не ошибка парсера.
                    // Проверку браузера на ТВ проходит встроенный браузер, здесь его нет.
                    report.appendLine("⚠️  ${def.name}: недоступен с этого сервера — ${e.message}")
                } else {
                    failures++
                    report.appendLine("❌ ${def.name}: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }
        // Общий поиск по-русски: зарубежные трекеры должны получить английское название
        try {
            val clients = TestConfigs.trackers.trackers.filter { it.enabled && !it.requiresLogin }.map { def ->
                val jar = PersistentCookieJar()
                TrackerClient(def, defaultHttpClient(jar), jar, { TestConfigs.parser }, { null })
            }
            val out = SearchService({ clients }).search(query, null)
            report.appendLine()
            report.appendLine("Общий поиск «$query»: ${out.results.size} раздач, англ. название: ${out.foreignQuery}")
            out.statuses.forEach { st ->
                report.appendLine("   ${st.trackerName}: ${st.found} ${st.error ?: ""} ${st.note ?: ""}")
            }
            if (out.foreignQuery == null) report.appendLine("⚠️  не нашлось английского названия")
        } catch (e: Exception) {
            report.appendLine("❌ общий поиск: ${e.javaClass.simpleName}: ${e.message}")
            failures++
        }
        println("\n===== Проверка трекеров (запрос «$query») =====\n$report")
        System.getenv("GITHUB_STEP_SUMMARY")?.let { path ->
            java.io.File(path).appendText("### Проверка трекеров (запрос «$query»)\n```\n$report```\n")
        }
        if (failures > 0) fail("Есть проблемы с трекерами: $failures\n$report")
        assertTrue(true)
    }
}
