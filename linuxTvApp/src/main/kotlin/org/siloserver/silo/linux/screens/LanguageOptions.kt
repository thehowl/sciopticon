package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.ViewingSettings
import org.siloserver.silo.linux.app.ShellTab
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.settings.PlaybackSettingsKeys as Keys
import org.siloserver.silo.model.settings.LibraryPlaybackPref
import org.siloserver.silo.model.settings.SettingKeys
import org.siloserver.silo.model.settings.LanguageOptions as Languages
import org.siloserver.silo.model.settings.SubtitleAppearance
import org.siloserver.silo.model.settings.SubtitleBrightness
import org.siloserver.silo.model.settings.SubtitleBackgroundStylePreset
import org.siloserver.silo.model.settings.SubtitleFontSizePreset
import org.siloserver.silo.model.settings.SubtitlePositionPreset
import org.siloserver.silo.network.ApiResult
import java.util.Locale

private const val subtitleLanguage = SettingKeys.PLAYBACK_SUBTITLE_LANGUAGE
private const val subtitleMode = SettingKeys.PLAYBACK_SUBTITLE_MODE
private const val forced = SettingKeys.PLAYBACK_SHOW_FORCED_SUBTITLES
private const val descriptions = SettingKeys.CATALOG_METADATA_LANGUAGE

internal fun language(tag: String?) = tag?.takeIf { it.isNotBlank() }?.let {
    if (Languages.isOriginalLanguage(it)) "Original language"
    else Locale.forLanguageTag(it).getDisplayName(Locale.ENGLISH).ifBlank { it }
} ?: "No preference"

private val modes = mapOf("auto" to "Auto", "always" to "Always on", "off" to "Off")

private fun ViewingSettings.tags(key: String, current: String?) =
    Languages.namedOptions(key, current, suggestions(key)).map { it.first }
        .sortedBy { if (Languages.isOriginalLanguage(it)) "" else language(it) }

private fun ViewingSettings.subtitleScopeOption(open: () -> Unit): TvOption {
    val scope = if (profileSubtitles) "Profile" else "This device"
    return TvOption("Save subtitle changes    ·    $scope", open)
}

@Composable
private fun ConfirmSubtitleScope(settings: ViewingSettings, close: () -> Unit) {
    val share = !settings.profileSubtitles
    val fields = buildList {
        add("appearance")
        if (settings.supports(Keys.SubtitleBrightness)) add("brightness")
        if (settings.profileTimingSupported) add("timing")
    }.joinToString(", ")
    val prompt = if (share) {
        "Remove overrides on this device and use your profile’s settings. Future changes will apply across devices."
    } else {
        "Copy the current style to this device. Future changes will stay here."
    }
    TvOptionList(if (share) "Use profile subtitles?" else "Keep changes on this device?",
        listOf(TvOption("Cancel", close), TvOption(if (share) "Use profile" else "This device only") {
            settings.changeSubtitleScope(share)
            close()
        }), close, "$prompt\n\nApplies to: $fields.")
}

