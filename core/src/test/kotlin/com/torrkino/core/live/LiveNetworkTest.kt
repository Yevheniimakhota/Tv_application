package com.torrkino.core.live

import com.torrkino.core.TestConfigs
import com.torrkino.core.net.CheckTarget
import com.torrkino.core.net.ConnectionChecker
import com.torrkino.core.net.DohDns
import com.torrkino.core.net.defaultHttpClient
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import kotlin.test.Test
import kotlin.test.fail

/**
 * «Защищённый DNS» на настоящих Cloudflare и Google: адреса трекеров находятся,
 * «Проверка связи» открывает сайты через обычный и через защищённый DNS.
 */
class LiveNetworkTest {
    @Test
    fun secureDnsAndConnectionCheck() = runBlocking {
        val report = StringBuilder()
        val doh = DohDns()
        val providers = doh.checkProviders()
        providers.forEach { report.appendLine("DoH ${it.provider.name}: ${if (it.ok) "✅ ${it.ms} мс" else "❌ ${it.problem}"}") }

        val hosts = TestConfigs.trackers.trackers.flatMap { d -> d.mirrors.mapNotNull { it.toHttpUrlOrNull()?.host } }.distinct()
        var resolved = 0
        for (h in hosts) {
            val viaDoh = runCatching { doh.lookup(h).map { it.hostAddress } }
            val viaSystem = runCatching { Dns.SYSTEM.lookup(h).map { it.hostAddress } }
            if (viaDoh.isSuccess) resolved++
            report.appendLine(
                "$h: DoH ${viaDoh.getOrNull()?.take(3) ?: "❌ " + viaDoh.exceptionOrNull()?.message} · " +
                    "обычный ${viaSystem.getOrNull()?.take(3) ?: "❌ " + viaSystem.exceptionOrNull()?.message}",
            )
        }

        val targets = TestConfigs.trackers.trackers.map { d ->
            CheckTarget(d.id, "Трекеры", d.name, d.mirrors.map { it.trimEnd('/') + "/" })
        }
        val results = ConnectionChecker(defaultHttpClient(), doh).check(targets)
        report.appendLine()
        for (r in results) {
            report.appendLine("${if (r.ok) "✅" else "❌"} ${r.target.name}: ${r.verdict}")
            for (u in r.urls) report.appendLine("    ${u.host}: обычный — ${u.system.label}; защищённый — ${u.secure?.label}")
        }
        println("\n===== Сеть =====\n$report")
        System.getenv("GITHUB_STEP_SUMMARY")?.let { path ->
            File(path).appendText("## Защищённый DNS и проверка связи\n\n```\n$report```\n")
        }
        if (providers.none { it.ok }) fail("Ни Cloudflare, ни Google DoH не ответили\n$report")
        if (resolved * 2 < hosts.size) fail("Защищённый DNS не нашёл больше половины адресов трекеров\n$report")
        val secureOk = results.count { r -> r.urls.any { it.secure?.ok == true } }
        if (secureOk * 2 < results.size) fail("Через защищённый DNS открывается меньше половины трекеров\n$report")
    }
}
