package com.torrkino.core.live

import com.torrkino.core.TestConfigs
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.search.Credentials
import com.torrkino.core.search.LoginResult
import com.torrkino.core.search.PlaySource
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
                val res = client.search(query)
                val withSize = res.count { it.sizeBytes != null }
                val withSeeds = res.count { it.seeders != null }
                val withLink = res.count { it.magnet != null || it.torrentUrl != null || it.detailsUrl != null }
                val ok = res.isNotEmpty() && withSize * 2 >= res.size && withSeeds * 2 >= res.size && withLink == res.size
                report.appendLine(
                    "${if (ok) "✅" else "❌"} ${def.name}: найдено ${res.size}, с размером $withSize, с сидами $withSeeds, со ссылкой $withLink",
                )
                res.take(5).forEach { r ->
                    report.appendLine(
                        "     • ${r.title.take(110)} | ${formatSize(r.sizeBytes)} | S:${r.seeders} L:${r.leechers} | " +
                            "${r.info.qualityLabel} ${r.info.voiceIds} ${r.info.studios} | cat=${r.category}",
                    )
                }
                if (!ok) failures++
                // Получение торрента для первой раздачи (для трекеров без логина — только если есть magnet в строке)
                val first = res.maxByOrNull { it.seeders ?: 0 }
                if (first != null && (c != null || first.magnet != null)) {
                    val src = client.resolve(first)
                    val desc = when (src) {
                        is PlaySource.Magnet -> "magnet ${src.uri.take(60)}…"
                        is PlaySource.TorrentFile -> ".torrent ${src.bytes.size} байт"
                    }
                    report.appendLine("     → получение торрента: $desc")
                }
            } catch (e: Exception) {
                if (e.message?.contains("сайт недоступен") == true) {
                    // С серверов GitHub часть трекеров закрыта (Cloudflare, блокировки) — это не ошибка парсера
                    report.appendLine("⚠️  ${def.name}: недоступен с этого сервера — ${e.message}")
                } else {
                    failures++
                    report.appendLine("❌ ${def.name}: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }
        println("\n===== Проверка трекеров (запрос «$query») =====\n$report")
        System.getenv("GITHUB_STEP_SUMMARY")?.let { path ->
            java.io.File(path).appendText("### Проверка трекеров (запрос «$query»)\n```\n$report```\n")
        }
        if (failures > 0) fail("Есть проблемы с трекерами: $failures\n$report")
        assertTrue(true)
    }
}
