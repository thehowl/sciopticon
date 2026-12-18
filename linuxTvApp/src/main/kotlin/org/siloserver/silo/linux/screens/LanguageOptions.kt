package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.JsonPrimitive
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.ViewingSettings
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.settings.PlaybackSettingsKeys as Keys
import org.siloserver.silo.model.settings.SettingKeys
import org.siloserver.silo.model.settings.SettingPresentationMetadata
import org.siloserver.silo.model.settings.SubtitleAppearance
import org.siloserver.silo.model.settings.SubtitleBackgroundStylePreset
import org.siloserver.silo.model.settings.SubtitleFontSizePreset
import org.siloserver.silo.model.settings.SubtitlePositionPreset
import java.util.Locale

private const val subtitleLanguage = SettingKeys.PLAYBACK_SUBTITLE_LANGUAGE
private const val subtitleMode = SettingKeys.PLAYBACK_SUBTITLE_MODE
private const val forced = SettingKeys.PLAYBACK_SHOW_FORCED_SUBTITLES

internal fun language(tag: String?) = tag?.takeIf { it.isNotBlank() }?.let {
    Locale.forLanguageTag(it).getDisplayName(Locale.ENGLISH).ifBlank { it }
} ?: "No preference"

private val modes = mapOf("auto" to "Auto", "always" to "Always on", "off" to "Off")

@Composable
internal fun LanguageOptions(app: SiloAppState, onBack: () -> Unit) {
    val settings = app.viewing
    val focus = remember { mutableIntStateOf(0) }
    var picker by remember { mutableStateOf<String?>(null) }
    val key = picker
    LaunchedEffect(Unit) { app.trace("language-options") }
    if (key == Keys.SubtitleAppearance) {
        SubtitleOptions(settings) { picker = null }
        return
    }
    val titles = mapOf(Keys.AudioLanguage to "Audio language", subtitleLanguage to "Subtitle language", subtitleMode to "Subtitles")
    if (key != null) {
        val choices = buildList {
            fun choose(label: String, value: JsonPrimitive?) {
                add(TvOption(label) { settings.save(key, value); picker = null })
            }
            if (settings.overridden(key)) choose("Use profile setting", null)
            if (key == subtitleMode) modes.forEach { (id, name) -> choose(name, JsonPrimitive(id)) }
            else {
                val tags = settings.suggestions(key).ifEmpty { SettingPresentationMetadata.suggestedValues(key) }
                tags.sortedBy(::language).forEach { choose(language(it), JsonPrimitive(it)) }
            }
        }
        TvOptionList(titles.getValue(key), choices, { picker = null })
        return
    }
    val options = buildList {
        for ((id, title) in titles) {
            if (!settings.supports(id)) continue
            val value = settings.value(id)
            val label = if (id == subtitleMode) modes[value] ?: "Auto" else language(value)
            add(TvOption("$title    ·    $label") { picker = id })
        }
        if (settings.supports(forced)) {
            val show = settings.value(forced).toBoolean()
            add(TvOption("Forced subtitles    ·    ${if (show) "On" else "Off"}") { settings.save(forced, JsonPrimitive(!show)) })
        }
        if (settings.supports(Keys.SubtitleAppearance)) add(TvOption("Subtitle appearance") { picker = Keys.SubtitleAppearance })
        if (settings.overridden(forced)) add(TvOption("Use profile setting for forced subtitles") { settings.save(forced, null) })
        add(TvOption("Refresh from server", settings::refresh))
        add(TvOption("Back", onBack))
    }
    TvOptionList("Audio and subtitles", options, onBack,
        "Applies on this device when you start playback. Library and series preferences take priority.",
        error = settings.error, busy = settings.busy, focus = focus)
}

private val colors = linkedMapOf(
    "#ffffff" to "White", "#ffff00" to "Yellow", "#00ffff" to "Cyan", "#00ff00" to "Green",
    "#ff00ff" to "Magenta", "#ff0000" to "Red", "#0000ff" to "Blue", "#000000" to "Black",
)

@Composable
private fun SubtitleOptions(settings: ViewingSettings, onBack: () -> Unit) {
    val focus = remember { mutableIntStateOf(0) }
    var picker by remember { mutableStateOf<Pair<String, List<TvOption>>?>(null) }
    val page = picker
    if (page != null) {
        TvOptionList(page.first, page.second, { picker = null })
        return
    }
    val style = settings.appearance
    val options = buildList {
        fun <T> option(title: String, current: T, values: Map<T, String>, change: (T) -> SubtitleAppearance) {
            add(TvOption("$title    ·    ${values[current] ?: current}") {
                picker = title to values.map { (id, name) ->
                    TvOption(name) {
                        settings.saveAppearance(change(id))
                        picker = null
                    }
                }
            })
        }
        val sizes = listOf("Small", "Medium", "Large", "Extra large", "Largest")
        option("Size", style.fontSize, SubtitleFontSizePreset.entries.associateWith { sizes[it.ordinal] }) { style.copy(fontSize = it) }
        option("Font", style.fontFamily, mapOf("sans-serif" to "Sans serif", "serif" to "Serif", "monospace" to "Monospace")) {
            style.copy(fontFamily = it)
        }
        option("Text color", style.fontColor.lowercase(), colors) { style.copy(fontColor = it) }
        val opacities = listOf(25, 50, 75, 100).associateWith { "$it%" }
        if (settings.supportsOpacity) option("Text opacity", style.textOpacity, opacities) { style.copy(textOpacity = it) }
        option("Background", style.backgroundStyle, SubtitleBackgroundStylePreset.entries.associateWith { it.name }) {
            style.copy(backgroundStyle = it)
        }
        option("Background color", style.backgroundColor.lowercase(), colors) { style.copy(backgroundColor = it) }
        option("Background opacity", style.backgroundOpacity, mapOf(0 to "0%") + opacities) { style.copy(backgroundOpacity = it) }
        add(TvOption("Outline    ·    ${if (style.textOutline) "On" else "Off"}") {
            settings.saveAppearance(style.copy(textOutline = !style.textOutline))
        })
        option("Outline color", style.textOutlineColor.lowercase(), colors) { style.copy(textOutlineColor = it) }
        option("Position", style.position, SubtitlePositionPreset.entries.associateWith {
            if (it == SubtitlePositionPreset.LowerThird) "Lower third" else it.name
        }) { style.copy(position = it) }
        if (settings.overridden(Keys.SubtitleAppearance)) add(TvOption("Use profile appearance") {
            settings.save(Keys.SubtitleAppearance, null)
        })
        add(TvOption("Back", onBack))
    }
    TvOptionList("Subtitle appearance", options, onBack,
        "Applies to text subtitles on this device. Position requires mpv. Styled and image subtitles may keep their own layout.",
        error = settings.error, busy = settings.busy, focus = focus)
}
