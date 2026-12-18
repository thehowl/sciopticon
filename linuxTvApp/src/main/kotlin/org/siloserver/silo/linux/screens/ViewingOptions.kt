package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.JsonPrimitive
import org.siloserver.silo.domain.player.IntroSkipMode
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.playback.formatPlaybackQualityBitrate
import org.siloserver.silo.model.settings.PlaybackSettingsKeys as Keys
import org.siloserver.silo.model.settings.QualityChoices
import org.siloserver.silo.model.settings.SettingKeys

private fun IntroSkipMode.label() = when (this) {
    IntroSkipMode.NEVER -> "Never"
    IntroSkipMode.ASK -> "Ask to skip"
    IntroSkipMode.ALWAYS -> "Skip automatically"
}

private fun seconds(value: Int, zero: String) = if (value == 0) zero else "$value seconds"
private fun limit(value: Int) = if (value == 0) "Never" else "After $value autoplay starts"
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
internal fun ViewingOptions(app: SiloAppState, onBack: () -> Unit) {
    val settings = app.viewing
    val focus = remember { mutableIntStateOf(0) }
    var picker by remember { mutableStateOf<String?>(null) }
    val key = picker
    LaunchedEffect(Unit) { app.trace("viewing-options") }
    if (key == Keys.PreferredQuality || key == Keys.MaxBitrateKbps) {
        val ceiling = key == Keys.PreferredQuality
        val choices = buildList {
            fun choose(label: String, value: JsonPrimitive?) {
                add(TvOption(label) { settings.save(key, value); picker = null })
            }
            if (ceiling) {
                QualityChoices.RESOLUTIONS.forEach { choose(resolution(it.value), JsonPrimitive(it.value)) }
                if (settings.overridden(key)) choose("Use profile setting", null)
            } else {
                QualityChoices.bitrateChoices(settings.bitrate).forEach {
                    if (it.value == null) choose("Use profile setting", null)
                    else choose(bitrate(it.value), JsonPrimitive(it.value))
                }
            }
        }
        TvOptionList(if (ceiling) "Maximum resolution" else "Maximum bitrate", choices, { picker = null },
            if (ceiling) "Auto lets Silo choose a version for your screen and connection."
            else "For new video sessions on this device. The profile default has no limit unless one is set.")
        return
    }
    if (key == Keys.PassOutThreshold) {
        TvOptionList("Ask if I’m still watching", listOf(0, 2, 3, 4, 5).map { count ->
            TvOption(limit(count)) { settings.saveLimit(count); picker = null }
        }, { picker = null }, "Any playback control resets the count on this device.")
        return
    }
    if (key != null) {
        val rewind = key == Keys.ResumeRewindSeconds
        val title = when (key) {
            Keys.IntroSkipMode -> "Intros"
            Keys.NextUpPromptSeconds -> "Show Up Next before the end"
            else -> "Rewind when resuming"
        }
        val choices = buildList {
            if (key == Keys.IntroSkipMode) {
                IntroSkipMode.entries.forEach { mode ->
                    add(TvOption(mode.label()) { settings.save(key, JsonPrimitive(mode.wireValue)); picker = null })
                }
            } else {
                val times = if (rewind) listOf(0, 3, 5, 7, 10, 15, 20, 30) else listOf(0, 5, 10, 15, 30, 45, 60, 90, 120)
                times.forEach { time ->
                    add(TvOption(seconds(time, if (rewind) "Off" else "At the end")) {
                        if (rewind) settings.saveRewind(time) else settings.save(key, JsonPrimitive(time))
                        picker = null
                    })
                }
            }
            if (settings.overridden(key)) add(TvOption("Use profile setting") { settings.save(key, null); picker = null })
        }
        TvOptionList(title, choices, { picker = null },
            if (rewind) "Applies to solo video after the first 30 seconds." else "{Select} Set for this device     {Back} Cancel")
        return
    }

    fun enabled(on: Boolean) = if (on) "On" else "Off"
    val options = buildList {
        if (settings.supports(Keys.IntroSkipMode)) add(TvOption("Intros    ·    ${settings.intro.label()}") { picker = Keys.IntroSkipMode })
        if (settings.supports(Keys.AutoSkipCredits)) add(TvOption("Skip credits    ·    ${enabled(settings.skipCredits)}") {
            settings.save(Keys.AutoSkipCredits, JsonPrimitive(!settings.skipCredits))
        })
        add(TvOption("Play next automatically    ·    ${enabled(settings.autoplay)}") { settings.setAutoplay(!settings.autoplay) })
        if (settings.supports(Keys.NextUpPromptSeconds)) add(TvOption("Up Next    ·    ${seconds(settings.nextPrompt, "At the end")}") {
            picker = Keys.NextUpPromptSeconds
        })
        add(TvOption("Resume rewind    ·    ${seconds(settings.rewind, "Off")}") { picker = Keys.ResumeRewindSeconds })
        fun toggle(key: String, label: String, current: Boolean) {
            if (settings.supports(key)) add(TvOption("$label    ·    ${enabled(current)}") {
                settings.save(key, JsonPrimitive(!current))
            })
        }
        toggle(SettingKeys.CATALOG_HIDE_UNWATCHED_EPISODE_IMAGES, "Hide unwatched episode images", settings.spoilers.hideImages)
        toggle(SettingKeys.CATALOG_HIDE_UNWATCHED_EPISODE_OVERVIEWS, "Hide unwatched descriptions", settings.spoilers.hideOverviews)
        add(TvOption("Still watching?    ·    ${limit(settings.autoplayLimit)}") { picker = Keys.PassOutThreshold })
        if (settings.supports(Keys.PreferredQuality)) add(TvOption("Maximum resolution    ·    ${resolution(settings.resolution)}") {
            picker = Keys.PreferredQuality
        })
        if (settings.supports(Keys.MaxBitrateKbps)) add(TvOption("Maximum bitrate    ·    ${bitrate(settings.bitrate)}") {
            picker = Keys.MaxBitrateKbps
        })
        if (settings.overridden(Keys.AutoPlayNext)) add(TvOption("Use profile autoplay") { settings.save(Keys.AutoPlayNext, null) })
        if (settings.overridden(Keys.AutoSkipCredits)) add(TvOption("Use profile credits setting") { settings.save(Keys.AutoSkipCredits, null) })
        add(TvOption("Refresh from server", settings::refresh))
        add(TvOption("Back", onBack))
    }
    TvOptionList("Playback and spoilers", options, onBack,
        "Playback changes apply to this device. Spoiler settings follow this profile across devices.",
        error = settings.error, busy = settings.busy, focus = focus)
}
