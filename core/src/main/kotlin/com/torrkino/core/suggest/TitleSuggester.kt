package com.torrkino.core.suggest

import com.torrkino.core.util.tr
import com.torrkino.core.net.await
import com.torrkino.core.util.normalizeTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Подсказка при вводе названия: «Агенты А» → «Агенты А.Н.К.Л. (2015)». */
data class TitleSuggestion(
    val title: String,
    val year: Int? = null,
    /** Например «сериал». */
    val note: String? = null,
) {
    val label: String
        get() = buildString {
            append(title)
            if (year != null) append(" (").append(year).append(')')
            if (note != null) append(" · ").append(note)
        }
}

/**
 * Подсказки названий фильмов и сериалов.
 *
 * Сначала — то, что уже знает приложение (витрина Главной, история просмотров),
 * затем — открытая база Wikidata (официальный бесплатный API Википедии, без ключей).
 */
class TitleSuggester(
    private val http: OkHttpClient,
    private val wikidataBase: String = "https://www.wikidata.org",
) {
    /** Подсказки из Wikidata. Ошибка сети — пустой список (подсказки необязательны). */
    suspend fun online(query: String, limit: Int = 8): List<TitleSuggestion> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.length < 2) return@withContext emptyList()
        val url = "$wikidataBase/w/api.php".toHttpUrl().newBuilder()
            .addQueryParameter("action", "wbsearchentities")
            .addQueryParameter("format", "json")
            .addQueryParameter("type", "item")
            .addQueryParameter("limit", "30")
            .addQueryParameter("language", "ru")
            .addQueryParameter("uselang", "ru")
            .addQueryParameter("search", q)
            .build()
        val req = Request.Builder().url(url)
            // Правила Wikimedia: понятное имя программы в User-Agent
            .header("User-Agent", "TorrKino-TV/1.0 (Android TV media app)")
            .get().build()
        val body = try {
            http.newCall(req).await().use { r -> if (r.isSuccessful) r.body?.string() else null }
        } catch (e: IOException) {
            null
        } ?: return@withContext emptyList()
        parseWikidataSuggestions(body).take(limit)
    }
}

private val LooseJson = Json { ignoreUnknownKeys = true; isLenient = true }

private val FILM_WORDS = listOf("фильм", "сериал", "мультфильм", "мультсериал", "аниме", "кинофильм", "телефильм", "film", "series", "anime")
private val NOT_FILM_WORDS = listOf(
    "эпизод", "сезон", "серия ", "саундтрек", "альбом", "песня", "сингл", "персонаж", "видеоигра", "компьютерная игра",
    "episode", "season", "soundtrack", "character", "video game", "список", "актёр", "актер", "актриса", "режиссёр", "режиссер",
    "франшиз", "вселенная", "вымышлен", "franchise", "universe", "fictional",
)
private val SERIES_WORDS = setOf("сериал", "мультсериал", "series")
/**
 * Описание — про фильм или сериал: слово «фильм»/«сериал» стоит раньше слов вроде «саундтрек», «эпизод», «актриса».
 * «фильм 2015 года режиссёра Гая Ричи» — да; «саундтрек к фильму», «эпизод телесериала», «актриса телесериалов» — нет.
 */
private fun describesFilm(desc: String): Boolean {
    val film = firstFilmWord(desc)?.second ?: return false
    val other = NOT_FILM_WORDS.mapNotNull { w -> desc.indexOf(w).takeIf { it >= 0 } }.minOrNull() ?: return true
    return film < other
}

/** Первое слово-тип в описании и где оно стоит: «фильм 2019 года, продолжение сериала…» → «фильм». */
private fun firstFilmWord(desc: String): Pair<String, Int>? =
    FILM_WORDS.mapNotNull { w -> desc.indexOf(w).takeIf { it >= 0 }?.let { w to it } }
        // «мультсериал» и «сериал» на одном месте: выигрывает более длинное слово, которое начинается раньше
        .minWithOrNull(compareBy<Pair<String, Int>> { it.second }.thenByDescending { it.first.length })

private val YEAR = Regex("""\b(18[89]\d|19\d{2}|20\d{2})\b""")

/** Разбор ответа wbsearchentities: только фильмы, сериалы, мультфильмы (по описанию). */
fun parseWikidataSuggestions(json: String): List<TitleSuggestion> {
    val items = runCatching { LooseJson.parseToJsonElement(json).jsonObject["search"] as? JsonArray }.getOrNull() ?: return emptyList()
    return items.mapNotNull { el ->
        val o = el as? JsonObject ?: return@mapNotNull null
        val label = o["label"]?.jsonPrimitive?.content?.trim().orEmpty()
        val desc = o["description"]?.jsonPrimitive?.content?.lowercase().orEmpty()
        if (label.isEmpty() || desc.isEmpty()) return@mapNotNull null
        // Названия понятий пишутся со строчной буквы («дюна» — песчаный холм), фильмов — с заглавной
        if (label.first().let { it.isLowerCase() && it in 'а'..'я' }) return@mapNotNull null
        if (!describesFilm(desc)) return@mapNotNull null
        val series = firstFilmWord(desc)?.first?.let { it in SERIES_WORDS } == true
        TitleSuggestion(
            title = label,
            year = YEAR.find(desc)?.value?.toInt(),
            note = if (series) tr("сериал", "серіал") else null,
        )
    }.distinctBy { normalizeTitle(it.title) + "|" + it.year }
}

/**
 * Подсказки из известных приложению названий: слова запроса — начала слов названия, по порядку.
 * «агенты а» подходит к «Агенты А.Н.К.Л.», «мстит» — к «Мстители: Финал».
 */
fun localSuggestions(query: String, known: List<TitleSuggestion>, limit: Int = 8): List<TitleSuggestion> {
    val q = normalizeTitle(query)
    if (q.length < 2) return emptyList()
    return known.asSequence()
        .map { it to normalizeTitle(it.title) }
        .filter { (_, t) -> t.startsWith(q) || t.contains(" $q") }
        .sortedBy { (_, t) -> if (t.startsWith(q)) 0 else 1 }
        .map { it.first }
        .distinctBy { normalizeTitle(it.title) + "|" + it.year }
        .take(limit)
        .toList()
}

/**
 * Объединить подсказки без повторов. Одинаковые названия с разными годами — разные фильмы
 * («Дюна» 1984 и 2021), а название без года совпадает с любым годом.
 */
fun mergeSuggestions(first: List<TitleSuggestion>, second: List<TitleSuggestion>, limit: Int = 10): List<TitleSuggestion> {
    val years = HashMap<String, MutableSet<Int?>>()
    val out = ArrayList<TitleSuggestion>()
    for (s in first + second) {
        val seen = years.getOrPut(normalizeTitle(s.title)) { mutableSetOf() }
        if (s.year in seen || (seen.isNotEmpty() && (s.year == null || null in seen))) continue
        seen += s.year
        out += s
        if (out.size >= limit) break
    }
    return out
}
