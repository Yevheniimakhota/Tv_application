package com.torrkino.core.util

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Начала названий месяцев: «мар» проверяется раньше «ма» (май, мая). */
private val MONTH_PREFIXES = listOf("янв", "фев", "мар", "апр", "ма", "июн", "июл", "авг", "сен", "окт", "ноя", "дек")
private val MONTH_SHORT = listOf("янв", "фев", "мар", "апр", "мая", "июн", "июл", "авг", "сен", "окт", "ноя", "дек")
private val MONTH_SHORT_UK = listOf("січ", "лют", "бер", "квіт", "трав", "черв", "лип", "серп", "вер", "жовт", "лист", "груд")
private val RU_DATE = Regex("""(\d{1,2})[\s ]+([А-Яа-яЁё]{3,})\.?[\s ]+(\d{2,4})""")
private val ISO_DATE = Regex("""(\d{4})-(\d{2})-(\d{2})""")

/** Дата раздачи, как её пишут трекеры: «09 Дек 26» (Rutor), «9 декабря 2026», «2026-12-09». */
fun parseTrackerDate(raw: String?): LocalDate? {
    val t = raw?.trim() ?: return null
    ISO_DATE.find(t)?.let { m ->
        return runCatching { LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }.getOrNull()
    }
    val m = RU_DATE.find(t) ?: return null
    val month = MONTH_PREFIXES.indexOfFirst { m.groupValues[2].lowercase().startsWith(it) }
    if (month < 0) return null
    val y = m.groupValues[3].toInt().let { if (it < 100) 2000 + it else it }
    return runCatching { LocalDate.of(y, month + 1, m.groupValues[1].toInt()) }.getOrNull()
}

/** Когда добавлена раздача, коротко: «сегодня», «вчера», «6 дек». null — дату не разобрать. */
fun addedLabel(raw: String?, today: LocalDate = LocalDate.now()): String? {
    val d = parseTrackerDate(raw) ?: return null
    return when (ChronoUnit.DAYS.between(d, today)) {
        0L -> tr("сегодня", "сьогодні")
        1L -> tr("вчера", "вчора")
        else -> "${d.dayOfMonth} ${(if (Lang.isUk) MONTH_SHORT_UK else MONTH_SHORT)[d.monthValue - 1]}"
    }
}

private val MONTH_NOMINATIVE_SHORT = listOf("янв", "фев", "мар", "апр", "май", "июн", "июл", "авг", "сен", "окт", "ноя", "дек")
private val MONTH_GENITIVE = listOf(
    "января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря",
)
private val MONTH_GENITIVE_UK = listOf(
    "січня", "лютого", "березня", "квітня", "травня", "червня", "липня", "серпня", "вересня", "жовтня", "листопада", "грудня",
)
private val MONTH_NOMINATIVE = listOf(
    "январь", "февраль", "март", "апрель", "май", "июнь", "июль", "август", "сентябрь", "октябрь", "ноябрь", "декабрь",
)
private val MONTH_NOMINATIVE_UK = listOf(
    "січень", "лютий", "березень", "квітень", "травень", "червень", "липень", "серпень", "вересень", "жовтень", "листопад", "грудень",
)

/**
 * Когда вышел фильм, коротко — для карточки: «фев 2026». Если известен только год — «2026».
 * month — 1..12 или null.
 */
fun releaseShortLabel(year: Int?, month: Int?): String? {
    if (year == null) return null
    if (month == null || month !in 1..12) return year.toString()
    return (if (Lang.isUk) MONTH_SHORT_UK else MONTH_NOMINATIVE_SHORT)[month - 1] + " " + year
}

/** Когда вышел фильм, полностью: «12 февраля 2026», «февраль 2026» или «2026». */
fun releaseFullLabel(year: Int?, month: Int?, day: Int?): String? {
    if (year == null) return null
    if (month == null || month !in 1..12) return year.toString()
    if (day == null) return (if (Lang.isUk) MONTH_NOMINATIVE_UK else MONTH_NOMINATIVE)[month - 1] + " " + year
    return "$day " + (if (Lang.isUk) MONTH_GENITIVE_UK else MONTH_GENITIVE)[month - 1] + " " + year
}
