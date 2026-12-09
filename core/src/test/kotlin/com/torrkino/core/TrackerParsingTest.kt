package com.torrkino.core

import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.defaultHttpClient
import com.torrkino.core.search.TrackerClient
import org.jsoup.Jsoup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Проверка селекторов на образцах страниц. Образцы повторяют вёрстку трекеров;
 * на живых сайтах селекторы проверяет отдельный тест (live), который запускается в GitHub Actions.
 */
class TrackerParsingTest {
    private fun client(id: String): TrackerClient {
        val jar = PersistentCookieJar()
        return TrackerClient(TestConfigs.tracker(id), defaultHttpClient(jar), jar, { TestConfigs.parser }, { null })
    }

    @Test
    fun rutor() {
        val html = """
            <html><body><div id="index"><table width="100%">
            <tr class="backgr"><td>Добавлен</td><td colspan="2">Название</td><td>Размер</td><td>Пиры</td></tr>
            <tr class="gai"><td>08&nbsp;Дек&nbsp;26</td><td><a class="downgif" href="//d.rutor.info/download/1000001"><img alt="D"></a><a href="magnet:?xt=urn:btih:dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c&amp;dn=rutor.info"><img alt="M"></a>
            <a href="/torrent/1000001/test-film">Тестовый фильм / Test Film (2024) WEB-DL 1080p от Files-x | D, P | Лицензия</a></td>
            <td align="right">3&nbsp;<img alt="C"></td><td align="right">10.25&nbsp;GB</td>
            <td align="center"><span class="green"><img alt="S">&nbsp;125</span><img alt="L"><span class="red">&nbsp;7</span></td></tr>
            <tr class="tum"><td>07&nbsp;Дек&nbsp;26</td><td colspan="2"><a class="downgif" href="//d.rutor.info/download/1000002"><img alt="D"></a><a href="magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567"><img alt="M"></a>
            <a href="/torrent/1000002/test-film-4k">Тестовый фильм / Test Film (2024) WEB-DL 2160p HDR | P</a></td>
            <td align="right">45.80&nbsp;GB</td>
            <td align="center"><span class="green"><img alt="S">&nbsp;12</span><img alt="L"><span class="red">&nbsp;30</span></td></tr>
            </table></div></body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://rutor.info/search/0/0/100/2/test")
        val res = client("rutor").parseResults(doc)
        assertEquals(2, res.size)
        val a = res[0]
        assertTrue(a.title.startsWith("Тестовый фильм"))
        assertEquals("dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c", a.infoHash)
        assertEquals("https://d.rutor.info/download/1000001", a.torrentUrl)
        assertEquals("https://rutor.info/torrent/1000001/test-film", a.detailsUrl)
        assertEquals(125, a.seeders)
        assertEquals(7, a.leechers)
        assertEquals((10.25 * 1024 * 1024 * 1024).toLong(), a.sizeBytes)
        assertEquals("1080p", a.info.qualityId)
        assertEquals(setOf("dub", "mvo"), a.info.voiceIds)
        val b = res[1]
        assertEquals((45.80 * 1024 * 1024 * 1024).toLong(), b.sizeBytes)
        assertEquals(12, b.seeders)
        assertEquals("2160p", b.info.qualityId)
        assertTrue(b.info.hdr)
    }

    @Test
    fun rutracker() {
        val html = """
            <html><body><table class="forumline tablesorter" id="tor-tbl"><tbody>
            <tr id="trs-tr-6543210" class="tCenter hl-tr" data-topic_id="6543210">
              <td class="row1 t-ico"><span class="tor-icon tor-approved">√</span></td>
              <td class="row1 f-name-col"><div class="f-name"><a class="gen f ts-text" href="tracker.php?f=313">Зарубежное кино (HD Video)</a></div></td>
              <td class="row4 med tLeft t-title-col tt"><div class="wbr t-title"><a data-topic_id="6543210" class="med tLink tt-text ts-text hl-tags bold" href="viewtopic.php?t=6543210">Тестовый фильм / Test Film (Режиссёр) [2024, США, драма, BDRip 1080p] Dub + MVO (LostFilm) + Original</a></div></td>
              <td class="row1 u-name-col"><div class="wbr u-name"><a class="med ts-text" href="tracker.php?pid=1">uploader</a></div></td>
              <td class="row4 small nowrap tor-size" data-ts_text="15032385536"><a class="small tr-dl dl-stub" href="dl.php?t=6543210">14 GB ↓</a></td>
              <td class="row4 nowrap" data-ts_text="230"><b class="seedmed">230</b></td>
              <td class="row4 leechmed bold" title="Личи">12</td>
              <td class="row4 small number-format">1500</td>
              <td class="row4 small nowrap" data-ts_text="1733650000"><p>8-Дек-26</p></td>
            </tr>
            </tbody></table></body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://rutracker.org/forum/tracker.php?nm=test")
        val res = client("rutracker").parseResults(doc)
        assertEquals(1, res.size)
        val a = res[0]
        assertEquals(15032385536L, a.sizeBytes)
        assertEquals(230, a.seeders)
        assertEquals(12, a.leechers)
        assertEquals("https://rutracker.org/forum/dl.php?t=6543210", a.torrentUrl)
        assertEquals("https://rutracker.org/forum/viewtopic.php?t=6543210", a.detailsUrl)
        assertEquals("Зарубежное кино (HD Video)", a.category)
        assertEquals(true, a.info.isVideo)
        assertEquals(setOf("dub", "mvo", "original"), a.info.voiceIds)
        assertTrue("LostFilm" in a.info.studios)
    }

