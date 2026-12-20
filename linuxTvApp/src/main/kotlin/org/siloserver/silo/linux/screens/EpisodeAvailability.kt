package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.siloserver.silo.linux.app.LocalSpoilers
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.ui.BackdropCard
import org.siloserver.silo.linux.ui.artworkRef
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.catalog.EpisodeCodeStyle
import org.siloserver.silo.model.catalog.EpisodeGap
import org.siloserver.silo.model.catalog.EpisodeGapKind
import org.siloserver.silo.model.catalog.EpisodeGaps
import org.siloserver.silo.model.catalog.EpisodeLabel
import org.siloserver.silo.model.catalog.EpisodeListItem
import org.siloserver.silo.model.catalog.EpisodeRailEntry
import org.siloserver.silo.model.catalog.EpisodeRange
import org.siloserver.silo.model.catalog.GapImage
import org.siloserver.silo.model.catalog.ItemDetail
import org.siloserver.silo.model.catalog.MissingRun
import org.siloserver.silo.model.catalog.Season
import org.siloserver.silo.model.catalog.isSpecialsForDisplay
import org.siloserver.silo.viewmodel.EpisodeGapsController
import org.siloserver.silo.viewmodel.GapRequestState
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun rememberGapController(app: SiloAppState, libraryId: Int?): EpisodeGapsController {
    val scope = rememberCoroutineScope()
    return remember(app, libraryId) {
        EpisodeGapsController(app.catalogRepository, app.requests, app.requestsFeature, scope, libraryId) {
            LocalDate.now().toString()
        }
    }
}

@Composable
internal fun episodeCards(
    controller: EpisodeGapsController,
    season: Season,
    episodes: List<EpisodeListItem>,
    unfolded: Set<String>,
): List<EpisodeRailEntry> {
    val state by controller.state.collectAsState()
    val missing = state.unavailable[season.contentId].orEmpty().filter { it.seasonNumber == season.seasonNumber }
    var today by remember { mutableStateOf(LocalDate.now()) }
    LaunchedEffect(controller, season.contentId, today) {
        controller.load(season.contentId)
        val now = ZonedDateTime.now()
        delay(Duration.between(now, today.plusDays(1).atStartOfDay(now.zone)).toMillis() + 1)
        today = LocalDate.now()
    }
    return remember(episodes, missing, today, unfolded) {
        EpisodeGaps.rail(episodes, missing, today.toString(), unfolded)
    }
}

internal fun seasonLabel(number: Int?): String = when (number) {
    null -> "Season"
    0 -> "Specials"
    else -> "Season $number"
}

// Provider titles can be in another language or repeated across seasons.
internal fun Season.label() = seasonLabel(if (isSpecialsForDisplay()) 0 else seasonNumber)

internal fun ItemDetail.forDisplay(): ItemDetail = when (val kind = type.trim().lowercase()) {
    "season" -> copy(type = kind, title = seasonLabel(if (isSpecials == true) 0 else seasonNumber), logoUrl = null)
    "series", "episode" -> if (type == kind) this else copy(type = kind)
    else -> this
}

internal fun EpisodeListItem.label(labels: String?, prefix: String = "S$seasonNumber · "): String =
    EpisodeLabel.englishAirDate(labels, airDate)
        ?: "${prefix}E$episodeNumber" + EpisodeRange.end(this)?.let { "–E$it" }.orEmpty()

private val dateFormat = DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH)

// Calendar dates stay on their published day. A timestamp names an instant.
internal fun detailDate(raw: String?): String? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return runCatching {
        val date = if ('T' in value) OffsetDateTime.parse(value).atZoneSameInstant(ZoneId.systemDefault()).toLocalDate()
            else LocalDate.parse(value)
        date.format(dateFormat)
    }.getOrDefault(value)
}

// A date-labeled episode already has the date in its heading.
internal fun airDateFact(airDate: String?, labels: String?): String? =
    if (EpisodeLabel.airDate(labels, airDate) == null) detailDate(airDate) else null

private fun EpisodeGap.airing(): String {
    val date = episode.airDate.orEmpty().take(10)
    val label = runCatching { LocalDate.parse(date).format(dateFormat) }.getOrDefault(date)
    return if (kind == EpisodeGapKind.Upcoming) "Airs $label" else "Aired $label"
}

