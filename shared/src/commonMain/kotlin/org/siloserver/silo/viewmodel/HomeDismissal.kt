package org.siloserver.silo.viewmodel

import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.isEpisodeItemType
import org.siloserver.silo.model.section.PLAYBACK_SECTION_TYPES
import org.siloserver.silo.model.section.ResolvedSection
import org.siloserver.silo.model.section.SectionItem

/**
 * Which Home list a card's dismissal goes to, and so what its menu calls it.
 *
 * The server keys the two lists differently. An in-progress card is dismissed
 * on `continue_watching` against its exact `progress_updated_at`, so resuming
 * playback brings it back. A Next Up episode has no progress row; it is
 * dismissed on `next_up`, keyed by its series. Progress wins when a card has
 * both, as on Apple.
 */
class HomeDismissal private constructor(val surface: String, val anchor: String, val menuLabel: String) {
    companion object {
        /** Home rows whose cards can be removed. */
        val sectionTypes = PLAYBACK_SECTION_TYPES

        /** Null when neither list can represent the card, which then has no remove action. */
        fun of(item: SectionItem) = of(item.progressUpdatedAt, item.seriesId)
        fun of(item: BrowseItem) = of(item.progressUpdatedAt, item.seriesId)

        private fun of(progressUpdatedAt: String?, seriesId: String?): HomeDismissal? {
            progressUpdatedAt?.takeIf { it.isNotBlank() }?.let {
                return HomeDismissal("continue_watching", it, "Remove from Continue Watching")
            }
            seriesId?.takeIf { it.isNotBlank() }?.let {
                return HomeDismissal("next_up", it, "Remove from Next Up")
            }
            return null
        }
    }
}

/** For one library and viewer. Keep an acknowledged removal through stale reads only. */
class ProgressDismissals(val generation: Long) {
    private val confirmed = mutableMapOf<String, SectionItem>()

    fun confirm(item: SectionItem) {
        confirmed[item.contentId] = item
    }

    fun applyTo(rows: List<ResolvedSection>): List<ResolvedSection> {
        if (confirmed.isEmpty()) return rows
        val observed = rows.filter { it.sectionType in HomeDismissal.sectionTypes }.flatMap { it.items }
        confirmed.values.removeAll { old ->
            observed.none { it.contentId == old.contentId && it.progressUpdatedAt == old.progressUpdatedAt && it.seriesId == old.seriesId }
        }
        if (confirmed.isEmpty()) return rows
        val shows = confirmed.values.mapNotNull { it.droppedSeriesId() }.toSet()
        return rows.removingFromProgressRows {
            it.contentId in confirmed || it.contentId in shows || it.seriesId in shows
        }
    }
}

/**
 * The show the server drops when this card is dismissed from either list: an
 * episode's series, or the series itself. Movies and books go one card at a
 * time, including an audiobook that belongs to a book series.
 */
internal fun SectionItem.droppedSeriesId(): String? = droppedSeriesId(type, contentId, seriesId)

/** A dismissal on a section's full page removes every card with the same key. */
val BrowseItem.progressDismissalKey: String
    get() = droppedSeriesId(type, contentId, seriesId) ?: contentId

private fun droppedSeriesId(type: String, contentId: String, seriesId: String?): String? = when {
    type.trim().equals("series", ignoreCase = true) -> contentId
    isEpisodeItemType(type) -> seriesId?.takeIf { it.isNotBlank() }
    else -> null
}
