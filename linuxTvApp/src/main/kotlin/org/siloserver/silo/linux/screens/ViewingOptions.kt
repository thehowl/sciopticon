package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import org.siloserver.silo.domain.player.BufferingQualityMode
import org.siloserver.silo.domain.player.IntroSkipMode
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.playback.VideoSizing
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.playback.formatPlaybackQualityBitrate
import org.siloserver.silo.model.settings.NextEpisodeMode
import org.siloserver.silo.model.settings.PlaybackSettingsKeys as Keys
import org.siloserver.silo.model.settings.QualityChoices
import org.siloserver.silo.model.settings.SettingKeys
import org.siloserver.silo.model.settings.ThemeMusicMode

private fun BufferingQualityMode.label() = when (this) {
    BufferingQualityMode.NEVER -> "Never"
    BufferingQualityMode.ASK -> "Ask first"
    BufferingQualityMode.ALWAYS -> "Automatically"
}

internal fun IntroSkipMode.label() = when (this) {
    IntroSkipMode.NEVER -> "Never"
    IntroSkipMode.ASK -> "Ask to skip"
    IntroSkipMode.ALWAYS -> "Skip automatically"
}

private fun NextEpisodeMode.label() = if (this == NextEpisodeMode.AutoPlay) "Auto-play" else name
private fun seconds(value: Int, zero: String) = if (value == 0) zero else "$value seconds"
private fun limit(value: Int) = if (value == 0) "Never" else "After $value autoplay starts"
private val intervals = mapOf(
    SettingKeys.PLAYER_VIDEO_SKIP_BACK_SECONDS to "Video · Skip back",
    SettingKeys.PLAYER_VIDEO_SKIP_FORWARD_SECONDS to "Video · Skip forward",
    SettingKeys.PLAYER_AUDIOBOOK_SKIP_BACK_SECONDS to "Audiobooks · Skip back",
    SettingKeys.PLAYER_AUDIOBOOK_SKIP_FORWARD_SECONDS to "Audiobooks · Skip forward",
)
private fun resolution(value: String) = when (value) {
    "auto" -> "Auto"
    "2160p" -> "4K (2160p)"
    else -> value
}
private fun bitrate(kbps: Int?) = when {
    kbps == null -> "No limit"
    kbps % 100 != 0 -> "$kbps kbps"
    else -> formatPlaybackQualityBitrate(kbps) ?: "No limit"
}

@Composable
internal fun TapIntervalPicker(app: SiloAppState, key: String, onBack: () -> Unit) {
    val settings = app.viewing
    val selected = settings.tapSeconds(key)
    val times = settings.tapChoices(key)
    val profile = settings.supports(key)
    val choices = buildList {
        for (time in times) {
            add(TvOption("$time seconds" + if (selected == time) "    ·    Selected" else "") {
                settings.saveTap(key, time)
                onBack()
            })
        }
        if (profile) add(TvOption("Clear profile setting") { settings.saveTap(key, null); onBack() })
    }
    TvOptionList(intervals.getValue(key), choices, onBack,
        if (profile) "Changes taps for this profile across devices. Holding still moves smoothly."
        else "Changes audiobook taps for this profile on this device. Holding still moves smoothly.",
        focus = remember(key) { mutableIntStateOf(times.indexOf(selected).coerceAtLeast(0)) })
}

private enum class ChangeStep { Confirm, Saving, Done }

