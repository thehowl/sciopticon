package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.SectionFocus
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.ui.ImageCache
import org.siloserver.silo.linux.ui.titleLogo
import org.siloserver.silo.metadata.DescriptionTranslationController
import org.siloserver.silo.model.catalog.EpisodeLabel
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.catalog.OverlaySummary
import org.siloserver.silo.model.metadata.MetadataAiOnView
import org.siloserver.silo.model.section.ResolvedSection
import org.siloserver.silo.model.section.SectionItem
import org.siloserver.silo.model.settings.SettingKeys
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.getOrNull
import org.siloserver.silo.overlays.OverlayDataExtractor
import org.siloserver.silo.overlays.OverlayId
import org.siloserver.silo.overlays.OverlayRegistry
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal class HomePreview(val detail: ItemDetail?, val logo: ImageBitmap?)

// Keep the next two horizontal steps and the landing card in each adjoining row warm.
// Each keyed slot travels with the title. Leaving the window cancels its pending work.
@Composable
internal fun homePreview(
    app: SiloAppState,
    rows: List<ResolvedSection>,
    focus: SectionFocus,
    focused: Boolean,
    translate: Boolean,
    onTranslated: () -> Unit,
): HomePreview {
    val item = rows[focus.row].items.getOrNull(focus.column)
    val nearby = remember(rows, focus) {
        buildList {
            val row = rows[focus.row].items
            for (step in listOf(0, -1, 1, -2, 2)) row.getOrNull(focus.column + step)?.let(::add)
            for (index in listOf(focus.row - 1, focus.row + 1)) {
                val other = rows.getOrNull(index)?.items ?: continue
                other.getOrNull(minOf(focus.column, other.lastIndex))?.let(::add)
            }
        }.filter { it.contentId.isNotBlank() }.distinctBy { it.contentId }
    }
    val language = app.viewing.value(SettingKeys.CATALOG_METADATA_LANGUAGE)
    val controller = remember(app.homeViewModel, app.activeProfile?.id, language) {
        DescriptionTranslationController(app.translations) { delay(it) }
    }
    var preview = HomePreview(null, null)
    for (card in nearby) key(controller, card.contentId) {
        val selected = card.contentId == item?.contentId
        var detail by remember { mutableStateOf<ItemDetail?>(null) }
        LaunchedEffect(focused) {
            if (!focused || detail != null) return@LaunchedEffect
            delay(if (selected) 60 else 140)
            val loaded = app.catalogRepository.getItemDetailForPrefetch(card.contentId).getOrNull()
            if (detail == null) detail = loaded
        }
        val logoUrl = card.logoUrl?.takeIf { it.isNotBlank() } ?: detail?.logoUrl
        val logo = titleLogo(logoUrl.takeIf { app.viewing.titleArt.showTitleArt && (focused || selected) },
            dwellMillis = if (selected) 60 else 140)
        LaunchedEffect(focused, detail?.cast) {
            if (!focused) return@LaunchedEffect
            val cast = detail?.cast ?: return@LaunchedEffect
            delay(180)
            cast.sortedBy { it.order }.take(3).forEach { actor ->
                actor.photoUrl?.trim()?.takeIf { it.isNotEmpty() }?.let { ImageCache.load(it) }
            }
        }
        if (selected) {
            preview = HomePreview(detail, logo)
            translatePreview(app, card, controller, focused && translate, { detail = it }, onTranslated)
        }
    }
    return preview
}

/** Speculative reads never count as a view or trigger translation. */
@Composable
private fun translatePreview(
    app: SiloAppState,
    item: SectionItem,
    controller: DescriptionTranslationController,
    translate: Boolean,
    update: (ItemDetail) -> Unit,
    onTranslated: () -> Unit,
) {
    val id = item.contentId
    val status by app.translationFeature.status.collectAsState()
    val automatic = translate && status.onView == MetadataAiOnView.Auto && !item.pendingTranslationLanguage.isNullOrBlank()
    LaunchedEffect(controller, id, automatic) {
        if (!automatic) return@LaunchedEffect
        delay(1_000)
        // The Home row can still name a previous metadata language. Check
        // live detail with the current profile before asking for a translation.
        suspend fun refresh(owner: AuthScopeSnapshot?): ItemDetail? {
            val current = app.translations.refreshDetail(id, owner).getOrNull() ?: return null
            currentCoroutineContext().ensureActive()
            if (!app.translations.isCurrent(owner)) return null
            update(current)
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