@Composable
internal fun LanguageOptions(app: SiloAppState, onBack: () -> Unit) {
    val settings = app.viewing
    val focus = remember { mutableIntStateOf(0) }
    var picker by remember { mutableStateOf<String?>(null) }
    val key = picker
    LaunchedEffect(Unit) { app.trace("language-options") }
    if (key == "libraries") {
        LibraryLanguages(app) { picker = null }
        return
    }
    if (key == "subtitle-scope") {
        ConfirmSubtitleScope(settings) { picker = null }
        return
    }
    if (key == Keys.SubtitleAppearance) {
        SubtitleOptions(settings) { picker = null }
        return
    }
    val titles = mapOf(Keys.AudioLanguage to "Audio language", subtitleLanguage to "Subtitle language",
        subtitleMode to "Subtitles", descriptions to "Description language")
    if (key != null) {
        val value = settings.value(key)?.takeIf { it.isNotBlank() }
        val current = when {
            key == subtitleMode -> value?.takeIf { it in modes } ?: "auto"
            key == subtitleLanguage -> value.orEmpty()
            key == Keys.AudioLanguage && (value == null || Languages.isOriginalLanguage(value)) -> Languages.ORIGINAL
            else -> value
        }
        val choices = buildList<String?> {
            if (key == descriptions || settings.overridden(key)) add(null)
            if (key == subtitleLanguage) add(Languages.UNSET)
            if (key == subtitleMode) addAll(modes.keys) else addAll(settings.tags(key, current))
        }
        val options = choices.map { id ->
            val label = when {
                id == null -> if (key == descriptions) "Use library language" else "Use profile setting"
                key == subtitleMode -> modes.getValue(id)
                else -> language(id)
            }
            TvOption(label + if (id == current) "    ·    Selected" else "") {
                // JSON null removes a language preference on this device. Deleting the override follows the profile.
                settings.save(key, when (id) {
                    null -> null
                    Languages.UNSET -> JsonNull
                    else -> JsonPrimitive(id)
                })
                picker = null
            }
        }
        TvOptionList(titles.getValue(key), options, { picker = null },
            if (key == descriptions) "Changes catalog descriptions for this profile on every device."
            else "{Select} Set for this device     {Back} Cancel",
            focus = remember(key) { mutableIntStateOf(choices.indexOf(current).coerceAtLeast(0)) })
        return
    }
    val options = buildList {
        for ((id, title) in titles) {
            if (id == descriptions || !settings.supports(id)) continue
            val value = settings.value(id)
            val label = when {
                id == subtitleMode -> modes[value] ?: "Auto"
                id == Keys.AudioLanguage && value.isNullOrBlank() -> "Original language"
                else -> language(value)
            }
            add(TvOption("$title    ·    $label", settings.overridden(id)) { picker = id })
        }
        if (settings.supports(forced)) {
            val show = settings.value(forced).toBoolean()
            add(TvOption("Forced subtitles    ·    ${if (show) "On" else "Off"}", settings.overridden(forced)) {
                settings.save(forced, JsonPrimitive(!show))
            })
        }
        if (settings.supports(Keys.SubtitleAppearance)) add(TvOption("Subtitle appearance") { picker = Keys.SubtitleAppearance })
        if (settings.supports(descriptions)) {
            val label = settings.value(descriptions)?.let(::language) ?: "Library language"
            add(TvOption("Description language    ·    $label") { picker = descriptions })
        }
        if (app.librariesFor(ShellTab.Movies).isNotEmpty() || app.librariesFor(ShellTab.Shows).isNotEmpty()) {
            add(TvOption("Library preferences") { picker = "libraries" })
        }
        if (settings.supports(Keys.SubtitleAppearance)) {
            add(settings.subtitleScopeOption { picker = "subtitle-scope" })
        }
        if (settings.overridden(forced)) add(TvOption("Use profile setting for forced subtitles") { settings.save(forced, null) })
        if (settings.overridden(Keys.SubtitleSyncMs) && settings.profileTimingSupported) {
            add(TvOption("Use profile subtitle timing    ·    ${settings.subtitleDelayMs} ms on this device") {
                settings.save(Keys.SubtitleSyncMs, null)
            })
        }
        add(TvOption("Refresh from server", settings::refresh))
        add(TvOption("Back", onBack))
    }
    TvOptionList("Languages and subtitles", options, onBack,
        "Audio and subtitle language choices apply to this device. Description language and library preferences follow your profile.",
        error = settings.error, busy = settings.busy, focus = focus)
}

private val colors = linkedMapOf(
    "#ffffff" to "White", "#ffff00" to "Yellow", "#00ffff" to "Cyan", "#00ff00" to "Green",
    "#ff00ff" to "Magenta", "#ff0000" to "Red", "#0000ff" to "Blue", "#9ca3af" to "Gray", "#000000" to "Black",
)

