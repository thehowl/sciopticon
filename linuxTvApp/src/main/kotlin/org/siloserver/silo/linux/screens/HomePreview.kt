package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.metadata.DescriptionTranslationController
import org.siloserver.silo.model.catalog.EpisodeLabel
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.catalog.OverlaySummary
import org.siloserver.silo.model.metadata.MetadataAiOnView
import org.siloserver.silo.model.section.SectionItem
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.overlays.OverlayDataExtractor
import org.siloserver.silo.overlays.OverlayId
import org.siloserver.silo.overlays.OverlayRegistry
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Only a focused, featured card counts as a view for automatic translation. */
@Composable
internal fun homePreviewDetail(
    app: SiloAppState,
    item: SectionItem?,
    focused: Boolean,
    translate: Boolean,
    onTranslated: () -> Unit,
): ItemDetail? {
    val id = item?.contentId
    val status by app.translationFeature.status.collectAsState()
    val automatic = translate && status.onView == MetadataAiOnView.Auto && !item?.pendingTranslationLanguage.isNullOrBlank()
    val controller = remember(app.activeProfile?.id) { DescriptionTranslationController(app.translations) { delay(it) } }
    var detail by remember(controller, id) { mutableStateOf<ItemDetail?>(null) }
    LaunchedEffect(controller, id, focused, automatic) {
        if (!focused || id.isNullOrBlank()) return@LaunchedEffect
        if (!automatic) {
            delay(450)
            if (detail == null) detail = app.catalogRepository.getItemDetailForPrefetch(id).getOrNull()
            return@LaunchedEffect
        }
        delay(1_000)
        // The Home row can still name a previous metadata language. Check
        // live detail with the current profile before asking for a translation.
        suspend fun refresh(owner: AuthScopeSnapshot?): ItemDetail? {
            val current = app.translations.refreshDetail(id, owner).getOrNull() ?: return null
            currentCoroutineContext().ensureActive()
            if (!app.translations.isCurrent(owner)) return null
            detail = current
            return current
        }
        val fresh = refresh(app.translations.captureAuthority()) ?: return@LaunchedEffect
        val target = fresh.pendingTranslationLanguage?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (!controller.claimAutoFire(id, target)) return@LaunchedEffect
        controller.translate(id, target, { owner ->
            val update = refresh(owner)
            if (update == null) target else update.pendingTranslationLanguage?.takeIf { it.isNotBlank() }
        }, {
            app.trace("home-description-translated")
            onTranslated()
        })
    }
    return detail
}

internal fun OverlaySummary.formatSummary(): String? {
    val badge = OverlayRegistry.def(OverlayId.ResolutionHdrAudio) ?: return null
    val summary = badge.getValue(OverlayDataExtractor.fromSummary(this))?.toDisplayString() ?: return null
    val channels = audioChannels?.trim()?.takeIf { it.isNotEmpty() && !audio.isNullOrBlank() }
    return if (channels == null) summary else "$summary $channels"
}

internal fun ItemDetail.homeCredits(): String {
    val date = airDate?.takeUnless { type == "episode" && EpisodeLabel.airDate(episodeLabels, it) != null }
        ?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }
    val names = cast.sortedBy { it.order }.map { it.name.trim() }.filter { it.isNotEmpty() }.take(3)
    return listOfNotNull(date?.let { "Aired " + it.format(DateTimeFormatter.ofPattern("MMM d, yyyy")) },
        names.joinToString().takeIf { it.isNotEmpty() }).joinToString("    ·    ")
}
