package com.torrkino.core.release

import com.torrkino.core.config.TagGroup
import com.torrkino.core.config.ReleaseTagsConfig

/** Что удалось понять из названия раздачи. */
data class ReleaseInfo(
    /** id качества из release_tags.json (2160p, 1080p, 720p, sd) или null, если не распознано. */
    val qualityId: String?,
    val qualityLabel: String?,
    val hdr: Boolean,
    val sourceId: String?,
    val sourceLabel: String?,
    /** id типов озвучки: dub, mvo, ... */
    val voiceIds: Set<String>,
    /** Найденные студии озвучки (как в словаре). */
    val studios: List<String>,
    val year: Int?,
    /** null — раздел неизвестен; true/false — по разделу трекера или по признакам в названии. */
    val isVideo: Boolean?,
)

/**
 * Разбирает название раздачи по словарям из release_tags.json.
 * Создаётся один раз на конфиг: регулярные выражения компилируются заранее.
 */
class ReleaseParser(val config: ReleaseTagsConfig) {

    private class CompiledGroup(val id: String, private val group: TagGroup, val regexes: List<Regex>) {
        /** Надпись на языке интерфейса (язык можно сменить, не перезапуская приложение). */
        val label: String get() = group.displayLabel
    }

    private fun compile(p: String): Regex? =
        runCatching { Regex(p, setOf(RegexOption.IGNORE_CASE)) }.getOrNull()

    private val qualities = config.qualities.map { g -> CompiledGroup(g.id, g, g.patterns.mapNotNull(::compile)) }
    private val sources = config.sources.map { g -> CompiledGroup(g.id, g, g.patterns.mapNotNull(::compile)) }
    private val voices = config.voices.map { g -> CompiledGroup(g.id, g, g.patterns.mapNotNull(::compile)) }
    private val hdr = config.hdr.mapNotNull(::compile)
    private val studios = config.studios.map { s ->
        val patterns = s.patterns.ifEmpty { listOf(Regex.escape(s.name)) }
        s.name to patterns.mapNotNull { compile("(?<![\\p{L}\\d])(?:$it)(?![\\p{L}\\d])") }
    }
    private val flagTokens = config.voiceFlags.mapKeys { it.key.uppercase() }
    private val videoWords = config.videoCategoryKeywords.map { it.lowercase() }
    private val nonVideoWords = config.nonVideoCategoryKeywords.map { it.lowercase() }

    private val yearRegex = Regex("""(?<!\d)(19[2-9]\d|20[0-4]\d)(?!\d)""")

    /** Сегмент между вертикальными чертами, состоящий только из коротких флагов: "| D, P |". */
    private val flagsSegment = Regex("""\|\s*([A-Za-z0-9]{1,3}(?:\s*,\s*[A-Za-z0-9]{1,3})*)\s*(?=\||$)""")

    val voiceLabels: Map<String, String> get() = config.voices.associate { it.id to it.displayLabel }
    val qualityLabels: Map<String, String> get() = config.qualities.associate { it.id to it.displayLabel }
    /** Порядок качеств: чем меньше индекс, тем выше качество. */
    val qualityOrder: Map<String, Int> = config.qualities.mapIndexed { i, g -> g.id to i }.toMap()

    fun parse(title: String, category: String? = null): ReleaseInfo {
        val quality = qualities.firstOrNull { g -> g.regexes.any { it.containsMatchIn(title) } }
        val source = sources.firstOrNull { g -> g.regexes.any { it.containsMatchIn(title) } }

        val voiceIds = LinkedHashSet<String>()
        voices.forEach { g -> if (g.regexes.any { it.containsMatchIn(title) }) voiceIds += g.id }
        flagsSegment.findAll(title).forEach { m ->
            m.groupValues[1].split(',').map { it.trim().uppercase() }.forEach { token ->
                flagTokens[token]?.let { voiceIds += it }
            }
        }

        val foundStudios = studios.filter { (_, rx) -> rx.any { it.containsMatchIn(title) } }.map { it.first }

        val year = yearRegex.findAll(title).map { it.value.toInt() }.firstOrNull()

        val isVideo = when {
            category != null && category.isNotBlank() -> {
                val c = category.lowercase()
                when {
                    nonVideoWords.any { c.contains(it) } -> false
                    videoWords.any { c.contains(it) } -> true
                    else -> if (quality != null || source != null) true else null
                }
            }
            quality != null || source != null -> true
            else -> null
        }

        return ReleaseInfo(
            qualityId = quality?.id,
            qualityLabel = quality?.label,
            hdr = hdr.any { it.containsMatchIn(title) },
            sourceId = source?.id,
            sourceLabel = source?.label,
            voiceIds = voiceIds,
            studios = foundStudios,
            year = year,
            isVideo = isVideo,
        )
    }
}
