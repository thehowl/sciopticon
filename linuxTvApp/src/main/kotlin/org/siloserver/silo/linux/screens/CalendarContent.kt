package org.siloserver.silo.linux.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.CalendarReturn
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.playback.EpisodeLocation
import org.siloserver.silo.linux.ui.EmptyView
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.MediaGlyph
import org.siloserver.silo.linux.ui.PosterCard
import org.siloserver.silo.linux.ui.artworkRef
import org.siloserver.silo.linux.ui.PromptText
import org.siloserver.silo.linux.ui.TvColors
import org.siloserver.silo.linux.ui.TvPillButton
import org.siloserver.silo.model.calendar.CalendarFilter
import org.siloserver.silo.model.calendar.CalendarItem
import org.siloserver.silo.model.calendar.calendarBadgeLabel
import org.siloserver.silo.overlays.CardWatchStatus
import org.siloserver.silo.viewmodel.CalendarFilterStore
import org.siloserver.silo.viewmodel.CalendarViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private fun CalendarItem.displayAirTime(clock: DateTimeFormatter): String? {
    val broadcast = airAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
    if (broadcast != null) return clock.format(broadcast)
    // Older servers send a wall clock without a usable offset, or midnight for date-only releases.
    val local = airTime?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
    return local?.takeUnless { it == LocalTime.MIDNIGHT }?.format(clock)
}

