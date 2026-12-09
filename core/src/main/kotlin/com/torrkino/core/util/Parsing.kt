package com.torrkino.core.util

import java.util.Locale

private val sizeRegex = Regex("""(\d+(?:[.,]\d+)?)\s*(TB|TiB|ТБ|GB|GiB|ГБ|MB|MiB|МБ|KB|KiB|kB|КБ|B|Б)(?![\p{L}])""", RegexOption.IGNORE_CASE)

/**
 * Разбирает размер: "1.46 GB", "746,3 МБ", "4.37 GiB" или просто число байт ("1567890123").
 * Возвращает null, если не удалось.
 */
fun parseSize(raw: String?): Long? {
    if (raw == null) return null
    val text = raw.replace(' ', ' ').trim()
    if (text.isEmpty()) return null
    if (text.all { it.isDigit() }) return text.toLongOrNull()
    val m = sizeRegex.find(text) ?: return null
    val number = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
    val mult = when (m.groupValues[2].uppercase(Locale.ROOT)) {
        "TB", "TIB", "ТБ" -> 1024.0 * 1024 * 1024 * 1024
        "GB", "GIB", "ГБ" -> 1024.0 * 1024 * 1024
        "MB", "MIB", "МБ" -> 1024.0 * 1024
        "KB", "KIB", "КБ" -> 1024.0
        else -> 1.0
    }
    return (number * mult).toLong()
}

/** Целое число из строки: "  123 " → 123, "1 234" → 1234, "—" → null. */
fun parseIntLoose(raw: String?): Int? {
    if (raw == null) return null
    val digits = raw.filter { it.isDigit() }
    if (digits.isEmpty() || digits.length > 9) return null
    return digits.toInt()
}

/** "1.5 ГБ", "730 МБ" — для показа в интерфейсе. */
fun formatSize(bytes: Long?): String {
    if (bytes == null || bytes <= 0) return "—"
    val kb = 1024.0
    val mb = kb * 1024
    val gb = mb * 1024
    return when {
        bytes >= gb -> String.format(Locale("ru"), "%.1f ГБ", bytes / gb)
        bytes >= mb -> String.format(Locale("ru"), "%.0f МБ", bytes / mb)
        bytes >= kb -> String.format(Locale("ru"), "%.0f КБ", bytes / kb)
        else -> "$bytes Б"
    }
}

/** Скорость в байтах/с → "2.4 МБ/с". */
fun formatSpeed(bytesPerSecond: Double): String {
    val mb = bytesPerSecond / (1024.0 * 1024.0)
    return if (mb >= 1) String.format(Locale("ru"), "%.1f МБ/с", mb)
    else String.format(Locale("ru"), "%.0f КБ/с", bytesPerSecond / 1024.0)
}

private val btihRegex = Regex("""urn:btih:([A-Za-z0-9]{32,40})""", RegexOption.IGNORE_CASE)

/** info-hash из magnet-ссылки (40 hex-символов в нижнем регистре) или null. */
fun infoHashFromMagnet(magnet: String?): String? {
    if (magnet == null) return null
    val h = btihRegex.find(magnet)?.groupValues?.get(1) ?: return null
    return when (h.length) {
        40 -> h.lowercase(Locale.ROOT)
        32 -> base32ToHex(h)
        else -> null
    }
}

private fun base32ToHex(s: String): String? {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    var bits = 0
    var value = 0
    val out = StringBuilder()
    for (c in s.uppercase(Locale.ROOT)) {
        val idx = alphabet.indexOf(c)
        if (idx < 0) return null
        value = (value shl 5) or idx
        bits += 5
        if (bits >= 8) {
            bits -= 8
            out.append(String.format("%02x", (value shr bits) and 0xFF))
        }
    }
    return out.toString().takeIf { it.length == 40 }
}

/** Видеофайлы, которые имеет смысл предлагать к просмотру. */
val VIDEO_EXTENSIONS = setOf(
    "mkv", "mp4", "m4v", "avi", "mov", "ts", "m2ts", "mts", "webm", "wmv", "mpg", "mpeg", "vob", "flv", "3gp",
)

fun isVideoFile(path: String): Boolean =
    path.substringAfterLast('.', "").lowercase(Locale.ROOT) in VIDEO_EXTENSIONS

/**
 * «Естественное» сравнение строк: "Серия 2" < "Серия 10".
 */
val NaturalOrder: Comparator<String> = Comparator { a, b ->
    val ra = Regex("""\d+|\D+""").findAll(a.lowercase(Locale.ROOT)).map { it.value }.toList()
    val rb = Regex("""\d+|\D+""").findAll(b.lowercase(Locale.ROOT)).map { it.value }.toList()
    for (i in 0 until minOf(ra.size, rb.size)) {
        val x = ra[i]
        val y = rb[i]
        val cmp = if (x[0].isDigit() && y[0].isDigit()) {
            val nx = x.trimStart('0')
            val ny = y.trimStart('0')
            if (nx.length != ny.length) nx.length - ny.length else nx.compareTo(ny)
        } else {
            x.compareTo(y)
        }
        if (cmp != 0) return@Comparator cmp
    }
    ra.size - rb.size
}