private val darkColors = mapOf(
    "#000000" to "Black", "#374151" to "Dark gray", "#1e3a5f" to "Navy",
    "#7f1d1d" to "Dark red", "#14532d" to "Dark green",
) + colors

@Composable
private fun LibraryLanguages(app: SiloAppState, onBack: () -> Unit) {
    val libraries = (app.librariesFor(ShellTab.Movies) + app.librariesFor(ShellTab.Shows)).distinctBy { it.id }
    val focus = remember { mutableIntStateOf(0) }
    val field = remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var libraryId by remember { mutableStateOf<Int?>(null) }
    var picker by remember { mutableStateOf<String?>(null) }
    var values by remember { mutableStateOf<Map<Int, LibraryPlaybackPref>?>(null) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    suspend fun refresh() {
        busy = true
        error = null
        when (val result = app.libraryPlayback.list()) {
            is ApiResult.Success -> {
                values = result.data
                app.trace("library-preferences:count=${result.data.size}")
            }
            else -> {
                values = null
                libraryId = null
                error = result.displayError("Couldn’t load library preferences.")
            }
        }
        busy = false
    }
    LaunchedEffect(Unit) { refresh() }
    val library = libraries.find { it.id == libraryId }
    if (library == null) {
        val options = if (values == null) listOf(TvOption("Retry") { scope.launch { refresh() } })
        else libraries.map { item ->
            TvOption(item.name + if (values?.containsKey(item.id) == true) "    ·    Customized" else "") {
                libraryId = item.id
                field.intValue = 0
            }
        }
        TvOptionList("Library preferences", options, onBack, "Choose a video library to customize for this profile.",
            error, busy, "Loading…", focus)
        return
    }
    val pref = values?.get(library.id) ?: LibraryPlaybackPref(libraryId = library.id)
    fun save(next: LibraryPlaybackPref) {
        picker = null
        busy = true
        error = null
        scope.launch {
            val result = with(next) {
                if (audioLanguage == null && subtitleLanguage == null && subtitleMode == null && showForcedSubtitles == null)
                    app.libraryPlayback.delete(library.id)
                else app.libraryPlayback.set(library.id, audioLanguage, subtitleLanguage, subtitleMode, showForcedSubtitles)
            }
            if (result is ApiResult.Success) refresh() else {
                error = result.displayError("Couldn’t save this library preference.")
                busy = false
            }
        }
    }
    val labels = mapOf(Keys.AudioLanguage to "Audio language", subtitleLanguage to "Subtitle language",
        subtitleMode to "Subtitles", forced to "Forced subtitles")
    fun value(key: String) = when (key) {
        Keys.AudioLanguage -> pref.audioLanguage
        subtitleLanguage -> pref.subtitleLanguage
        subtitleMode -> pref.subtitleMode
        else -> pref.showForcedSubtitles?.toString()
    }
    fun label(key: String, raw: String?) = when {
        raw == null -> "Inherit"
        key == subtitleMode -> modes[raw] ?: raw
        key == forced -> if (raw.toBoolean()) "On" else "Off"
        else -> language(raw)
    }
    val key = picker
    if (key != null) {
        val current = value(key)
        val choices = listOf(null) + when (key) {
            subtitleMode -> modes.keys.toList()
            forced -> listOf("true", "false")
            else -> app.viewing.tags(key, current)
        }
        val options = choices.map { raw ->
            TvOption(label(key, raw) + if (raw == current) "    ·    Selected" else "") {
                save(when (key) {
                    Keys.AudioLanguage -> pref.copy(audioLanguage = raw)
                    subtitleLanguage -> pref.copy(subtitleLanguage = raw)
                    subtitleMode -> pref.copy(subtitleMode = raw)
                    else -> pref.copy(showForcedSubtitles = raw?.toBooleanStrictOrNull())
                })
            }
        }
        TvOptionList(labels.getValue(key), options, { picker = null }, "For ${library.name} on this profile.",
            focus = remember(key) { mutableIntStateOf(choices.indexOf(current).coerceAtLeast(0)) })
        return
    }
    val options = labels.map { (id, name) ->
        TvOption("$name    ·    ${label(id, value(id))}") { picker = id }
    }
    TvOptionList(library.name, options, { libraryId = null; error = null },
        "Choose Inherit to remove a preference and let the server use your defaults.",
        error, busy, focus = field)
}

private class SubtitlePicker(
    val title: String,
    val items: List<TvOption>,
    val selected: Int,
    val preview: @Composable (Int) -> Unit,
)

@Composable
internal fun SubtitleOptions(
    settings: ViewingSettings,
    inPlayer: Boolean = false,
    deferred: Boolean = false,
    positionOverride: MutableState<SubtitlePositionPreset?>? = null,
    onBack: () -> Unit,
) {
    val focus = remember { mutableIntStateOf(0) }
    var confirmingScope by remember { mutableStateOf(false) }
    if (confirmingScope) {
        ConfirmSubtitleScope(settings) { confirmingScope = false }
        return
    }
    var confirmingReset by remember { mutableStateOf(false) }
    if (confirmingReset) {
        val cancel = { confirmingReset = false }
        val scope = if (settings.profileSubtitles) "for this profile across devices" else "on this device"
        val fields = if (settings.supports(Keys.SubtitleBrightness)) "style and SDR brightness" else "style"
        TvOptionList("Reset subtitle style?", listOf(
            TvOption("Cancel", cancel),
            TvOption("Reset style") {
                settings.resetSubtitleStyle()
                positionOverride?.value = null
                focus.intValue = 0
                confirmingReset = false
            },
        ), cancel, "Restore the default $fields $scope. Subtitle language and timing stay the same.")
        return
    }
    var picker by remember { mutableStateOf<SubtitlePicker?>(null) }
    val page = picker
    if (page != null) {
        val choice = remember(page) { mutableIntStateOf(page.selected) }
        TvOptionList(page.title, page.items, { picker = null }, "{Select} Apply     {Back} Cancel",
            focus = choice, preview = { page.preview(choice.intValue) })
        return
    }
    val style = settings.appearance
    // Preview the phone's position, but keep it out of unrelated preference writes.
    val shown = positionOverride?.value?.let { style.copy(position = it) } ?: style
    val options = buildList {
        fun <T> option(
            title: String, current: T, values: Map<T, String>,
            adjust: ((Int) -> Unit)? = null, accessory: (@Composable (Color) -> Unit)? = null,
            change: SubtitleAppearance.(T) -> SubtitleAppearance,
        ) {
            add(TvOption("$title    ·    ${values[current] ?: current}", adjust = adjust, accessory = accessory) {
                // A different client can save colors and percentages outside our presets.
                val ids = (values.keys + current).toList()
                val choices = ids.map { id ->
                    val label = values[id] ?: id.toString()
                    TvOption(label + if (id == current) "    ·    Selected" else "") {
                        if (id is SubtitlePositionPreset) positionOverride?.value = null
                        val saved = if (id is SubtitlePositionPreset) style.position else current
                        if (id != saved) settings.saveAppearance(style.change(id))
                        picker = null
                    }
                }
                picker = SubtitlePicker(title, choices, ids.indexOf(current)) { i ->
                    SubtitleSample(shown.change(ids[i]), settings.brightness.sdr)
                }
            })
        }
        fun colorOption(
            title: String, hex: String, palette: Map<String, String>, change: SubtitleAppearance.(String) -> SubtitleAppearance,
        ) {
            val current = "#" + hex.removePrefix("#").lowercase()
            val swatches = (palette.keys + current).toList()
            option(title, current, palette, adjust = { delta ->
                swatches.getOrNull(swatches.indexOf(current) + delta)?.let { settings.saveAppearance(style.change(it)) }
            }, accessory = { ink -> SubtitleSwatches(swatches, current, ink) }, change = change)
        }
        val sizes = listOf("Small", "Medium", "Large", "Extra large", "Largest")
        option("Size", style.fontSize, SubtitleFontSizePreset.entries.associateWith { sizes[it.ordinal] }) { copy(fontSize = it) }
        option("Font", style.fontFamily, mapOf("sans-serif" to "Sans serif", "serif" to "Serif", "monospace" to "Monospace")) {
            copy(fontFamily = it)
        }
        colorOption("Text color", style.fontColor, colors) { copy(fontColor = it) }
        val interval = if (inPlayer) 25 else 5
        fun opacity(current: Int, min: Int) =
            ((min..100 step interval) + current).toSortedSet().associateWith { "$it%" }
        if (settings.supportsOpacity) {
            option("Text opacity", style.textOpacity, opacity(style.textOpacity, interval)) { copy(textOpacity = it) }
        }
        option("Background", style.backgroundStyle, SubtitleBackgroundStylePreset.entries.associateWith { it.name }) {
            copy(backgroundStyle = it)
        }
        colorOption("Background color", style.backgroundColor, darkColors) { copy(backgroundColor = it) }
        option("Background opacity", style.backgroundOpacity, opacity(style.backgroundOpacity, 0)) { copy(backgroundOpacity = it) }
        add(TvOption("Outline    ·    ${if (style.textOutline) "On" else "Off"}") {
            settings.saveAppearance(style.copy(textOutline = !style.textOutline))
        })
        colorOption("Outline color", style.textOutlineColor, darkColors) { copy(textOutlineColor = it) }
        option("Position", shown.position, SubtitlePositionPreset.entries.associateWith {
            if (it == SubtitlePositionPreset.LowerThird) "Lower third" else it.name
        }) { copy(position = it) }
        if (settings.supports(Keys.SubtitleBrightness)) {
            val current = settings.brightness.sdr
            add(TvOption("Brightness    ·    $current%", adjust = { delta ->
                val next = (current + delta * 10).coerceIn(SubtitleBrightness.MIN, SubtitleBrightness.MAX)
                if (next != current) settings.saveBrightness(next)
            }) {
                val levels = (SubtitleBrightness.STEPS + current).distinct().sortedDescending()
                val choices = levels.map { percent ->
                    TvOption("$percent%" + if (percent == current) "    ·    Selected" else "") {
                        if (percent != current) settings.saveBrightness(percent)
                        picker = null
                    }
                }
                picker = SubtitlePicker("Subtitle brightness", choices, levels.indexOf(current)) { i ->
                    SubtitleSample(shown, levels[i])
                }
            })
        }
        // Keep this row above the overrides it can add or remove.
        if (inPlayer) add(settings.subtitleScopeOption { confirmingScope = true })
        if (settings.overridden(Keys.SubtitleBrightness)) add(TvOption("Use profile brightness") {
            settings.save(Keys.SubtitleBrightness, null)
        })
        if (settings.overridden(Keys.SubtitleAppearance)) add(TvOption("Use profile appearance") {
            positionOverride?.value = null
            settings.save(Keys.SubtitleAppearance, null)
        })
        if (settings.canResetSubtitleStyle || positionOverride?.value != null) {
            add(TvOption("Reset subtitle style…") { confirmingReset = true })
        }
        add(TvOption("Back", onBack))
    }
    val shortcut = if (options.getOrNull(focus.intValue)?.adjust != null) {
        "{Left}{Right} Adjust    {Select} All choices\n"
    } else ""
    TvOptionList("Subtitle appearance", options, onBack,
        shortcut + (if (settings.profileSubtitles) "Changes apply across devices for this profile. " else "Changes stay on this device. ") +
            if (deferred) "VLC updates on the next play. Position requires mpv."
            else "Styled and image subtitles may keep their own layout.",
        error = settings.error, busy = settings.busy, focus = focus,
        preview = { SubtitleSample(shown, settings.brightness.sdr) })
}
