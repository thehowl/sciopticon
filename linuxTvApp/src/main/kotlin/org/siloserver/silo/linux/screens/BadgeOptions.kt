package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.JsonPrimitive
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.settings.SettingKeys.UI_CARD_OVERLAYS
import org.siloserver.silo.model.settings.SettingKeys.UI_CARD_OVERLAYS_ENABLED
import org.siloserver.silo.overlays.CardOverlayPrefs
import org.siloserver.silo.overlays.OverlayCategory
import org.siloserver.silo.overlays.OverlayDef
import org.siloserver.silo.overlays.OverlayPosition
import org.siloserver.silo.overlays.OverlayRegistry
import org.siloserver.silo.overlays.OverlaySchema
import org.siloserver.silo.overlays.PresetId

@Composable
internal fun BadgeOptions(app: SiloAppState, onBack: () -> Unit) {
    val settings = app.viewing
    val badges = settings.badges ?: return
    val prefs = badges.prefs
    val styles = OverlaySchema.supportsOverlayStyles(badges.support)
    val focus = remember { mutableIntStateOf(0) }
    var presets by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf(false) }
    var group by remember { mutableStateOf<OverlayCategory?>(null) }
    var editing by remember { mutableStateOf<OverlayDef?>(null) }
    val shown by app.ratingSources.shown.collectAsState()
    LaunchedEffect(Unit) { app.ratingSources.refresh() }

    fun save(next: CardOverlayPrefs) {
        settings.save(UI_CARD_OVERLAYS, OverlaySchema.overlayPrefsForServer(next, badges.support))
    }
    fun offered(category: OverlayCategory) = OverlayRegistry.defs(category).filter {
        OverlayRegistry.isOffered(it, shown) && OverlaySchema.isOverlaySupportedBy(it.id, badges.support)
    }

    if (resetting) {
        TvOptionList("Use the server layout?", listOf(
            TvOption("Cancel") { resetting = false },
            TvOption("Use server layout") { settings.save(UI_CARD_OVERLAYS, null); resetting = false },
        ), { resetting = false }, "This clears the badge layout across devices for this profile. Visibility stays the same.")
        return
    }
    if (presets) {
        val options = PresetId.entries.filter { styles || (it != PresetId.Band && it != PresetId.Plate) }
        val selection = remember { mutableIntStateOf(options.indexOf(prefs.preset).coerceAtLeast(0)) }
        TvOptionList("Badge style", options.map { preset ->
            TvOption(preset.label + if (prefs.preset == preset) "    ·    Selected" else "") {
                save(prefs.copy(preset = preset))
                presets = false
            }
        }, { presets = false }, options[selection.intValue].description, focus = selection)
        return
    }
    val category = group
    if (category != null) {
        val row = remember(category) { mutableIntStateOf(0) }
        val badge = editing
        if (badge != null) {
            val current = prefs.items.getValue(badge.id)
            val choices = listOf(null) + OverlayPosition.entries.filter { styles || it != OverlayPosition.LeftEdge }
            val index = if (current.enabled) choices.indexOf(current.position).coerceAtLeast(0) else 0
            TvOptionList(badge.label, choices.mapIndexed { i, position ->
                val label = position?.displayName ?: "Off"
                TvOption(label + if (i == index) "    ·    Selected" else "") {
                    val updated = current.copy(enabled = position != null, position = position ?: current.position)
                    save(prefs.copy(items = prefs.items + (badge.id to updated)))
                    editing = null
                }
            }, { editing = null }, badge.description, focus = remember(badge) { mutableIntStateOf(index) })
            return
        }
        val rows = offered(category).map { def ->
            val item = prefs.items.getValue(def.id)
            val status = when {
                !item.enabled -> "Off"
                OverlayRegistry.isSuppressed(def.id, prefs) -> "Included in combined badge"
                else -> item.position.displayName
            }
            TvOption("${def.label}    ·    $status") { editing = def }
        }
        TvOptionList(category.displayName, rows + TvOption("Back") { group = null }, { group = null },
            "Choose a badge to move it or turn it off. A badge appears when the title has matching data.",
            error = settings.error, busy = settings.busy, focus = row)
        return
    }
    val options = buildList {
        if (settings.supports(UI_CARD_OVERLAYS_ENABLED)) {
            add(TvOption("Show badges    ·    " + if (badges.enabled) "On" else "Off") {
                settings.save(UI_CARD_OVERLAYS_ENABLED, JsonPrimitive(!badges.enabled))
            })
        }
        if (badges.enabled && settings.supports(UI_CARD_OVERLAYS)) {
            add(TvOption("Badge style    ·    ${prefs.preset.label}") { presets = true })
            OverlayCategory.entries.forEach { section ->
                if (offered(section).isNotEmpty()) add(TvOption(section.displayName) { group = section })
            }
            if (badges.customLayout) add(TvOption("Use server layout") { resetting = true })
        }
        if (badges.customVisibility) add(TvOption("Use server visibility") { settings.save(UI_CARD_OVERLAYS_ENABLED, null) })
        add(TvOption("Back", onBack))
    }
    TvOptionList("Card badges", options, onBack,
        "Badge settings follow this profile across devices. Watched status and progress always appear.",
        error = settings.error, busy = settings.busy, focus = focus)
}