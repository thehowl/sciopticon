package org.siloserver.silo.viewmodel

import org.siloserver.silo.model.catalog.MediaItemUserState
import org.siloserver.silo.model.section.ResolvedSection
import org.siloserver.silo.model.section.SectionItem
import org.siloserver.silo.repository.MembershipActions
import org.siloserver.silo.repository.port.MembershipPort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RecommendationMembershipTest {
    private val movie = SectionItem("film", "movie", "Film", userState = MediaItemUserState(notInterested = false))
    private val series = SectionItem("show", "series", "Show")
    private val picks = ResolvedSection("1", "recommended_for_you", "Picks", items = listOf(movie, series),
        itemLimit = 2, totalCount = 8)
    private val recent = ResolvedSection("2", "recently_added", "Recent", items = listOf(movie), totalCount = 1)
    private val key = MembershipActions.Key(movie.contentId, MembershipPort.Kind.NOT_INTERESTED)
    private val change = MembershipActions.Intent(key, present = true, generation = 3, revision = 42)

    @Test
    fun onlyRecommendationsLoseCardsAndCounts() {
        val sections = listOf(picks, recent, picks.copy(id = "3", items = listOf(movie), totalCount = 1))
        val kept = sections.removingNotInterested(movie.contentId)
        assertEquals(listOf(picks.copy(items = listOf(series), totalCount = 7), recent), kept)
    }

    @Test
    fun onlyNewConfirmedChangesFromThisProfileOverrideTheRead() {
        val read = RecommendationMembershipRead(3, emptySet())
        val pending = mapOf(key to MembershipActions.Action(change))
        val confirmed = mapOf(key to MembershipActions.Action(change, baseline = change))
        val rows = listOf(recent)
        assertEquals(rows, read.project(rows, pending, 3, discover = true))
        assertTrue(read.project(rows, confirmed, 3, discover = true).isEmpty())
        assertEquals(true, read.project(rows, confirmed, 3, discover = false).single().items.single().userState?.notInterested)
        assertTrue(read.project(rows, emptyMap(), 4, discover = true).isEmpty())
        assertEquals(rows, read.copy(witnesses = setOf(change)).project(rows, confirmed, 3, discover = true))
    }
}
