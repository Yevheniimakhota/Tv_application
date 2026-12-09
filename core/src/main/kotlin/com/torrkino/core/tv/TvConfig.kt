package com.torrkino.core.tv

import com.torrkino.core.util.Lang
import com.torrkino.core.config.ConfigJson
import kotlinx.serialization.Serializable

/**
 * Список телеканалов вкладки «ТВ» (config/tv.json).
 *
 * Каналы показываются рядами по группам, в том порядке, в каком записаны в файле.
 * У канала может быть несколько источников: если первый не открылся, плеер пробует следующий.
 */
@Serializable
data class TvConfig(
    /** Увеличьте, когда меняете файл: приложение возьмёт файл с большей версией. */
    val version: Int = 0,
    /** Откуда брать телепрограмму (её собирает ежедневная проверка на GitHub). Пусто — без программы. */
    val epgUrl: String? = null,
    val groups: List<TvGroup> = emptyList(),
)

@Serializable
data class TvGroup(
    val id: String,
    /** Заголовок ряда на экране. */
    val title: String,
    val channels: List<TvChannel> = emptyList(),
    /** Заголовок по-украински (если не задан — как title). */
    val titleUk: String? = null,
) {
    val displayTitle: String get() = if (Lang.isUk) titleUk ?: title else title
}

@Serializable
data class TvChannel(
    /** Уникальный id канала (латиницей): по нему ищется телепрограмма. */
    val id: String,
    /** Название на карточке. */
    val name: String,
    /** Подпись под названием, например «новости». */
    val note: String? = null,
    /** Картинка-логотип (ссылка). Пусто — на карточке будут буквы названия. */
    val logo: String? = null,
    /** id канала в телепрограмме epgshare01 (например «TVP.1.pl»). */
    val epgId: String? = null,
    /** false — канал скрыт, но остаётся в файле. */
    val enabled: Boolean = true,
    val sources: List<TvSource> = emptyList(),
)

/**
 * Откуда смотреть канал. Поле type:
 *  - "hls"     — прямая ссылка на поток .m3u8 (поле url);
 *  - "dash"    — прямая ссылка на поток .mpd (поле url);
 *  - "tvp"     — эфир с сайта TVP (поле product — номер эфира на vod.tvp.pl);
 *  - "youtube" — официальная трансляция на YouTube (поле channel — id канала «UC…»,
 *                или поле video — id конкретного видео).
 */
@Serializable
data class TvSource(
    val type: String,
    val url: String? = null,
    val product: Long? = null,
    val channel: String? = null,
    val video: String? = null,
    /** Дополнительные HTTP-заголовки для прямых ссылок (например Referer). */
    val headers: Map<String, String> = emptyMap(),
) {
    /** Тип, который приложение умеет открывать. Неизвестные источники пропускаются. */
    val kind: Kind?
        get() = when (type.lowercase()) {
            "hls", "m3u8" -> Kind.HLS.takeIf { !url.isNullOrBlank() }
            "dash", "mpd" -> Kind.DASH.takeIf { !url.isNullOrBlank() }
            "tvp" -> Kind.TVP.takeIf { product != null }
            "youtube", "yt" -> Kind.YOUTUBE.takeIf { !channel.isNullOrBlank() || !video.isNullOrBlank() }
            else -> null
        }

    enum class Kind { HLS, DASH, TVP, YOUTUBE }
}

/** Каналы, которые можно показать: включённые и хотя бы с одним понятным источником. */
fun TvConfig.visibleGroups(): List<TvGroup> = groups
    .map { g -> g.copy(channels = g.channels.filter { it.enabled && it.playableSources().isNotEmpty() }) }
    .filter { it.channels.isNotEmpty() }

fun TvChannel.playableSources(): List<TvSource> = sources.filter { it.kind != null }

fun TvConfig.findChannel(id: String): TvChannel? = groups.asSequence().flatMap { it.channels }.firstOrNull { it.id == id }

fun parseTvConfig(text: String): TvConfig = ConfigJson.decodeFromString(TvConfig.serializer(), text)
