package com.torrkino.core.live

import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.torrserver.EngineSettings
import com.torrkino.core.torrserver.TorrServerClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Проверка клиента движка на настоящем TorrServer и настоящей раздаче.
 * Нужны переменные окружения:
 *   TORRSERVER_URL — адрес запущенного TorrServer (например http://127.0.0.1:18090);
 *   TEST_MAGNET    — magnet-ссылка тестовой раздачи;
 *   TEST_FILE      — путь к исходному файлу раздачи (для сверки байтов).
 * Без них тест ничего не делает.
 */
class TorrServerIntegrationTest {
    @Test
    fun addPreloadStreamAndSeek() = runBlocking {
        val url = System.getenv("TORRSERVER_URL") ?: return@runBlocking println("TORRSERVER_URL не задан — пропуск")
        val magnet = System.getenv("TEST_MAGNET") ?: return@runBlocking
        val original = File(System.getenv("TEST_FILE") ?: return@runBlocking)
        val http = defaultHttpClient()
        val ts = TorrServerClient(http, url)

        assertNotNull(ts.echo(), "движок не отвечает")

        ts.applySettings(
            EngineSettings(
                cacheSize = 64L * 1024 * 1024, preloadPercent = 25, readAheadPercent = 95,
                useDisk = false, diskPath = System.getProperty("java.io.tmpdir"),
            ),
        )
        assertEquals(64L * 1024 * 1024, ts.getSettingsRaw()["CacheSize"]!!.jsonPrimitive.long)

        val added = ts.addLink(magnet, "Тестовая раздача")
        assertTrue(added.hash.length == 40, "hash: ${added.hash}")

        val status = withTimeout(60_000) {
            while (true) {
                val s = ts.get(added.hash)
                if (s != null && s.hasInfo) return@withTimeout s
                delay(300)
            }
            @Suppress("UNREACHABLE_CODE") error("")
        }
        println("Файлы: ${status.files}")
        val file = status.files.maxBy { it.length }
        assertEquals(original.length(), file.length)

        val pre = withTimeout(120_000) { ts.preload(added.hash, file.id) }
        println("Предзагрузка: ${pre.preloadedBytes}/${pre.preloadSize}, пиров ${pre.activePeers}")

        val stream = ts.streamUrl(added.hash, file.id, file.fileName)
        println("Поток: $stream")
        val raf = RandomAccessFile(original, "r")
        fun expected(from: Long, len: Int): ByteArray {
            val b = ByteArray(len)
            raf.seek(from)
            raf.readFully(b)
            return b
        }

        // Начало файла
        http.newCall(Request.Builder().url(stream).header("Range", "bytes=0-1048575").build()).execute().use { r ->
            assertEquals(206, r.code)
            assertContentEquals(expected(0, 1048576), r.body!!.bytes())
        }
        // Перемотка в середину и в конец (как делает плеер)
        for (from in listOf(file.length / 2, file.length - 300_000)) {
            val len = 200_000
            http.newCall(
                Request.Builder().url(stream).header("Range", "bytes=$from-${from + len - 1}").build(),
            ).execute().use { r ->
                assertEquals(206, r.code)
                assertContentEquals(expected(from, len), r.body!!.bytes(), "смещение $from")
            }
        }
        // Весь файл подряд
        http.newBuilder().readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).callTimeout(0, java.util.concurrent.TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url(stream).build()).execute().use { r ->
                assertEquals(200, r.code)
                val all = r.body!!.bytes()
                assertEquals(original.length(), all.size.toLong())
                assertContentEquals(original.readBytes(), all)
            }

        val after = ts.get(added.hash)!!
        println("Скорость ${after.downloadSpeed}, пиров ${after.activePeers}, загружено ${after.loadedSize}")
        ts.drop(added.hash)
        ts.remove(added.hash)
        println("OK: поток совпадает с исходным файлом")
    }
}
