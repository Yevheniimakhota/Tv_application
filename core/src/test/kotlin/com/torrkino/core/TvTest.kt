package com.torrkino.core

import com.torrkino.core.tv.TvResolver
import com.torrkino.core.tv.TvSource
import com.torrkino.core.tv.TvSourceException
import com.torrkino.core.tv.TvStream
import com.torrkino.core.tv.parseTvConfig
import com.torrkino.core.tv.parseTvEpg
import com.torrkino.core.tv.parseTvpPlaylist
import com.torrkino.core.tv.parseYoutubeLiveVideo
import com.torrkino.core.tv.playableSources
import com.torrkino.core.tv.visibleGroups
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TvTest {
    private val configDir = File(System.getProperty("torrkino.configDir") ?: "../config")

    @Test
    fun parsesConfigAndSkipsUnknownSources() {
        val cfg = parseTvConfig(
            """
            {"version": 3, "groups": [
              {"id": "a", "title": "А", "channels": [
                {"id": "one", "name": "Один", "sources": [{"type": "hls", "url": "https://x/1.m3u8"}]},
                {"id": "two", "name": "Два", "sources": [{"type": "rtmp", "url": "rtmp://x"}]},
                {"id": "three", "name": "Три", "enabled": false, "sources": [{"type": "hls", "url": "https://x/3.m3u8"}]},
                {"id": "four", "name": "Четыре", "sources": [{"type": "tvp"}, {"type": "youtube", "channel": "UC1"}]}
              ]},
              {"id": "b", "title": "Пусто", "channels": [{"id": "five", "name": "Пять", "sources": []}]}
            ]}
            """.trimIndent(),
        )
        assertEquals(3, cfg.version)
        val groups = cfg.visibleGroups()
        assertEquals(listOf("a"), groups.map { it.id })
        assertEquals(listOf("one", "four"), groups[0].channels.map { it.id })
        // tvp без номера эфира пропускается, остаётся YouTube
        assertEquals(listOf(TvSource.Kind.YOUTUBE), groups[0].channels[1].playableSources().map { it.kind })
    }

    @Test
    fun bundledTvConfigIsValid() {
        val file = File(configDir, "tv.json")
        val cfg = parseTvConfig(file.readText())
        assertTrue(cfg.version > 0)
        val all = cfg.groups.flatMap { it.channels }
        assertEquals(all.size, all.map { it.id }.toSet().size, "id каналов должны быть разными")
        for (ch in all) {
            assertTrue(ch.playableSources().isNotEmpty(), "у канала ${ch.id} нет источников")
            assertTrue(ch.id.matches(Regex("[a-z0-9_]+")), "id ${ch.id}: только латиница, цифры и _")
            for (s in ch.sources) assertNotNull(s.kind, "${ch.id}: непонятный источник ${s.type}")
        }
        for (g in cfg.groups) assertEquals(15, g.channels.count { it.enabled }, "в группе ${g.title} должно быть 15 каналов")
    }

    @Test
    fun epgNowAndNext() {
        val epg = parseTvEpg(
            """{"generated": 1000, "channels": {
                "tvp1": [[200, 300, "Вторая"], [100, 200, "Первая"], [300, 400, "Третья"], [400, 400, "Битая"]],
                "none": []
            }}""",
        )
        assertEquals(1_000_000, epg.generatedAt)
        assertEquals(setOf("tvp1"), epg.channelIds)
        val nn = assertNotNull(epg.nowNext("tvp1", 150_000))
        assertEquals("Первая", nn.now?.title)
        assertEquals("Вторая", nn.next?.title)
        assertEquals(0.5f, nn.now!!.progress(150_000))
        // до начала программы: «сейчас» неизвестно, «далее» — первая передача
        val before = assertNotNull(epg.nowNext("tvp1", 50_000))
        assertNull(before.now)
        assertEquals("Первая", before.next?.title)
        // на стыке передач показывается новая
        assertEquals("Вторая", epg.nowNext("tvp1", 200_000)?.now?.title)
        assertNull(epg.nowNext("tvp1", 500_000))
        assertNull(epg.nowNext("other", 150_000))
    }

    @Test
    fun tvpPlaylistPrefersHls() {
        val both = parseTvpPlaylist("""{"sources":{"DASH":[{"src":"https://d/m.mpd"}],"HLS":[{"src":"https://h/m.m3u8"}]},"externalVideo":null}""")
        assertEquals(TvStream.Media("https://h/m.m3u8", dash = false), both)
        val dash = parseTvpPlaylist("""{"sources":{"DASH":[{"src":"https://d/m.mpd"}]}}""")
        assertEquals(true, dash?.dash)
        assertNull(parseTvpPlaylist("""{"code":"GEOIP_FILTER_FAILED"}"""))
        assertNull(parseTvpPlaylist("not json"))
    }

    @Test
    fun tvpResolverExplainsGeoBlock() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"code":"GEOIP_FILTER_FAILED"}"""))
        server.enqueue(MockResponse().setBody("""{"sources":{"HLS":[{"src":"https://h/live.m3u8"}]}}"""))
        server.start()
        try {
            val resolver = TvResolver(OkHttpClient(), tvpBase = server.url("/").toString().trimEnd('/'))
            val err = assertFailsWith<TvSourceException> { resolver.resolve(TvSource("tvp", product = 399697)) }
            assertTrue(err.message!!.contains("Польше"))
            val ok = resolver.resolve(TvSource("tvp", product = 399699))
            assertEquals(TvStream.Media("https://h/live.m3u8", dash = false), ok)
            val req = server.takeRequest()
            assertEquals("/api/products/399697/videos/playlist?platform=SMART_TV&videoType=LIVE", req.path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun youtubeLiveVideoFromPage() {
        val live = """<html><link rel="canonical" href="https://www.youtube.com/watch?v=AbCdEfGhIj0"> ..."isLiveNow":true..."""
        assertEquals("AbCdEfGhIj0", parseYoutubeLiveVideo(live))
        val details = """{"videoDetails":{"videoId":"ZZZZZZZZZZ1","isLive":true}}"""
        assertEquals("ZZZZZZZZZZ1", parseYoutubeLiveVideo(details))
        // канал не в эфире: YouTube отдаёт страницу канала
        assertNull(parseYoutubeLiveVideo("""<link rel="canonical" href="https://www.youtube.com/channel/UC123">"""))
    }
}
