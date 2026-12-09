package com.torrkino.core

import com.torrkino.core.catalog.CatalogRow
import com.torrkino.core.config.TagGroup
import com.torrkino.core.search.SortOrder
import com.torrkino.core.util.Lang
import com.torrkino.core.util.addedLabel
import com.torrkino.core.util.factLabel
import com.torrkino.core.util.genreLabel
import com.torrkino.core.util.tr
import java.time.LocalDate
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class LangTest {
    @AfterTest
    fun reset() {
        Lang.code = Lang.RU
    }

    @Test
    fun russianByDefault() {
        assertEquals("Поиск", tr("Поиск", "Пошук"))
        assertEquals("фэнтези", genreLabel("фэнтези"))
        assertEquals("По сидам", SortOrder.SEEDERS.label)
        assertEquals("сегодня", addedLabel("09 Дек 26", LocalDate.of(2026, 12, 9)))
    }

    @Test
    fun ukrainian() {
        Lang.code = Lang.UK
        assertEquals("Пошук", tr("Поиск", "Пошук"))
        assertEquals("фентезі", genreLabel("фэнтези"))
        assertEquals("Бойовик", genreLabel("Боевик"))
        assertEquals("незнакомый", genreLabel("незнакомый"))
        assertEquals("У ролях", factLabel("В ролях"))
        assertEquals("За сідами", SortOrder.SEEDERS.label)
        val today = LocalDate.of(2026, 12, 9)
        assertEquals("сьогодні", addedLabel("09 Дек 26", today))
        assertEquals("вчора", addedLabel("08 Дек 26", today))
        assertEquals("6 груд", addedLabel("06 Дек 26", today))
        val row = CatalogRow("a", "Мультфильмы", "movie", true, emptyList(), titleUk = "Мультфільми")
        assertEquals("Мультфільми", row.displayTitle)
        // Без перевода в конфиге — как есть
        assertEquals("B", row.copy(title = "B", titleUk = null).displayTitle)
        assertEquals("Екранка", TagGroup("cam", "Экранка", emptyList(), labelUk = "Екранка").displayLabel)
        assertEquals("WEB-DL", TagGroup("webdl", "WEB-DL", emptyList()).displayLabel)
    }
}