    @Test
    fun kinozal() {
        val html = """
            <html><body><table class="t_peer w100p"><tbody>
            <tr class="mn"><td>Кат.</td><td>Название</td><td>Ком.</td><td>Размер</td><td>Сиды</td><td>Пиры</td><td>Залит</td><td>Раздает</td></tr>
            <tr class="bg"><td class="bt"><img src="/pic/cat/6.gif" class="cat_img_r" alt=""></td>
            <td class="nam"><a href="/details.php?id=2063123" class="r1">Тестовый фильм / Test Film / 2024 / ДБ, СТ / BDRip (1080p)</a></td>
            <td class="s">5</td><td class="s">12.5 ГБ</td><td class="sl_s">54</td><td class="sl_p">3</td><td class="s">сегодня в 12:34</td><td class="sl"><a href="/userdetails.php?id=1">user</a></td></tr>
            </tbody></table></body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://kinozal.tv/browse.php?s=test")
        val res = client("kinozal").parseResults(doc)
        assertEquals(1, res.size)
        val a = res[0]
        assertEquals("https://dl.kinozal.tv/download.php?id=2063123", a.torrentUrl)
        assertEquals("https://kinozal.tv/details.php?id=2063123", a.detailsUrl)
        assertEquals((12.5 * 1024 * 1024 * 1024).toLong(), a.sizeBytes)
        assertEquals(54, a.seeders)
        assertEquals(3, a.leechers)
        assertEquals(setOf("dub"), a.info.voiceIds)
        assertEquals("1080p", a.info.qualityId)

        // info-hash со страницы get_srv_details.php
        val details = Jsoup.parse(
            "<html><body><ul><li>Инфо хеш: DD8255ECDC7CA55FB0BBF81323D87062DB1F6D1C</li></ul></body></html>",
            "https://kinozal.tv/get_srv_details.php?id=2063123&action=2",
        )
        assertEquals("dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c", client("kinozal").extractMagnet(details))
    }

    @Test
    fun nnmclub() {
        val html = """
            <html><body><table class="forumline tablesorter"><tbody>
            <tr class="prow1"><td class="pcatHead"><img alt=""></td>
            <td class="pcatHead"><a class="gen" href="tracker.php?c=14&amp;f=218">Зарубежные Фильмы (HD)</a></td>
            <td class="pcatHead"><a class="genmed topictitle" href="viewtopic.php?t=1700001"><b>Test Film / Тестовый фильм (2024) WEB-DL 720p | D</b></a></td>
            <td class="pcatHead"><a href="download.php?id=1234567" rel="nofollow"><img alt="DL"></a></td>
            <td class="pcatHead"><a href="profile.php?u=1">user</a></td>
            <td class="gensmall"><u>4404019200</u> 4.1 GB</td>
            <td class="seedmed">88</td><td class="leechmed">9</td>
            </tr></tbody></table></body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://nnmclub.to/forum/tracker.php?nm=test")
        val res = client("nnmclub").parseResults(doc)
        assertEquals(1, res.size)
        val a = res[0]
        assertEquals(4404019200L, a.sizeBytes)
        assertEquals(88, a.seeders)
        assertEquals("https://nnmclub.to/forum/download.php?id=1234567", a.torrentUrl)
        assertEquals("720p", a.info.qualityId)
        assertNotNull(a.category)
    }
}
