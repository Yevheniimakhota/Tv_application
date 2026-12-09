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
