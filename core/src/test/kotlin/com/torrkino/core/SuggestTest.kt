package com.torrkino.core

import com.torrkino.core.suggest.TitleSuggester
import com.torrkino.core.suggest.TitleSuggestion
import com.torrkino.core.suggest.localSuggestions
import com.torrkino.core.suggest.mergeSuggestions
import com.torrkino.core.suggest.parseWikidataSuggestions
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SuggestTest {
    private val wikidata = """
        {"searchinfo":{"search":"Агенты А"},"search":[
          {"id":"Q1","label":"Агенты А.Н.К.Л.","description":"фильм 2015 года режиссёра Гая Ричи"},
          {"id":"Q2","label":"Агенты А.Н.К.Л.","description":"американский телесериал 1964—1968 годов"},
          {"id":"Q3","label":"Агенты А.Н.К.Л. (саундтрек)","description":"саундтрек к фильму 2015 года"},
          {"id":"Q4","label":"Агентство","description":"организация"},
          {"id":"Q5","label":"Агенты «Щ.И.Т.»","description":"американский телесериал"},
          {"id":"Q6","label":"Пилот","description":"эпизод телесериала «Агенты «Щ.И.Т.»»"},
          {"id":"Q7","label":"Без описания"}
        ],"success":1}
    """.trimIndent()

    @Test
    fun wikidataKeepsOnlyFilmsAndSeries() {
        val s = parseWikidataSuggestions(wikidata)
        assertEquals(
            listOf(
                TitleSuggestion("Агенты А.Н.К.Л.", 2015, null),
                TitleSuggestion("Агенты А.Н.К.Л.", 1964, "сериал"),
                TitleSuggestion("Агенты «Щ.И.Т.»", null, "сериал"),
            ),
            s,
        )
        assertEquals("Агенты А.Н.К.Л. (2015)", s[0].label)
        assertEquals("Агенты А.Н.К.Л. (1964) · сериал", s[1].label)
        assertTrue(parseWikidataSuggestions("not json").isEmpty())
    }

    @Test
    fun filmIsNotSeriesBecauseOfItsDescription() {
        val s = parseWikidataSuggestions(
            """
            {"search":[
              {"label":"Во все тяжкие","description":"Американский криминально-драматический телесериал (2008–2013)"},
              {"label":"Путь: Во все тяжкие. Фильм","description":"американский фильм 2019 года, продолжение сериала «Во все тяжкие»"},
              {"label":"Вселенная «Во все тяжкие»","description":"медиафраншиза: телесериалы и фильм"},
              {"label":"вселенная Гиллигана","description":"вымышленная вселенная телесериалов Винса Гиллигана"},
              {"label":"дюна","description":"песчаный холм, упоминается в фильме"},
              {"label":"Гравити Фолз","description":"американский мультсериал 2012 года"}
            ]}
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                TitleSuggestion("Во все тяжкие", 2008, "сериал"),
                TitleSuggestion("Путь: Во все тяжкие. Фильм", 2019, null),
                TitleSuggestion("Гравити Фолз", 2012, "сериал"),
            ),
            s,
        )
    }

    @Test
    fun localMatchesWordStarts() {
        val known = listOf(
            TitleSuggestion("Агенты А.Н.К.Л.", 2015),
            TitleSuggestion("Мстители: Финал", 2019),
            TitleSuggestion("Новые мстители", 2010),
            TitleSuggestion("Ёлки", 2010),
        )
        assertEquals(listOf("Агенты А.Н.К.Л."), localSuggestions("Агенты А", known).map { it.title })
        // начало названия — раньше, чем слово в середине
        assertEquals(listOf("Мстители: Финал", "Новые мстители"), localSuggestions("мстит", known).map { it.title })
        assertEquals(listOf("Ёлки"), localSuggestions("елки", known).map { it.title })
        assertTrue(localSuggestions("а", known).isEmpty())
    }

    @Test
    fun mergeSkipsRepeats() {
        val local = listOf(TitleSuggestion("Дюна", 2021), TitleSuggestion("Агенты А.Н.К.Л."))
        val online = listOf(
            TitleSuggestion("Дюна", 2021), TitleSuggestion("Дюна", 1984),
            TitleSuggestion("Агенты А.Н.К.Л.", 2015), TitleSuggestion("Дюна: Часть вторая", 2024),
        )
        assertEquals(
            listOf("Дюна (2021)", "Агенты А.Н.К.Л.", "Дюна (1984)", "Дюна: Часть вторая (2024)"),
            mergeSuggestions(local, online).map { it.label },
        )
    }

    @Test
    fun onlineAsksWikidata() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody(wikidata))
        server.enqueue(MockResponse().setResponseCode(500))
        server.start()
        try {
            val s = TitleSuggester(OkHttpClient(), wikidataBase = server.url("/").toString().trimEnd('/'))
            assertEquals(3, s.online("Агенты А").size)
            val req = server.takeRequest()
            assertTrue(req.path!!.startsWith("/w/api.php?action=wbsearchentities"))
            assertTrue(req.requestUrl!!.queryParameter("search") == "Агенты А")
            assertTrue(req.getHeader("User-Agent")!!.startsWith("TorrKino"))
            // ошибка сервера — просто без подсказок
            assertTrue(s.online("Агенты Б").isEmpty())
            // слишком короткий запрос — не спрашиваем
            assertTrue(s.online("А").isEmpty())
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }
}
