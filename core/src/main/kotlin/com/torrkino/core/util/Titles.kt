package com.torrkino.core.util

/** Есть ли в строке русские (кириллические) буквы. */
fun hasCyrillic(s: String): Boolean = s.any { it in 'Ѐ'..'ӿ' }

private val nonWord = Regex("""[^\p{L}\p{Nd}]+""")

/** Для сравнения названий: нижний регистр, ё → е, только буквы и цифры через один пробел. */
fun normalizeTitle(s: String): String =
    s.lowercase().replace('ё', 'е').replace(nonWord, " ").trim()

/** Название раздачи, разобранное на части: «Русское / Original (2014) ...». */
data class TitleParts(
    /** Название до « / » (или всё название, если косой черты нет). */
    val main: String,
    /** Название латиницей после « / », если есть. */
    val original: String?,
    val year: Int?,
)

private val yearBracket = Regex("""[(\[]\s*((?:19|20)\d{2})(?!\d)""")
private val bracketed = Regex("""\([^)]*\)|\[[^\]]*]""")
private val cutAt = Regex("""\s(?:\||[A-Z]{2,}[-\s]?(?:Rip|DL|HD)\b)""")

/**
 * Разбор названий в стиле русских трекеров:
 *  - «Интерстеллар / Interstellar (2014) BDRip 1080p»;
 *  - «Интерстеллар / Interstellar (Кристофер Нолан / Christopher Nolan) [2014, США, ...]»;
 *  - «Пингвин / The Penguin [S01] (2024) WEB-DL 1080p | LostFilm»;
 *  - «Мастер и Маргарита (2024) WEB-DL».
 */
fun splitReleaseTitle(title: String): TitleParts {
    val t = title.replace(' ', ' ').trim()
    val ym = yearBracket.find(t)
    val year = ym?.groupValues?.get(1)?.toIntOrNull()
    var name = if (ym != null) t.substring(0, ym.range.first) else t
    if (ym == null) cutAt.find(name)?.let { name = name.substring(0, it.range.first) }
    name = name.replace(bracketed, " ").replace(Regex("""\s+"""), " ").trim().trimEnd('/', ' ', '-', ',')
    val parts = name.split(" / ").map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.isEmpty()) return TitleParts(t, null, year)
    val main = parts.first()
    val original = parts.drop(1).lastOrNull { !hasCyrillic(it) && it.any { c -> c in 'A'..'Z' || c in 'a'..'z' } }
    return TitleParts(main, original, year)
}

/**
 * Оригинальное название фильма по русскому запросу — из найденных раздач с названиями
 * вида «Русское / Original». Берётся название, которое чаще всего стоит рядом с запросом.
 */
fun deriveOriginalTitle(query: String, titles: List<String>): String? {
    val q = normalizeTitle(query.replace(Regex("""(?<!\d)(19|20)\d{2}(?!\d)"""), " "))
    if (q.isEmpty()) return null
    val score = HashMap<String, Int>()
    val spelling = HashMap<String, String>()
    for (title in titles) {
        val p = splitReleaseTitle(title)
        val orig = p.original ?: continue
        val main = normalizeTitle(p.main)
        val w = when {
            main == q -> 4
            main.startsWith(q) -> 2
            main.contains(q) -> 1
            else -> 0
        }
        if (w == 0) continue
        val key = normalizeTitle(orig)
        if (key.isEmpty()) continue
        score[key] = (score[key] ?: 0) + w
        spelling.putIfAbsent(key, orig)
    }
    val best = score.maxByOrNull { it.value } ?: return null
    // Более короткое название, с которого начинается лучшее («Dune» для «Dune: Part One»),
    // найдёт на зарубежных трекерах и его, и остальные части — берём его, если оно встречалось заметно часто.
    val broader = score.entries
        .filter { it.key != best.key && (best.key.startsWith(it.key + " ")) && it.value * 4 >= best.value }
        .minByOrNull { it.key.length }
    return spelling[(broader ?: best).key]
}

private val seriesMarks = Regex("""\[\s*S\d|\bS\d{1,2}E\d|сезон|сери[ия]|\[\d{1,2}x\d|\b\d{1,2}x\d{2}\b""", RegexOption.IGNORE_CASE)

/** "series" для раздач сериалов (сезоны, серии), иначе "movie". */
fun guessKind(releaseTitle: String): String = if (seriesMarks.containsMatchIn(releaseTitle)) "series" else "movie"

/** Слова жанров в описании раздачи → жанр в написании, как на страницах Rutor. */
private val genreWords: Map<String, String> = buildMap {
    fun genre(name: String, vararg forms: String) {
        forms.forEach { put(it, name) }
    }
    genre("боевик", "боевик", "боевики")
    genre("триллер", "триллер", "триллеры")
    genre("драма", "драма", "драмы")
    genre("мелодрама", "мелодрама")
    genre("комедия", "комедия", "комедии")
    genre("фантастика", "фантастика")
    genre("фэнтези", "фэнтези", "фентези")
    genre("ужасы", "ужасы", "хоррор")
    genre("детектив", "детектив", "детективы")
    genre("приключения", "приключения", "приключенческий")
    genre("криминал", "криминал", "криминальный")
    genre("военный", "военный", "военная")
    genre("история", "история", "исторический", "историческая")
    genre("биография", "биография", "биографический", "биографическая")
    genre("семейный", "семейный", "семейная")
    genre("мультфильм", "мультфильм", "мультфильмы", "мультсериал", "анимация", "анимационный", "анимационная")
    genre("аниме", "аниме")
    genre("документальный", "документальный", "документальная")
    genre("вестерн", "вестерн")
    genre("мюзикл", "мюзикл")
    genre("спорт", "спорт", "спортивный")
}

private val squareBrackets = Regex("""\[([^\]]*)]""")
private val words = Regex("""\p{L}+""")

/**
 * Жанры из названия раздачи. На RuTracker и других трекерах их пишут в квадратных скобках:
 * «… [2008, Нидерланды, короткометражный анимационный фильм, WEB-DL 720p]» → [мультфильм].
 * Берётся только текст в скобках, чтобы слово из названия фильма («Ужасы …») не стало жанром.
 */
fun genresFromTitle(releaseTitle: String): List<String> =
    squareBrackets.findAll(releaseTitle)
        .flatMap { words.findAll(it.groupValues[1].lowercase().replace('ё', 'е')) }
        .mapNotNull { genreWords[it.value] }
        .distinct()
        .toList()