@Composable
internal fun ViewingOptions(app: SiloAppState, onBack: () -> Unit) {
    val settings = app.viewing
    val focus = remember { mutableIntStateOf(0) }
    var picker by remember { mutableStateOf<String?>(null) }
    var reset by remember { mutableStateOf<ChangeStep?>(null) }
    val key = picker
    LaunchedEffect(Unit) { app.trace("viewing-options") }
    val savedTaps = if (settings.showAudio) settings.savedAudiobookTaps else emptyMap()
    var importing by remember { mutableStateOf<ChangeStep?>(null) }
    if (importing == ChangeStep.Confirm) {
        val changes = savedTaps.entries.joinToString("\n") { (id, seconds) ->
            val direction = if (id == SettingKeys.PLAYER_AUDIOBOOK_SKIP_BACK_SECONDS) "Skip back" else "Skip forward"
            "$direction: ${settings.tapSeconds(id)}s → ${seconds}s"
        }
        TvOptionList("Use saved skips?", listOf(
            TvOption("Cancel") { importing = null },
            TvOption("Apply to profile") {
                importing = ChangeStep.Saving
                settings.importAudiobookTaps()
            },
        ), { importing = null },
            "Copy this device’s saved audiobook skips to your profile on all devices.\n\n$changes")
        return
    }
    if (reset == ChangeStep.Confirm) {
        TvOptionList("Reset playback on this device?", listOf(
            TvOption("Cancel") { reset = null },
            TvOption("Reset playback") {
                settings.resetPlayback()
                reset = ChangeStep.Saving
            },
        ), { reset = null },
            "Restore playback defaults for this profile here. Subtitles, theme music and other devices stay as they are.")
        return
    }
    if (key == Keys.AutoPlayNext || key == Keys.ThemeMusicEnabled) {
        val episodes = key == Keys.AutoPlayNext
        val canDisable = settings.supports(Keys.NextUpEnabled)
        val selected = if (episodes) settings.nextEpisode.ordinal else settings.themeMusic.ordinal
        val choices = buildList {
            fun option(label: String, save: () -> Unit) {
                add(TvOption(label + if (size == selected) "    ·    Selected" else "") {
                    save()
                    picker = null
                })
            }
            if (episodes) {
                for (mode in NextEpisodeMode.entries) {
                    if (mode != NextEpisodeMode.Off || canDisable) option(mode.label()) { settings.setNextEpisode(mode) }
                }
            } else {
                for (mode in ThemeMusicMode.entries) option(mode.name) { settings.setThemeMusic(mode) }
            }
            if (settings.modeOverridden(key)) option("Use profile setting") { settings.clearMode(key) }
        }
        val hint = if (episodes) "Auto-play starts the next episode after a countdown. Ask waits for you to choose." +
            if (canDisable) " Off closes the player when an episode ends. You can still open Up Next yourself." else ""
        else "Choose whether a title’s theme plays once or repeats while you’re on its page."
        TvOptionList(if (episodes) "Next episode" else "Theme music", choices, { picker = null }, hint,
            focus = remember(key) { mutableIntStateOf(selected) })
        return
    }
    if (key == Keys.VideoGravity) {
        val current = settings.videoSizing
        val choices = VideoSizing.entries.map { mode ->
            TvOption(mode.name + if (mode == current) "    ·    Selected" else "") {
                settings.save(key, JsonPrimitive(mode.wire))
                picker = null
            }
        }
        TvOptionList("Default video sizing", choices, { picker = null },
            "Fit shows the whole picture. Zoom crops the edges. Stretch fills the screen by changing the picture’s shape.",
            focus = remember { mutableIntStateOf(current.ordinal) })
        return
    }
    if (key == Keys.BufferingQualityMode) {
        val choices = BufferingQualityMode.entries.map { mode ->
            TvOption(mode.label() + if (mode == settings.bufferingMode) "    ·    Selected" else "") {
                settings.save(key, JsonPrimitive(mode.wireValue))
                picker = null
            }
        } + if (settings.overridden(key)) listOf(TvOption("Use profile setting") {
            settings.save(key, null)
            picker = null
        }) else emptyList()
        TvOptionList("Lower quality if video stutters", choices, { picker = null },
            "Choose how Auto handles repeated buffering or dropped frames. You’ll always be asked before a manual quality is lowered.",
            focus = remember { mutableIntStateOf(settings.bufferingMode.ordinal) })
        return
    }
    if (key != null && key in intervals) {
        TapIntervalPicker(app, key) { picker = null }
        return
    }
    if (key == Keys.PreferredQuality || key == Keys.MaxBitrateKbps) {
        val ceiling = key == Keys.PreferredQuality
        // A missing override inherits the profile. JSON null pins "No limit"
        // on this device even when the profile has a bitrate ceiling.
        val current = when {
            !settings.overridden(key) -> null
            ceiling -> JsonPrimitive(settings.resolution)
            else -> JsonPrimitive(settings.bitrate)
        }
        val choices = buildList<Pair<String, JsonPrimitive?>> {
            add("Use profile setting" to null)
            if (ceiling) {
                QualityChoices.RESOLUTIONS.forEach { add(resolution(it.value) to JsonPrimitive(it.value)) }
            } else {
                QualityChoices.bitrateChoices(settings.bitrate).forEach {
                    add(bitrate(it.value) to JsonPrimitive(it.value))
                }
            }
        }
        val options = choices.map { (label, value) ->
            TvOption(label + if (value == current) "    ·    Selected" else "") {
                if (value != current) settings.save(key, value)
                picker = null
            }
        }
        TvOptionList(if (ceiling) "Maximum resolution" else "Maximum bitrate", options, { picker = null },
            if (ceiling) "Auto prefers an original that fits your screen and connection. Larger videos can scale down on this device."
            else "Choose a bitrate limit for new videos on this device, or follow the profile’s setting.",
            focus = remember(key) { mutableIntStateOf(choices.indexOfFirst { it.second == current }.coerceAtLeast(0)) })
        return
    }
    if (key == Keys.PassOutThreshold) {
        val current = settings.autoplayLimit
        val counts = (listOf(0, 2, 3, 4, 5) + current).distinct().sorted()
        TvOptionList("Ask if I’m still watching", counts.map { count ->
            TvOption(limit(count) + if (count == current) "    ·    Selected" else "") {
                settings.saveLimit(count)
                picker = null
            }
        }, { picker = null }, "Any playback control resets the count on this device.",
            focus = remember { mutableIntStateOf(counts.indexOf(current)) })
        return
    }
    if (key != null) {
        val rewind = key == Keys.ResumeRewindSeconds
        val title = when (key) {
            Keys.IntroSkipMode -> "Intros"
            Keys.NextUpPromptSeconds -> "Show Up Next before the end"
            else -> "Rewind when resuming"
        }
        val choices = mutableListOf<TvOption>()
        val selected = if (key == Keys.IntroSkipMode) {
            IntroSkipMode.entries.forEach { mode ->
                choices += TvOption(mode.label() + if (mode == settings.intro) "    ·    Selected" else "") {
                    if (mode != settings.intro) settings.save(key, JsonPrimitive(mode.wireValue))
                    picker = null
                }
            }
            settings.intro.ordinal
        } else {
            val current = if (rewind) settings.rewind else settings.nextPrompt
            val presets = if (rewind) listOf(0, 3, 5, 7, 10, 15, 20, 30) else listOf(0, 5, 10, 15, 30, 45, 60, 90, 120)
            val times = (presets + current).distinct().sorted()
            times.forEach { time ->
                val label = seconds(time, if (rewind) "Off" else "At the end")
                choices += TvOption(label + if (time == current) "    ·    Selected" else "") {
                    if (rewind) settings.saveRewind(time) else if (time != current) settings.save(key, JsonPrimitive(time))
                    picker = null
                }
            }
            times.indexOf(current)
        }
        if (settings.overridden(key)) choices += TvOption("Use profile setting") { settings.save(key, null); picker = null }
        TvOptionList(title, choices, { picker = null },
            if (rewind) "Applies to solo video after the first 30 seconds." else "{Select} Set for this device     {Back} Cancel",
            focus = remember(key) { mutableIntStateOf(selected) })
        return
    }

    fun enabled(on: Boolean) = if (on) "On" else "Off"
    val resetOption = TvOption("Reset playback for this device…") { reset = ChangeStep.Confirm }
    // Each heading belongs to the next row. Empty sections yield their index to the next heading.
    val headings = mutableMapOf<Int, String>()
    val options = buildList {
        fun toggle(key: String, label: String, current: Boolean) {
            if (settings.supports(key)) add(TvOption("$label    ·    ${enabled(current)}", settings.overridden(key)) {
                settings.save(key, JsonPrimitive(!current))
            })
        }
        fun choice(key: String, label: String, value: String) {
            if (settings.supports(key)) add(TvOption("$label    ·    $value", settings.overridden(key)) { picker = key })
        }

        headings[size] = "Playback behavior"
        choice(Keys.IntroSkipMode, "Intros", settings.intro.label())
        toggle(Keys.AutoSkipRecap, "Skip recaps", settings.skipRecap)
        toggle(Keys.AutoSkipCredits, "Skip credits", settings.skipCredits)
        add(TvOption("Next episode    ·    ${settings.nextEpisode.label()}",
            settings.modeOverridden(Keys.AutoPlayNext)) { picker = Keys.AutoPlayNext })
        if (settings.showNextUp) choice(Keys.NextUpPromptSeconds, "Up Next timing", seconds(settings.nextPrompt, "At the end"))
        add(TvOption("Resume rewind    ·    ${seconds(settings.rewind, "Off")}") { picker = Keys.ResumeRewindSeconds })

        headings[size] = "Spoilers and autoplay limits"
        toggle(SettingKeys.CATALOG_HIDE_UNWATCHED_EPISODE_IMAGES, "Hide unwatched episode images", settings.spoilers.hideImages)
        toggle(SettingKeys.CATALOG_HIDE_UNWATCHED_EPISODE_OVERVIEWS, "Hide unwatched descriptions", settings.spoilers.hideOverviews)
        add(TvOption("Still watching?    ·    ${limit(settings.autoplayLimit)}") { picker = Keys.PassOutThreshold })

        headings[size] = "Video quality"
        choice(Keys.PreferredQuality, "Maximum resolution", resolution(settings.resolution))
        choice(Keys.MaxBitrateKbps, "Maximum bitrate", bitrate(settings.bitrate))

        headings[size] = "Skip intervals"
        intervals.forEach { (id, label) ->
            val audio = id == SettingKeys.PLAYER_AUDIOBOOK_SKIP_BACK_SECONDS || id == SettingKeys.PLAYER_AUDIOBOOK_SKIP_FORWARD_SECONDS
            if (settings.supports(id) && (!audio || settings.showAudio)) {
                add(TvOption("$label    ·    ${settings.tapSeconds(id)} seconds") { picker = id })
            }
        }
        if (savedTaps.isNotEmpty()) add(TvOption("Use saved audiobook skips…") { importing = ChangeStep.Confirm })

        headings[size] = "Profile defaults"
        if (settings.overridden(Keys.AutoSkipRecap)) add(TvOption("Use profile recap setting") {
            settings.save(Keys.AutoSkipRecap, null)
        })
        if (settings.overridden(Keys.AutoSkipCredits)) add(TvOption("Use profile credits setting") { settings.save(Keys.AutoSkipCredits, null) })

        if (settings.supports(Keys.ThemeMusicEnabled) && settings.supports(Keys.ThemeMusicLoop)) {
            headings[size] = "Title pages"
            add(TvOption("Theme music    ·    ${settings.themeMusic.name}",
                settings.modeOverridden(Keys.ThemeMusicEnabled)) { picker = Keys.ThemeMusicEnabled })
        }

        headings[size] = "Advanced video"
        choice(Keys.BufferingQualityMode, "Lower quality if video stutters", settings.bufferingMode.label())
        if (settings.supports(Keys.VideoGravity)) add(TvOption("Default video sizing    ·    ${settings.videoSizing.name}") {
            picker = Keys.VideoGravity
        })

        headings[size] = "Manage settings"
        if (settings.playbackOverrides.isNotEmpty()) add(resetOption)
        add(TvOption("Refresh from server", settings::refresh))
        add(TvOption("Back", onBack))
    }
    LaunchedEffect(importing, settings.busy) {
        if (importing == ChangeStep.Saving && !settings.busy) {
            if (savedTaps.isEmpty()) focus.intValue = (focus.intValue - 1).coerceAtLeast(0)
            importing = if (settings.error == null) ChangeStep.Done else null
        } else if (importing == ChangeStep.Done) {
            if (!settings.busy) delay(4_000)
            importing = null
        }
    }
    LaunchedEffect(reset, settings.busy) {
        if (reset == ChangeStep.Saving && !settings.busy) {
            // A partial reset can remove several rows above the retry action.
            focus.intValue = options.indexOf(resetOption).coerceAtLeast(0)
            reset = if (settings.error == null) ChangeStep.Done else null
        } else if (reset == ChangeStep.Done) {
            if (!settings.busy) delay(4_000)
            reset = null
        }
    }
    TvOptionList("Playback and spoilers", options, onBack,
        if (importing == ChangeStep.Done) "Saved audiobook skips to this profile."
        else if (reset == ChangeStep.Done) "Playback reset for this profile on this device."
        else "Skip intervals and spoiler settings follow your profile. Other playback changes apply to this device.",
        error = settings.error, busy = settings.busy, focus = focus, heading = headings::get)
}
