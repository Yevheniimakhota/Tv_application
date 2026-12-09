package com.torrkino.core

import com.torrkino.core.util.genresFromTitle
import kotlin.test.Test
import kotlin.test.assertEquals

class GenresFromTitleTest {
    @Test
    fun rutrackerStyle() {
        assertEquals(
            listOf("мультфильм"),
            genresFromTitle("Большой кролик Бак / Big Buck Bunny (Sacha Goedegebure) [2008, Нидерланды, короткометражный анимационный фильм, WEB-DL 720p]"),
        )
        assertEquals(
            listOf("фантастика", "боевик", "драма", "приключения"),
            genresFromTitle("Дюна / Dune (Дени Вильнёв) [2021, США, Канада, фантастика, боевик, драма, приключения, BDRip 1080p] Dub"),
        )
        // «мелодрама» — не «драма»
        assertEquals(listOf("мелодрама", "мюзикл"), genresFromTitle("Ла-Ла Ленд / La La Land [2016, США, мелодрама, мюзикл-шоу, WEB-DL]"))
    }

    @Test
    fun onlyInsideSquareBrackets() {
        // Слово из названия фильма — не жанр; у Rutor жанров в названии нет
        assertEquals(emptyList(), genresFromTitle("Ужасы Амитивилля / The Amityville Horror (2005) BDRip 1080p | D"))
        assertEquals(emptyList(), genresFromTitle("Dune 2021 1080p WEB-DL"))
    }
}
