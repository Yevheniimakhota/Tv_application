package com.torrkino.core.tv

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Передача в телепрограмме. Время — в миллисекундах (UTC). */
data class EpgProgramme(val start: Long, val end: Long, val title: String) {
    fun isOn(now: Long) = now in start until end

    /** Сколько прошло, от 0 до 1. */
    fun progress(now: Long): Float =
        if (end <= start) 0f else ((now - start).toFloat() / (end - start)).coerceIn(0f, 1f)
}

/** Что идёт сейчас и что будет следом. */
data class NowNext(val now: EpgProgramme?, val next: EpgProgramme?)

/**
 * Телепрограмма всех каналов. Файл epg.json собирает ежедневная проверка на GitHub:
 *
 * {"generated": 1765270000, "channels": {"tvp1": [[начало, конец, "название"], ...]}}
 *
 * Время в файле — в секундах (UTC), ключи — id каналов из tv.json.
 */
class TvEpg(val generatedAt: Long, private val byChannel: Map<String, List<EpgProgramme>>) {
    val channelIds: Set<String> get() = byChannel.keys

    fun programmes(channelId: String): List<EpgProgramme> = byChannel[channelId].orEmpty()

    fun nowNext(channelId: String, now: Long): NowNext? {
        val list = byChannel[channelId] ?: return null
        val idx = list.indexOfFirst { it.end > now }
        if (idx < 0) return null
        val first = list[idx]
        return if (first.start <= now) NowNext(first, list.getOrNull(idx + 1)) else NowNext(null, first)
    }

    companion object {
        val EMPTY = TvEpg(0, emptyMap())
    }
}

private val EpgJson = Json { ignoreUnknownKeys = true; isLenient = true }

/** Разобрать epg.json. Испорченные записи пропускаются, передачи сортируются по времени. */
fun parseTvEpg(text: String): TvEpg {
    val root = EpgJson.parseToJsonElement(text).jsonObject
    val generated = root["generated"]?.jsonPrimitive?.longOrNull ?: 0L
    val channels = (root["channels"] as? JsonObject).orEmpty().mapValues { (_, value) ->
        (value as? JsonArray).orEmpty().mapNotNull { item ->
            val a = runCatching { item.jsonArray }.getOrNull() ?: return@mapNotNull null
            val start = a.getOrNull(0)?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val end = a.getOrNull(1)?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val title = a.getOrNull(2)?.jsonPrimitive?.content?.trim().orEmpty()
            if (end <= start || title.isEmpty()) null else EpgProgramme(start * 1000, end * 1000, title)
        }.sortedBy { it.start }
    }.filterValues { it.isNotEmpty() }
    return TvEpg(generated * 1000, channels)
}
