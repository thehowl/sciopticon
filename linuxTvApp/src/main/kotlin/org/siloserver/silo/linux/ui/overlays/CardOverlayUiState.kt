package org.siloserver.silo.linux.ui.overlays

import androidx.compose.runtime.compositionLocalOf
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.siloserver.silo.model.settings.EffectiveSettingValue
import org.siloserver.silo.model.settings.SettingKeys
import org.siloserver.silo.network.api.OverlayConfigResponse
import org.siloserver.silo.overlays.CardOverlayPrefs
import org.siloserver.silo.overlays.OverlaySchema
import org.siloserver.silo.overlays.OverlayServerSupport

internal val LocalCardOverlayUiState = compositionLocalOf<CardOverlayUiState?> { null }

/** A profile document replaces the server defaults in full. Visibility is independent. */
internal class CardOverlayUiState(
    config: OverlayConfigResponse,
    values: Map<String, EffectiveSettingValue>,
    revision: Int,
) {
    private val saved = values[SettingKeys.UI_CARD_OVERLAYS]?.takeIf { it.source == "profile" }?.value
        ?.takeUnless { it is JsonNull }
    private val show = values[SettingKeys.UI_CARD_OVERLAYS_ENABLED]?.takeIf { it.source == "profile" }
    private val urls = buildMap { config.images.forEach { putIfAbsent(it.ref, it.url) } }
    val customLayout = saved != null
    val customVisibility = show != null
    val enabled = (show?.value as? JsonPrimitive)?.booleanOrNull ?: config.enabled
    val prefs: CardOverlayPrefs = OverlaySchema.withoutUnlistedImages(
        if (saved != null) OverlaySchema.parse(saved) else OverlaySchema.parse(config.defaults), urls.keys,
    )
    val support = OverlayServerSupport(revision.takeIf { it > 0 }, OverlaySchema.storedOverlayIds(saved))
    fun imageUrl(ref: String) = urls[ref]
}
