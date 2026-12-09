package com.torrkino.core.config

import com.torrkino.core.util.Lang
import kotlinx.serialization.Serializable

/**
 * Словари для разбора названий раздач. Файл config/release_tags.json.
 * Все шаблоны — регулярные выражения без учёта регистра.
 */
@Serializable
data class ReleaseTagsConfig(
    val version: Int,
    /** Качество по убыванию: первое совпавшее выигрывает. */
    val qualities: List<TagGroup>,
    /** Признаки HDR / Dolby Vision. */
    val hdr: List<String> = emptyList(),
    /** Источник видео (BDRemux, WEB-DL, CAMRip, ...). Первое совпавшее выигрывает. */
    val sources: List<TagGroup> = emptyList(),
    /** Типы озвучки: может совпасть несколько. */
    val voices: List<TagGroup>,
    /**
     * Короткие флаги Rutor в конце названия: "... | D, P | Лицензия".
     * Ключ — флаг, значение — id из voices.
     */
    val voiceFlags: Map<String, String> = emptyMap(),
    /** Студии озвучки. name — как показывать, patterns — как искать в названии. */
    val studios: List<StudioDef> = emptyList(),
    /** Слова в разделе трекера, по которым раздача считается видео. */
    val videoCategoryKeywords: List<String> = emptyList(),
    /** Слова в разделе трекера, по которым раздача точно НЕ видео (музыка, книги, игры...). */
    val nonVideoCategoryKeywords: List<String> = emptyList(),
)

@Serializable
data class TagGroup(
    val id: String,
    val label: String,
    val patterns: List<String>,
    /** Надпись по-украински (если не задана — как label). */
    val labelUk: String? = null,
) {
    /** Надпись на языке интерфейса. */
    val displayLabel: String get() = if (Lang.isUk) labelUk ?: label else label
}

@Serializable
data class StudioDef(
    val name: String,
    val patterns: List<String> = emptyList(),
)

fun parseReleaseTagsConfig(text: String): ReleaseTagsConfig =
    ConfigJson.decodeFromString(ReleaseTagsConfig.serializer(), text)
