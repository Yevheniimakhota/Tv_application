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
    /** Языки озвучки (uk, ru), которые удалось определить. Пусто — неизвестно. */
    val languages: Set<String> = emptySet(),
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
    private val languages = config.languages.map { g -> CompiledGroup(g.id, g, g.patterns.mapNotNull(::compile)) }
    private val subtitles = config.subtitlePatterns.mapNotNull(::compile)
    private val qualifiedVoices = config.qualifiedVoicePatterns.map { (lang, ps) -> lang to ps.mapNotNull(::compile) }
    private val trackerLanguages = config.trackerLanguages.mapKeys { it.key.lowercase() }
    private val studioLanguages = config.studios.mapNotNull { s -> s.language?.let { s.name to it } }.toMap()

    /** «Озвучка (студия)»: язык студии переходит на эту озвучку — «MVO (Le Doyen)» украинская. */
    private val voiceInParens = Regex("""([\p{L}]{2,})\.?\s*\(([^)]*)\)""")
    private val videoWords = config.videoCategoryKeywords.map { it.lowercase() }
    private val nonVideoWords = config.nonVideoCategoryKeywords.map { it.lowercase() }

    private val yearRegex = Regex("""(?<!\d)(19[2-9]\d|20[0-4]\d)(?!\d)""")

    /** Сегмент между вертикальными чертами, состоящий только из коротких флагов: "| D, P |". */
    private val flagsSegment = Regex("""\|\s*([A-Za-z0-9]{1,3}(?:\s*,\s*[A-Za-z0-9]{1,3})*)\s*(?=\||$)""")

    val voiceLabels: Map<String, String> get() = config.voices.associate { it.id to it.displayLabel }
    val qualityLabels: Map<String, String> get() = config.qualities.associate { it.id to it.displayLabel }
    val languageLabels: Map<String, String> get() = config.languages.associate { it.id to it.displayLabel }
    /** Порядок качеств: чем меньше индекс, тем выше качество. */
    val qualityOrder: Map<String, Int> = config.qualities.mapIndexed { i, g -> g.id to i }.toMap()

    /**
     * tracker — трекер раздачи в сборнике (Jacred: «rutracker», «toloka»): по нему язык бывает известен сразу.
     * unmarkedVoiceLanguage — язык озвучки без пометки языка: на русскоязычных трекерах «Dub» — русский дубляж.
     */
    fun parse(
        title: String,
        category: String? = null,
        tracker: String? = null,
        unmarkedVoiceLanguage: String? = null,
    ): ReleaseInfo {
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
            languages = detectLanguages(title, foundStudios, tracker, unmarkedVoiceLanguage),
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

    private fun detectLanguages(
        title: String,
        foundStudios: List<String>,
        tracker: String?,
        unmarkedVoiceLanguage: String?,
    ): Set<String> {
        // Субтитры не в счёт: «Sub (Rus, Ukr, Eng)» — это не украинская дорожка
        val audio = subtitles.fold(title) { t, rx -> rx.replace(t, " ") }
        val langs = LinkedHashSet<String>()
        languages.forEach { g -> if (g.regexes.any { it.containsMatchIn(audio) }) langs += g.id }
        foundStudios.forEach { name -> studioLanguages[name]?.let { langs += it } }

        // Озвучка с пометкой языка («MVO (Ukr)», «Ukr Dub», «MVO (Le Doyen)») убирается,
        // чтобы по остатку понять, есть ли ещё озвучка без пометки
        var unmarked = audio
        qualifiedVoices.forEach { (lang, rxs) ->
            rxs.forEach { rx ->
                if (rx.containsMatchIn(unmarked)) {
                    langs += lang
                    unmarked = rx.replace(unmarked, " ")
                }
            }
        }
        unmarked = voiceInParens.replace(unmarked) { m ->
            val inner = m.groupValues[2]
            val lang = studios.firstOrNull { (name, rx) -> name in studioLanguages && rx.any { it.containsMatchIn(inner) } }
                ?.let { studioLanguages[it.first] }
            if (lang != null && voices.any { g -> g.regexes.any { it.containsMatchIn(m.groupValues[1]) } }) " " else m.value
        }

        val trackerLanguage = tracker?.lowercase()?.let { s -> trackerLanguages.entries.firstOrNull { s.contains(it.key) }?.value }
        if (trackerLanguage != null) {
            langs += trackerLanguage
        } else if (unmarkedVoiceLanguage != null && hasTranslation(unmarked)) {
            langs += unmarkedVoiceLanguage
        }
        return langs
    }

    /** В тексте есть перевод (не оригинальная дорожка): слово или флаг Rutor. */
    private fun hasTranslation(text: String): Boolean {
        if (voices.any { g -> g.id != ORIGINAL && g.regexes.any { it.containsMatchIn(text) } }) return true
        return flagsSegment.findAll(text).any { m ->
            m.groupValues[1].split(',').any { token -> flagTokens[token.trim().uppercase()]?.let { it != ORIGINAL } == true }
        }
    }

    private companion object {
        const val ORIGINAL = "original"
    }
}
