package com.torrkino.core

import com.torrkino.core.config.ReleaseTagsConfig
import com.torrkino.core.config.TrackerDefinition
import com.torrkino.core.config.TrackersConfig
import com.torrkino.core.config.parseReleaseTagsConfig
import com.torrkino.core.config.parseTrackersConfig
import com.torrkino.core.release.ReleaseParser
import java.io.File

object TestConfigs {
    private val dir: File = File(System.getProperty("torrkino.configDir") ?: "../config")

    val trackers: TrackersConfig by lazy { parseTrackersConfig(File(dir, "trackers.json").readText()) }
    val tags: ReleaseTagsConfig by lazy { parseReleaseTagsConfig(File(dir, "release_tags.json").readText()) }
    val parser: ReleaseParser by lazy { ReleaseParser(tags) }

    fun tracker(id: String): TrackerDefinition = trackers.trackers.first { it.id == id }
}
