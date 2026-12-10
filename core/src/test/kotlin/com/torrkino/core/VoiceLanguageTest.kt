package com.torrkino.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Язык озвучки по названию раздачи: украинская дорожка, русская, субтитры не в счёт. */
class VoiceLanguageTest {
    private val p = TestConfigs.parser

    private fun langs(title: String, source: String? = null, unmarked: String? = "ru") =
        p.parse(title, tracker = source, unmarkedVoiceLanguage = unmarked).languages

    @Test
    fun rutrackerDubPlusUkr() {
        assertEquals(
            setOf("uk", "ru"),
            langs("Дюна / Dune (Дени Вильнёв) [2021, США, фантастика, BDRip 1080p] Dub + MVO + Ukr + Original + Sub (Rus, Ukr, Eng)"),
        )
    }

    @Test
    fun ukrainianOnlyVoice() {
        assertEquals(setOf("uk"), langs("Фильм / Film (2023) WEB-DL 1080p | MVO (Ukr) + Original Eng"))
        assertEquals(setOf("uk"), langs("Фильм (2023) WEB-DL 1080p Ukr Dub | Sub Eng"))
        assertEquals(setOf("uk"), langs("Фильм (2023) BDRip 720p Дубляж (украинский)"))
    }

    @Test
    fun subtitlesAreNotAudio() {
        // Украинские только субтитры — дорожка русская
        assertEquals(setOf("ru"), langs("Фильм / Film [2021, WEB-DL 1080p] Dub (iTunes) + Sub (Rus, Ukr, Eng) + Original Eng"))
        assertEquals(setOf("ru"), langs("Фильм (2021) WEB-DL 1080p | D | Ukr Sub"))
        assertEquals(setOf("ru"), langs("Фильм (2021) WEB-DL 1080p Дубляж, украинские субтитры"))
    }

    @Test
    fun rutorFlags() {
        assertEquals(setOf("uk", "ru"), langs("Дюна (2021) BDRip 1080p от селезень | D, A, UKR | Лицензия"))
        assertEquals(setOf("ru"), langs("Дюна (2021) BDRip 1080p | D, P"))
        assertEquals(setOf("uk"), langs("Дюна (2021) BDRip 1080p | UKR"))
    }

    @Test
    fun ukrainianStudioAndLetters() {
        assertEquals(setOf("uk"), langs("Фильм (2024) WEB-DL 1080p | MVO (Le Doyen)"))
        assertTrue("uk" in langs("Мавка. Лісова пісня (2023) WEB-DL 1080p"))
        assertTrue("Le Doyen" in p.parse("Фильм (2024) | MVO (Le Doyen)").studios)
    }

    @Test
    fun countryUkraineIsNotLanguage() {
        // «Украина» в списке стран и «Ukraine» в названии — не язык озвучки
        assertEquals(setOf("ru"), langs("Фильм / Film [2019, Украина, Франция, драма, WEB-DL 1080p] MVO + Original"))
        assertEquals(emptySet(), langs("Winter on Fire: Ukraine's Fight for Freedom 2015 1080p", unmarked = null))
    }

    @Test
    fun tolokaThroughJacredIsUkrainian() {
        assertEquals(setOf("uk"), langs("Дюна: Частина перша / Dune: Part One (2021) BDRip 1080p", source = "toloka"))
        assertEquals(setOf("uk"), langs("Фільм (2021) 1080p Dub", source = "toloka"))
    }

    @Test
    fun unknownWithoutMarks() {
        assertEquals(emptySet(), langs("Дюна (2021) BDRip 1080p"))
        // Зарубежный трекер: «Dub» без пометки не значит русский
        assertEquals(emptySet(), langs("Dune 2021 1080p Dub", unmarked = null))
    }
}
