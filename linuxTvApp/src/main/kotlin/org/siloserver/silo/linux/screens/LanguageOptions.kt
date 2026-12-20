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
import org.siloserver.silo.linux.app.LocalStrings
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.ViewingSettings
import org.siloserver.silo.linux.app.ShellTab
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.settings.AppLanguage
import org.siloserver.silo.model.settings.DesktopStrings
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

private fun DesktopStrings.modes() = mapOf(
    "auto" to get("settingsManifest_playback_subtitle_mode_option_auto"),
    "always" to get("settingsManifest_playback_subtitle_mode_option_always"),
    "off" to get("settingsManifest_playback_subtitle_mode_option_off"),
)

private fun DesktopStrings.preferenceLanguage(value: String?) = when {
    value.isNullOrBlank() -> get("settingsManifest_playback_subtitle_language_unsetLabel")
    Languages.isOriginalLanguage(value) -> get("settingsManifest_playback_audio_language_unsetLabel")
    else -> Locale.forLanguageTag(value).getDisplayName(Locale.forLanguageTag(tag)).ifBlank { value }
}

private fun DesktopStrings.tags(key: String, current: String?, settings: ViewingSettings) =
    Languages.namedOptions(key, current, settings.suggestions(key)).map { it.first }
        .sortedBy { if (Languages.isOriginalLanguage(it)) "" else preferenceLanguage(it) }

private fun ViewingSettings.subtitleScopeOption(strings: DesktopStrings, open: () -> Unit): TvOption {
    val scope = strings[if (profileSubtitles) "settings_subtitles_profile" else "settings_subtitles_thisDeviceOnly"]
    return TvOption("Save subtitle changes    ·    $scope", open)
}

@Composable
private fun ConfirmSubtitleScope(settings: ViewingSettings, close: () -> Unit) {
    val strings = LocalStrings.current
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
        listOf(TvOption(strings["common_cancel"], close), TvOption(if (share) "Use profile" else strings["settings_subtitles_thisDeviceOnly"]) {
            settings.changeSubtitleScope(share)
            close()
        }), close, "$prompt\n\nApplies to: $fields.")
}