internal fun EpisodeGap.availability(labels: String?): String {
    val status = if (kind == EpisodeGapKind.Upcoming) "Upcoming" else "Missing"
    return if (EpisodeLabel.englishAirDate(labels, episode.airDate) == null) "$status   ·   ${airing()}" else status
}

private fun MissingRun.label() = "S$seasonNumber E${first.episodeNumber}–E${last.episodeNumber}"

internal data class EpisodePreviewText(val heading: String, val description: String, val facts: String = "")

internal fun MissingRun.preview() = EpisodePreviewText(label(), "${gaps.size} missing episodes")

@Composable
internal fun UnavailableCard(
    entry: EpisodeRailEntry, season: Season, poster: String?, labels: String?, focused: Boolean, open: () -> Unit,
) {
    val gap = (entry as? EpisodeRailEntry.Gap)?.gap
    if (gap != null) {
        val image = EpisodeGaps.artwork(gap.episode, GapImage(season.posterUrl, season.posterThumbhash), GapImage(poster, null),
            LocalSpoilers.current.hidesImage(unwatched = true))
        val date = EpisodeLabel.englishAirDate(labels, gap.episode.airDate)
        val title = gap.episode.title.orEmpty().ifBlank { "Episode" }
        BackdropCard(
            title = if (date != null) title else "S${entry.seasonNumber} E${gap.episodeNumber} · $title",
            image = image?.let { it.url.artworkRef(it.thumbhash) }, focused = focused, width = 246.dp, fallbackLabel = "",
            unavailable = if (gap.kind == EpisodeGapKind.Upcoming) "Upcoming" else "Missing",
            caption = gap.airing(), onClick = open,
        )
        return
    }
    val run = when (entry) {
        is EpisodeRailEntry.Stack -> entry.run
        is EpisodeRailEntry.Fold -> entry.run
        else -> return
    }
    val label = if (entry is EpisodeRailEntry.Stack) "Show ${run.gaps.size} missing episodes" else "Collapse missing episodes"
    BackdropCard(run.label(), null, focused,
        width = 246.dp, fallbackLabel = label, onClick = open)
}

@Composable
internal fun UnavailableOptions(
    controller: EpisodeGapsController, gap: EpisodeGap, owner: Season, labels: String?, back: () -> Unit,
) {
    val state by controller.state.collectAsState()
    val episode = gap.episode
    val season = episode.seasonNumber
    val name = owner.label()
    val offer = if (gap.kind == EpisodeGapKind.Missing) state.requestState(season) else GapRequestState.None
    val status = when (offer) {
        GapRequestState.Requested -> "$name requested"
        GapRequestState.Pending -> "Checking the season request"
        GapRequestState.Notifying -> "Notifications on for ${name.lowercase()}"
        else -> if (gap.kind == EpisodeGapKind.Upcoming) "Upcoming" else "Missing from this library"
    }
    val spoilers = LocalSpoilers.current
    val info = episode.overview?.takeUnless { spoilers.hidesOverview(true) || it.isBlank() }
    val options = buildList {
        add(TvOption("Back", back))
        when (offer) {
            GapRequestState.Requestable -> if ((state.seasonRequests[season]?.request?.catalogSeasonId ?: owner.contentId) == owner.contentId) {
                add(TvOption("Request ${name.lowercase()}") { controller.request(season) })
            }
            GapRequestState.NotifyMe -> add(TvOption("Notify me when available") { controller.toggleFollow(season) })
            GapRequestState.Notifying -> add(TvOption("Stop notifications") { controller.toggleFollow(season) })
            else -> Unit
        }
    }
    val code = EpisodeLabel.englishText(season, gap.episodeNumber, labels, episode.airDate, EpisodeCodeStyle.Spaced)
    TvOptionList("$code   ${episode.title.orEmpty()}", options, back,
        hint = listOfNotNull("$status   ·   ${gap.airing()}", info?.markTranslation(episode.machineTranslatedFields)).joinToString("\n\n"),
        error = state.requestError?.text?.toDisplayString(),
        busy = state.requestingSeason != null || state.followPending, busyLabel = "Updating request…")
}