@Composable
internal fun CalendarContent(app: SiloAppState, input: ShellContentInput) {
    val filters = listOf(CalendarFilter.Following, CalendarFilter.Trending, CalendarFilter.All)
    val returning = remember { app.calendarReturn }
    val calendar = remember {
        val server = app.serverRegistry.activeEntry.value
        val key = "calendar:${server?.id}:${server?.accountId}:${app.activeProfile?.id}"
        val store = object : CalendarFilterStore {
            override fun read() = (app.preferences.getString(key)
                ?: app.preferences.getString("calendar:${server?.id}:${app.activeProfile?.id}"))?.takeIf { it in filters }
            override fun write(filter: String) = app.preferences.edit().putString(key, filter).apply()
        }
        returning?.calendar ?: CalendarViewModel(app.calendarRepository, ZoneId.systemDefault().id, { LocalDate.now().toString() }, store)
    }
    DisposableEffect(calendar) {
        if (returning != null) {
            app.calendarReturn = null
            calendar.load()
        }
        onDispose { if (app.calendarReturn?.calendar !== calendar) calendar.viewModelScope.cancel() }
    }
    val state by calendar.uiState.collectAsState()
    val days = state.weekDates
    val day = days.indexOf(state.selectedDay).coerceAtLeast(0)
    val titles = state.itemsFor(state.selectedDay)
    var zone by remember { mutableStateOf(if (returning == null) 1 else 2) }
    var index by remember(state.selectedDay, state.filter) {
        mutableStateOf(if (zone == 2) returning?.index ?: 0 else 0)
    }
    var target by remember(state.selectedDay, state.filter) { mutableStateOf(returning?.contentId.takeIf { zone == 2 }) }
    val list = rememberLazyListState()
    val focused = LocalContentFocused.current
    LaunchedEffect(index, titles, state.isLoading) {
        if (state.isLoading) return@LaunchedEffect
        if (titles.isEmpty() && zone == 2) zone = 1
        val found = titles.indexOfFirst { it.contentId == target }
        index = (if (found >= 0) found else index).coerceAtMost(titles.lastIndex.coerceAtLeast(0))
        if (titles.isNotEmpty()) list.scrollToItem((index - 1).coerceIn(0, titles.lastIndex))
    }
    LaunchedEffect(zone, index, titles) {
        if (zone == 2 && index in titles.indices) app.trace("calendar-focus:index=$index:episode=${titles[index].episodeNumber}")
    }
    LaunchedEffect(state.weekStart, state.isLoading, state.filter, state.error) {
        if (!state.isLoading) app.trace("calendar:${state.weekStart}:${state.filter}:ok=${state.error == null}")
    }
    fun step(delta: Int) {
        target = null
        when (zone) {
            0 -> calendar.setFilter(filters[(filters.indexOf(state.filter) + delta).coerceIn(0, filters.lastIndex)])
            1 -> when (val target = day + delta) {
                -1, days.size -> {
                    val adjacent = LocalDate.parse(state.selectedDay).plusDays(delta.toLong())
                    if (delta < 0) calendar.prevWeek() else calendar.nextWeek()
                    calendar.selectDay(adjacent.toString())
                }
                else -> days.getOrNull(target)?.let(calendar::selectDay)
            }
            2 -> index = (index + delta).coerceIn(0, titles.lastIndex.coerceAtLeast(0))
        }
    }
    fun open(i: Int) {
        val item = titles.getOrNull(i) ?: return
        app.calendarReturn = CalendarReturn(calendar, item.contentId, i)
        val episode = if (item.isEpisode) EpisodeLocation.from(item.seriesId, item.seasonNumber, item.episodeNumber, item.contentId) else null
        if (episode != null) app.openSeries(episode, null, item.title)
        else app.openDetail(item.detailContentId, null, item.title, if (item.isEpisode) "series" else item.type)
    }
    SideEffect {
        input.handler = handler@{ action ->
            when (action) {
                TvAction.Up -> if (zone > 0) zone-- else return@handler false
                TvAction.Down -> if (zone == 0 || titles.isNotEmpty()) zone = (zone + 1).coerceAtMost(2)
                TvAction.Left -> step(-1)
                TvAction.Right -> step(1)
                TvAction.PlayPause -> { target = null; zone = 1; calendar.goToToday() }
                TvAction.Select -> when {
                    state.error != null -> calendar.refresh()
                    zone == 0 -> zone = 1
                    zone == 1 && titles.isNotEmpty() -> zone = 2
                    zone == 2 -> open(index)
                }
                else -> return@handler false
            }
            true
        }
    }
    val clock = remember { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault()) }
    val date = remember { DateTimeFormatter.ofPattern("EEE d") }
    val month = remember { DateTimeFormatter.ofPattern("MMMM yyyy") }
    Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            filters.forEach { filter ->
                val selected = state.filter == filter
                TvPillButton(filter.replaceFirstChar { it.uppercase() }, focused && zone == 0 && selected,
                    { zone = 0; calendar.setFilter(filter) }, selected = selected)
            }
        }
        Text(LocalDate.parse(state.selectedDay).format(month), color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            days.forEachIndexed { i, iso ->
                val count = state.itemsFor(iso).size
                val label = if (iso == state.today) "Today" else LocalDate.parse(iso).format(date)
                TvPillButton(if (count == 0) label else "$label  ·  $count",
                    focused && zone == 1 && i == day, { zone = 1; calendar.selectDay(iso) },
                    modifier = Modifier.weight(1f), selected = i == day)
            }
        }
        val action = when (zone) {
            0 -> "Change filter"
            2 -> "Browse releases      {Select} Details"
            else -> "Change day"
        }
        PromptText("{Left}{Right} $action      {PlayPause} Today      {SeekBack}{SeekForward} Switch tabs",
            style = MaterialTheme.typography.bodyMedium, color = TvColors.SecondaryText)
        when {
            state.isLoading -> LoadingView("Loading calendar…")
            state.error != null -> PromptText("${state.error?.toDisplayString()}   ·   {Select} Retry", color = TvColors.Error)
            titles.isEmpty() -> EmptyView(MediaGlyph.Calendar, "No releases on ${LocalDate.parse(state.selectedDay).format(date)}",
                "Choose another day or change the calendar filter.")
            else -> LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(20.dp), contentPadding = PaddingValues(10.dp)) {
                itemsIndexed(titles) { i, item ->
                    val code = if (item.isEpisode) listOfNotNull(
                        item.seasonNumber?.let { "S$it" }, item.episodeNumber?.let { "E$it" },
                    ).joinToString(" · ").ifBlank { "Episode" } else null
                    val caption = if (code == null) "Movie" else
                        listOfNotNull(code, item.episodeTitle?.takeIf { it.isNotBlank() }).joinToString(" · ")
                    PosterCard(item.title, item.posterUrl.artworkRef(item.posterThumbhash), focused && zone == 2 && index == i,
                        fallbackLabel = code ?: item.title, mediaType = item.type,
                        badges = item.badges.mapNotNull { calendarBadgeLabel(it)?.toDisplayString() }.distinct(),
                        airTime = item.displayAirTime(clock),
                        status = if (item.watched) CardWatchStatus.Watched else CardWatchStatus.None,
                        caption = caption, onClick = { index = i; open(i) })
                }
            }
        }
    }
}