@Composable
internal fun LanguageOptions(app: SiloAppState, onBack: () -> Unit) {
    val settings = app.viewing
    val strings = LocalStrings.current
    val focus = remember { mutableIntStateOf(0) }
    var picker by remember { mutableStateOf<String?>(null) }
    val key = picker
    LaunchedEffect(Unit) { app.trace("language-options") }
    if (key == AppLanguage.KEY) {
        val current = settings.appLanguage
        val tags = listOf(null) + DesktopStrings.languages + listOfNotNull(current?.takeUnless { it in DesktopStrings.languages })
        val options = tags.map { tag ->
            val name = tag?.let(DesktopStrings::languageName) ?: strings["settings_appLanguage_matchDevice"]
            TvOption(name + if (tag == current) "    ·    ${strings["settings_menu_selected"]}" else "") {
                if (settings.appLanguageSupported) settings.save(key, JsonPrimitive(tag))
                picker = null
            }
        }
        TvOptionList(strings["settings_control_appLanguage"], options, { picker = null },
            "${strings["settingsManifest_ui_app_language_description"]}\n\nApplies across devices. Some screens are in English.",
            focus = remember { mutableIntStateOf(tags.indexOf(current)) })
        return
    }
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
    val modes = strings.modes()
    val titles = mapOf(Keys.AudioLanguage to strings["settingsManifest_playback_audio_language_label"],
        subtitleLanguage to strings["settingsManifest_playback_subtitle_language_label"],
        subtitleMode to strings["settings_subtitles"], descriptions to strings["settingsManifest_catalog_metadata_language_label"])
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
            if (key == subtitleMode) addAll(modes.keys) else addAll(strings.tags(key, current, settings))
        }
        val options = choices.map { id ->
            val label = when {
                id == null -> strings[if (key == descriptions) "settingsManifest_catalog_metadata_language_unsetLabel" else "settings_profileSettings_useRow"]
                key == subtitleMode -> modes.getValue(id)
                else -> strings.preferenceLanguage(id)
            }
            TvOption(label + if (id == current) "    ·    ${strings["settings_menu_selected"]}" else "") {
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
            else "{Select} Set for this device     {Back} ${strings["common_cancel"]}",
            focus = remember(key) { mutableIntStateOf(choices.indexOf(current).coerceAtLeast(0)) })
        return
    }
    val appLanguageOption = if (settings.appLanguageSupported) {
        val name = settings.appLanguage?.let(DesktopStrings::languageName) ?: strings["settings_appLanguage_matchDevice"]
        TvOption("${strings["settings_control_appLanguage"]}    ·    $name", settings.overridden(AppLanguage.KEY)) {
            picker = AppLanguage.KEY
        }
    } else null
    val options = buildList {
        for ((id, title) in titles) {
            if (id == descriptions || !settings.supports(id)) continue
            val value = settings.value(id)
            val label = when {
                id == subtitleMode -> modes[value] ?: modes.getValue("auto")
                id == Keys.AudioLanguage && value.isNullOrBlank() -> strings.preferenceLanguage(Languages.ORIGINAL)
                else -> strings.preferenceLanguage(value)
            }
            add(TvOption("$title    ·    $label", settings.overridden(id)) { picker = id })
        }
        if (settings.supports(forced)) {
            val show = settings.value(forced).toBoolean()
            val label = strings["settingsManifest_playback_show_forced_subtitles_label"]
            add(TvOption("$label    ·    ${strings[if (show) "settings_on" else "settings_off"]}", settings.overridden(forced)) {
                settings.save(forced, JsonPrimitive(!show))
            })
        }
        if (settings.supports(Keys.SubtitleAppearance)) {
            add(TvOption(strings["settingsManifest_playback_subtitle_appearance_label"]) { picker = Keys.SubtitleAppearance })
        }
        if (settings.supports(descriptions)) {
            val label = settings.value(descriptions)?.let(strings::preferenceLanguage)
                ?: strings["settingsManifest_catalog_metadata_language_unsetLabel"]
            add(TvOption("${titles.getValue(descriptions)}    ·    $label") { picker = descriptions })
        }
        if (app.librariesFor(ShellTab.Movies).isNotEmpty() || app.librariesFor(ShellTab.Shows).isNotEmpty()) {
            add(TvOption("Library preferences") { picker = "libraries" })
        }
        if (settings.supports(Keys.SubtitleAppearance)) {
            add(settings.subtitleScopeOption(strings) { picker = "subtitle-scope" })
        }
        if (settings.overridden(forced)) add(TvOption("Use profile setting for forced subtitles") { settings.save(forced, null) })
        if (settings.overridden(Keys.SubtitleSyncMs) && settings.profileTimingSupported) {
            add(TvOption("Use profile subtitle timing    ·    ${settings.subtitleDelayMs} ms on this device") {
                settings.save(Keys.SubtitleSyncMs, null)
            })
        }
        appLanguageOption?.let { add(it) }
        add(TvOption(strings["states_refresh"], settings::refresh))
        add(TvOption(strings["common_back"], onBack))
    }
    val hint = if (appLanguageOption != null && options.getOrNull(focus.intValue) === appLanguageOption) {
        strings["settings_general_appLanguageFooter"]
    } else "Audio and subtitle language choices apply to this device. Description language and library preferences follow your profile."
    TvOptionList(strings["settings_section_languages"], options, onBack, hint,
        error = settings.error, busy = settings.busy, focus = focus)
}

private val colors = linkedMapOf(
    "#ffffff" to "white", "#ffff00" to "yellow", "#00ffff" to "cyan", "#00ff00" to "green",
    "#ff00ff" to "magenta", "#ff0000" to "red", "#0000ff" to "blue", "#9ca3af" to "gray", "#000000" to "black",
)

private val darkColors = mapOf(
    "#000000" to "black", "#374151" to "darkGray", "#1e3a5f" to "navy",
    "#7f1d1d" to "darkRed", "#14532d" to "darkGreen",
) + colors

