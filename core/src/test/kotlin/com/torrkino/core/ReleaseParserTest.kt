package com.torrkino.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleaseParserTest {
    private val p = TestConfigs.parser

    @Test
    fun rutorStyleTitle() {
        val r = p.parse("Дюна: Часть вторая / Dune: Part Two (2024) WEB-DL 1080p от селезень | D, P, A | Лицензия")
        assertEquals("1080p", r.qualityId)
        assertEquals("webdl", r.sourceId)
        assertEquals(setOf("dub", "mvo", "avo"), r.voiceIds)
        assertEquals(2024, r.year)
        assertEquals(true, r.isVideo)
    }

    @Test
    fun rutrackerStyleTitle() {
        val r = p.parse(
            "Дюна: Часть вторая / Dune: Part Two (Дени Вильнёв / Denis Villeneuve) [2024, США, фантастика, " +
                "WEB-DL 2160p, HDR10, Dolby Vision] Dub (Мосфильм-Мастер) + MVO (HDRezka Studio) + Original + Sub (Rus, Eng)",
            "Зарубежное кино (UHD Video)",
        )
        assertEquals("2160p", r.qualityId)
        assertTrue(r.hdr)
        assertEquals(setOf("dub", "mvo", "original"), r.voiceIds)
        assertTrue("Мосфильм-Мастер" in r.studios, r.studios.toString())
        assertTrue("HDRezka" in r.studios, r.studios.toString())
        assertEquals(true, r.isVideo)
    }

    @Test
    fun kinozalStyleTitle() {
        val r = p.parse("Пингвин (1 сезон: 1-8 серии из 8) / The Penguin / 2024 / ПМ (LostFilm), ПД, СТ / WEB-DL (1080p)")
        assertEquals("1080p", r.qualityId)
        assertTrue("mvo" in r.voiceIds)
        assertTrue("dvo" in r.voiceIds)
        assertTrue("LostFilm" in r.studios)
    }

    @Test
    fun lowercasePrepositionIsNotVoiceCode() {
        // "по" в нижнем регистре не должно считаться кодом «ПО» (одноголосый)
        val r = p.parse("Фильм по мотивам романа (2010) DVDRip")
        assertFalse("vo" in r.voiceIds)
        assertEquals("sd", r.qualityId)
        assertEquals("dvd", r.sourceId)
    }

    @Test
    fun cyrillicIgnoreCase() {
        val r = p.parse("Фильм (2020) BDRip 720p ДУБЛЯЖ")
        assertTrue("dub" in r.voiceIds)
        assertEquals("720p", r.qualityId)
        assertEquals("bdrip", r.sourceId)
    }

    @Test
    fun webDlRipIsNotWebDl() {
        val r = p.parse("Фильм (2021) WEB-DLRip-AVC | P")
        assertEquals("webrip", r.sourceId)
        assertEquals("sd", r.qualityId)
        assertEquals(setOf("mvo"), r.voiceIds)
    }

    @Test
    fun nonVideoCategory() {
        val r = p.parse("Hans Zimmer - Dune (Original Motion Picture Soundtrack) 2021 FLAC", "Саундтреки (lossless)")
        assertEquals(false, r.isVideo)
    }

    @Test
    fun unknownTitle() {
        val r = p.parse("Какая-то раздача")
        assertNull(r.qualityId)
        assertNull(r.isVideo)
        assertTrue(r.voiceIds.isEmpty())
    }

    @Test
    fun camRipDetected() {
        val r = p.parse("Новый фильм (2025) CAMRip | L")
        assertEquals("cam", r.sourceId)
        assertEquals(setOf("amateur"), r.voiceIds)
    }
}