@Composable
private fun LibraryLanguages(app: SiloAppState, onBack: () -> Unit) {
    val strings = LocalStrings.current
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
        val options = if (values == null) listOf(TvOption(strings["common_retry"]) { scope.launch { refresh() } })
        else libraries.map { item ->
            TvOption(item.name + if (values?.containsKey(item.id) == true) "    ·    Customized" else "") {
                libraryId = item.id
                field.intValue = 0
            }
        }
        TvOptionList("Library preferences", options, onBack, "Choose a video library to customize for this profile.",
            error, busy, strings["status_loading"], focus)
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
    val modes = strings.modes()
    val labels = mapOf(Keys.AudioLanguage to strings["settingsManifest_playback_audio_language_label"],
        subtitleLanguage to strings["settingsManifest_playback_subtitle_language_label"],
        subtitleMode to strings["settings_subtitles"], forced to strings["settingsManifest_playback_show_forced_subtitles_label"])
    fun value(key: String) = when (key) {
        Keys.AudioLanguage -> pref.audioLanguage
        subtitleLanguage -> pref.subtitleLanguage
        subtitleMode -> pref.subtitleMode
        else -> pref.showForcedSubtitles?.toString()
    }
    fun label(key: String, raw: String?) = when {
        raw == null -> "Inherit"
        key == subtitleMode -> modes[raw] ?: raw
        key == forced -> strings[if (raw.toBoolean()) "settings_on" else "settings_off"]
        else -> strings.preferenceLanguage(raw)
    }
    val key = picker
    if (key != null) {
        val current = value(key)
        val choices = listOf(null) + when (key) {
            subtitleMode -> modes.keys.toList()
            forced -> listOf("true", "false")
            else -> strings.tags(key, current, app.viewing)
        }
        val options = choices.map { raw ->
            TvOption(label(key, raw) + if (raw == current) "    ·    ${strings["settings_menu_selected"]}" else "") {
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
    val strings = LocalStrings.current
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
        TvOptionList(strings["settings_subtitles_resetStyleTitle"], listOf(
            TvOption(strings["common_cancel"], cancel),
            TvOption(strings["settings_subtitles_resetConfirm"]) {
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
        TvOptionList(page.title, page.items, { picker = null }, "{Select} ${strings["curation_apply"]}     {Back} ${strings["common_cancel"]}",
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
                    TvOption(label + if (id == current) "    ·    ${strings["settings_menu_selected"]}" else "") {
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
            val names = palette.mapValues { (_, name) -> strings["settings_subtitles_color_$name"] }
            option(title, current, names, adjust = { delta ->
                swatches.getOrNull(swatches.indexOf(current) + delta)?.let { settings.saveAppearance(style.change(it)) }
            }, accessory = { ink -> SubtitleSwatches(swatches, current, ink) }, change = change)
        }
        option(strings["settings_subtitles_fontSize"], style.fontSize, mapOf(
            SubtitleFontSizePreset.Small to strings["settings_subtitles_size_small"],
            SubtitleFontSizePreset.Medium to strings["settings_subtitles_size_medium"],
            SubtitleFontSizePreset.Large to strings["settings_subtitles_size_large"],
            SubtitleFontSizePreset.XLarge to strings["settings_subtitles_size_xLarge"],
            SubtitleFontSizePreset.XXLarge to strings["settings_subtitles_size_xxLarge"],
        )) { copy(fontSize = it) }
        option(strings["settings_subtitles_fontFamily"], style.fontFamily, mapOf(
            "sans-serif" to strings["settings_subtitles_font_sansSerif"],
            "serif" to strings["settings_subtitles_font_serif"],
            "monospace" to strings["settings_subtitles_font_monospace"],
        )) { copy(fontFamily = it) }
        colorOption(strings["settings_subtitles_fontColor"], style.fontColor, colors) { copy(fontColor = it) }
        val interval = if (inPlayer) 25 else 5
        fun opacity(current: Int, min: Int) =
            ((min..100 step interval) + current).toSortedSet().associateWith { "$it%" }
        if (settings.supportsOpacity) {
            option(strings["settings_subtitles_textOpacity"], style.textOpacity, opacity(style.textOpacity, interval)) { copy(textOpacity = it) }
        }
        option(strings["settings_subtitles_background"], style.backgroundStyle, mapOf(
            SubtitleBackgroundStylePreset.Box to strings["settings_subtitles_style_box"],
            SubtitleBackgroundStylePreset.Shadow to strings["settings_subtitles_style_dropShadow"],
            SubtitleBackgroundStylePreset.Outline to strings["settings_subtitles_style_outline"],
            SubtitleBackgroundStylePreset.None to strings["settings_subtitles_style_none"],
        )) { copy(backgroundStyle = it) }
        colorOption(strings["settings_subtitles_backgroundColor"], style.backgroundColor, darkColors) { copy(backgroundColor = it) }
        option(strings["settings_subtitles_backgroundOpacity"], style.backgroundOpacity, opacity(style.backgroundOpacity, 0)) {
            copy(backgroundOpacity = it)
        }
        add(TvOption("${strings["settings_subtitles_textOutline"]}    ·    ${strings[if (style.textOutline) "settings_on" else "settings_off"]}") {
            settings.saveAppearance(style.copy(textOutline = !style.textOutline))
        })
        colorOption(strings["settings_subtitles_outlineColor"], style.textOutlineColor, darkColors) { copy(textOutlineColor = it) }
        option(strings["settings_subtitles_position"], shown.position, mapOf(
            SubtitlePositionPreset.Bottom to strings["settings_subtitles_position_bottom"],
            SubtitlePositionPreset.LowerThird to strings["settings_subtitles_position_lowerThird"],
            SubtitlePositionPreset.Top to strings["settings_subtitles_position_top"],
        )) { copy(position = it) }
        if (settings.supports(Keys.SubtitleBrightness)) {
            val current = settings.brightness.sdr
            val brightness = strings["settings_subtitles_brightness"]
            add(TvOption("$brightness    ·    $current%", adjust = { delta ->
                val next = (current + delta * 10).coerceIn(SubtitleBrightness.MIN, SubtitleBrightness.MAX)
                if (next != current) settings.saveBrightness(next)
            }) {
                val levels = (SubtitleBrightness.STEPS + current).distinct().sortedDescending()
                val choices = levels.map { percent ->
                    TvOption("$percent%" + if (percent == current) "    ·    ${strings["settings_menu_selected"]}" else "") {
                        if (percent != current) settings.saveBrightness(percent)
                        picker = null
                    }
                }
                picker = SubtitlePicker(brightness, choices, levels.indexOf(current)) { i ->
                    SubtitleSample(shown, levels[i])
                }
            })
        }
        // Keep this row above the overrides it can add or remove.
        if (inPlayer) add(settings.subtitleScopeOption(strings) { confirmingScope = true })
        if (settings.overridden(Keys.SubtitleBrightness)) add(TvOption("Use profile brightness") {
            settings.save(Keys.SubtitleBrightness, null)
        })
        if (settings.overridden(Keys.SubtitleAppearance)) add(TvOption("Use profile appearance") {
            positionOverride?.value = null
            settings.save(Keys.SubtitleAppearance, null)
        })
        if (settings.canResetSubtitleStyle || positionOverride?.value != null) {
            add(TvOption(strings["settings_subtitles_resetStyle"] + "…") { confirmingReset = true })
        }
        add(TvOption(strings["common_back"], onBack))
    }
    val shortcut = if (options.getOrNull(focus.intValue)?.adjust != null) {
        "{Left}{Right} Adjust    {Select} All choices\n"
    } else ""
    val scope = strings[if (settings.profileSubtitles) "settings_subtitles_scopeProfile" else "settings_subtitles_scopeDevice"]
    TvOptionList(strings["settingsManifest_playback_subtitle_appearance_label"], options, onBack,
        "$shortcut$scope " +
            if (deferred) "VLC updates on the next play. Position requires mpv."
            else "Styled and image subtitles may keep their own layout.",
        error = settings.error, busy = settings.busy, focus = focus,
        preview = { SubtitleSample(shown, settings.brightness.sdr) })
}
