package org.siloserver.silo.linux.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.CalendarReturn
import org.siloserver.silo.linux.app.toDisplayString
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.playback.EpisodeLocation
import org.siloserver.silo.linux.ui.LoadingView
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
import org.siloserver.silo.viewmodel.CalendarUiState
import org.siloserver.silo.viewmodel.CalendarViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs

private fun CalendarItem.displayAirTime(clock: DateTimeFormatter): String? {
    val broadcast = airAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
    if (broadcast != null) return clock.format(broadcast)
    // Older servers send a wall clock without a usable offset, or midnight for date-only releases.
    val local = airTime?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
    return local?.takeUnless { it == LocalTime.MIDNIGHT }?.format(clock)
}

private enum class CalendarZone { Filters, Week, Days, Releases, Alternatives }

private fun weekLabel(start: LocalDate): String {
    val end = start.plusDays(6)
    val full = DateTimeFormatter.ofPattern("MMM d, yyyy")
    val first = if (start.year == end.year) DateTimeFormatter.ofPattern("MMM d") else full
    return "${start.format(first)} – ${end.format(full)}"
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
        app.calendarReturn = null
        onDispose { if (app.calendarReturn?.calendar !== calendar) calendar.viewModelScope.cancel() }
    }
    // A new view model loads once on creation. Revalidate cached rows when
    // returning from detail or bringing the window back to the foreground.
    var shown by remember { mutableStateOf(returning != null) }
    if (LocalWindowInfo.current.isWindowFocused) LaunchedEffect(calendar) {
        if (shown) calendar.load()
        shown = true
    }
    var zone by remember { mutableStateOf(if (returning == null) CalendarZone.Days else CalendarZone.Releases) }
    var card by remember { mutableStateOf(returning) }
    val state = calendar.uiState.collectAsState().value
    val days = state.weekDates
    val releases = days.filter { state.itemsFor(it).isNotEmpty() }
    val alternatives = filters - state.filter
    var alternative by remember(state.filter) { mutableIntStateOf(0) }
    val titles = state.itemsFor(state.selectedDay)
    val target = card
    val index = if (target == null) 0 else titles.indices
        .filter { titles[it].contentId == target.contentId }.minByOrNull { abs(it - target.index) }
        ?: minOf(target.index, titles.lastIndex.coerceAtLeast(0))
    val focused = LocalContentFocused.current
    LaunchedEffect(zone, state, target) {
        if (state.isLoading || state.isRefreshing) return@LaunchedEffect
        if (zone == CalendarZone.Alternatives && releases.isNotEmpty()) zone = CalendarZone.Days
        if (zone != CalendarZone.Releases) return@LaunchedEffect
        if (releases.isEmpty()) {
            card = null
            zone = CalendarZone.Days
            return@LaunchedEffect
        }
        // Silo can correct an air date while detail is open. Prefer the
        // same episode, then the nearest remaining day and slot.
        if (target != null && titles.getOrNull(index)?.contentId != target.contentId) {
            val origin = days.indexOf(state.selectedDay)
            val nearest = releases.sortedBy { abs(days.indexOf(it) - origin) }
            val day = nearest.firstOrNull { iso -> state.itemsFor(iso).any { it.contentId == target.contentId } }
                ?: nearest.first()
            if (day != state.selectedDay) {
                calendar.selectDay(day)
                return@LaunchedEffect
            }
        }
        val item = titles.getOrNull(index) ?: return@LaunchedEffect
        val current = CalendarReturn(calendar, item.contentId, index)
        if (current != target) card = current
        else app.trace("calendar-focus:index=$index:episode=${item.episodeNumber}:day=${state.selectedDay}")
    }
    LaunchedEffect(state.weekStart, state.isLoading, state.isRefreshing, state.filter, state.error) {
        if (!state.isLoading && !state.isRefreshing) app.trace("calendar:${state.weekStart}:${state.filter}:ok=${state.error == null}")
    }
    fun changeWeek(delta: Int) {
        card = null
        if (delta < 0) calendar.prevWeek() else calendar.nextWeek()
    }
    fun changeFilter(filter: String) {
        card = null
        calendar.setFilter(filter)
    }
    fun selectDay(iso: String) {
        if (iso != state.selectedDay) card = null
        calendar.selectDay(iso)
    }
    fun browse(iso: String) {
        val slot = if (iso == state.selectedDay) index else 0
        val item = state.itemsFor(iso).getOrNull(slot) ?: return
        calendar.selectDay(iso)
        card = CalendarReturn(calendar, item.contentId, slot)
        zone = CalendarZone.Releases
    }
    fun step(delta: Int) {
        when (zone) {
            CalendarZone.Filters -> filters.getOrNull(filters.indexOf(state.filter) + delta)?.let(::changeFilter)
            CalendarZone.Week -> changeWeek(delta)
            CalendarZone.Days -> {
                val next = LocalDate.parse(state.selectedDay).plusDays(delta.toLong()).toString()
                if (next !in days) changeWeek(delta)
                selectDay(next)
            }
            CalendarZone.Releases -> {
                val next = index + delta
                titles.getOrNull(next)?.let { card = CalendarReturn(calendar, it.contentId, next) }
            }
            CalendarZone.Alternatives -> alternative = (alternative + delta).coerceIn(0, alternatives.lastIndex)
        }
    }
    fun enterAgenda() {
        if (state.isLoading || state.isRefreshing || state.error != null) return
        if (releases.isEmpty()) {
            zone = CalendarZone.Alternatives
        } else {
            // Landing on an empty day still gives the viewer a way into the week's releases.
            browse(releases.firstOrNull { it >= state.selectedDay } ?: releases.last())
        }
    }
    fun open(iso: String, i: Int) {
        val item = state.itemsFor(iso).getOrNull(i) ?: return
        calendar.selectDay(iso)
        app.calendarReturn = CalendarReturn(calendar, item.contentId, i)
        val episode = if (item.isEpisode) EpisodeLocation.from(item.seriesId, item.seasonNumber, item.episodeNumber, item.contentId) else null
        if (episode != null) app.openSeries(episode, null, item.title)
        else app.openDetail(item.detailContentId, null, item.title, if (item.isEpisode) "series" else item.type)
    }
    SideEffect {
        input.handler = handler@{ action ->
            when (action) {
                TvAction.Up -> when (zone) {
                    CalendarZone.Filters -> return@handler false
                    CalendarZone.Days, CalendarZone.Week -> zone = CalendarZone.Filters
                    CalendarZone.Alternatives -> zone = CalendarZone.Days
                    CalendarZone.Releases -> {
                        val previous = releases.lastOrNull { it < state.selectedDay }
                        if (previous == null) zone = CalendarZone.Days else browse(previous)
                    }
                }
                TvAction.Down -> when (zone) {
                    CalendarZone.Filters, CalendarZone.Week -> zone = CalendarZone.Days
                    CalendarZone.Days -> enterAgenda()
                    CalendarZone.Releases -> releases.firstOrNull { it > state.selectedDay }?.let(::browse)
                    CalendarZone.Alternatives -> Unit
                }
                TvAction.Left -> step(-1)
                TvAction.Right -> step(1)
                TvAction.Options -> zone = if (zone == CalendarZone.Week) CalendarZone.Days else CalendarZone.Week
                TvAction.Back -> when (zone) {
                    CalendarZone.Week, CalendarZone.Releases, CalendarZone.Alternatives -> zone = CalendarZone.Days
                    else -> return@handler false
                }
                TvAction.PlayPause -> {
                    card = null
                    zone = CalendarZone.Days
                    calendar.goToToday()
                }
                TvAction.Select -> when {
                    state.error != null -> calendar.refresh()
                    zone == CalendarZone.Filters || zone == CalendarZone.Week -> zone = CalendarZone.Days
                    zone == CalendarZone.Days -> enterAgenda()
                    zone == CalendarZone.Releases -> open(state.selectedDay, index)
                    else -> {
                        zone = CalendarZone.Days
                        changeFilter(alternatives[alternative])
                    }
                }
                else -> return@handler false
            }
            true
        }
    }
    val date = remember { DateTimeFormatter.ofPattern("EEE d") }
    val week = remember(state.weekStart) { weekLabel(LocalDate.parse(state.weekStart)) }
    Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            filters.forEach { filter ->
                val selected = state.filter == filter
                TvPillButton(filter.replaceFirstChar { it.uppercase() }, focused && zone == CalendarZone.Filters && selected,
                    { zone = CalendarZone.Filters; changeFilter(filter) }, selected = selected)
            }
            Spacer(Modifier.weight(1f))
            Text("‹", Modifier.clickable(onClickLabel = "Previous week") { zone = CalendarZone.Week; changeWeek(-1) }.padding(horizontal = 16.dp),
                color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall)
            TvPillButton(week, focused && zone == CalendarZone.Week, { zone = CalendarZone.Week }, selected = true)
            Text("›", Modifier.clickable(onClickLabel = "Next week") { zone = CalendarZone.Week; changeWeek(1) }.padding(horizontal = 16.dp),
                color = TvColors.OnSurface, style = MaterialTheme.typography.displaySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            days.forEach { iso ->
                val count = state.itemsFor(iso).size
                val label = if (iso == state.today) "Today" else LocalDate.parse(iso).format(date)
                val selected = iso == state.selectedDay
                TvPillButton(if (count == 0) label else "$label  ·  $count",
                    focused && zone == CalendarZone.Days && selected, { zone = CalendarZone.Days; selectDay(iso) },
                    modifier = Modifier.weight(1f), selected = selected)
            }
        }
        val action = when (zone) {
            CalendarZone.Filters -> "{Left}{Right} Change filter"
            CalendarZone.Week -> "{Left}{Right} Change week      {Down} Choose day"
            CalendarZone.Days -> "{Left}{Right} Change day"
            CalendarZone.Releases -> "{Move} Browse releases      {Select} Details      {Back} Days"
            CalendarZone.Alternatives -> "{Left}{Right} Choose filter      {Select} Apply"
        }
        val jump = if (zone == CalendarZone.Week) "" else "      {Options} Jump by week"
        PromptText("$action$jump      {PlayPause} Today      {SeekBack}{SeekForward} Switch tabs",
            style = MaterialTheme.typography.bodyMedium, color = TvColors.SecondaryText)
        when {
            state.isLoading || state.isRefreshing -> LoadingView("Loading calendar…")
            state.error != null -> PromptText("${state.error?.toDisplayString()}   ·   {Select} Retry", color = TvColors.Error)
            releases.isEmpty() -> Column(Modifier.fillMaxWidth().padding(top = 64.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
                val message = when (state.filter) {
                    CalendarFilter.Following -> "No releases from shows you follow this week"
                    CalendarFilter.Trending -> "No trending releases this week"
                    else -> "Nothing scheduled this week"
                }
                Text(message, color = TvColors.OnSurface, style = MaterialTheme.typography.headlineLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    alternatives.forEachIndexed { i, filter ->
                        TvPillButton("Show ${filter.replaceFirstChar { it.uppercase() }}",
                            focused && zone == CalendarZone.Alternatives && alternative == i,
                            { zone = CalendarZone.Days; changeFilter(filter) }, selected = true)
                    }
                }
            }
            else -> CalendarAgenda(state, days, index, focused && zone == CalendarZone.Releases, ::open)
        }
    }
}

@Composable
private fun CalendarAgenda(
    state: CalendarUiState,
    days: List<String>,
    index: Int,
    focused: Boolean,
    open: (String, Int) -> Unit,
) {
    val clock = remember { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault()) }
    val date = remember { DateTimeFormatter.ofPattern("EEEE, MMMM d") }
    val day = days.indexOf(state.selectedDay).coerceAtLeast(0)
    val agenda = rememberLazyListState(day)
    LaunchedEffect(day, state.weekStart, focused, index) { agenda.scrollToItem(day) }
    LazyColumn(state = agenda, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        itemsIndexed(days, key = { _, iso -> iso }) { row, iso ->
            val titles = state.itemsFor(iso)
            val selected = row == day
            // Leave room to put Sunday at the top even when it has no releases.
            val fill = if (row == days.lastIndex) Modifier.fillParentMaxHeight() else Modifier
            Column(fill) {
                val heading = LocalDate.parse(iso).format(date)
                Text(if (iso == state.today) "Today  ·  $heading" else heading, color = TvColors.OnSurface,
                    style = MaterialTheme.typography.headlineMedium)
                if (titles.isEmpty()) {
                    Text("Nothing scheduled", Modifier.padding(vertical = 8.dp), color = TvColors.SecondaryText)
                    return@Column
                }
                val slot = if (selected) index else 0
                val offset = (slot - 1).coerceAtLeast(0)
                val list = rememberLazyListState(offset)
                LaunchedEffect(slot, selected && focused) { list.scrollToItem(offset) }
                LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(20.dp), contentPadding = PaddingValues(12.dp)) {
                    itemsIndexed(titles) { i, item ->
                        val code = if (item.isEpisode) listOfNotNull(
                            item.seasonNumber?.let { "S$it" }, item.episodeNumber?.let { "E$it" },
                        ).joinToString(" · ").ifBlank { "Episode" } else null
                        val caption = if (code == null) "Movie" else
                            listOfNotNull(code, item.episodeTitle?.takeIf { it.isNotBlank() }).joinToString(" · ")
                        PosterCard(item.title, item.posterUrl.artworkRef(item.posterThumbhash), focused && selected && index == i,
                            fallbackLabel = code ?: item.title, mediaType = item.type,
                            badges = item.badges.mapNotNull { calendarBadgeLabel(it)?.toDisplayString() }.distinct(),
                            airTime = item.displayAirTime(clock),
                            status = if (item.watched) CardWatchStatus.Watched else CardWatchStatus.None,
                            caption = caption, onClick = { open(iso, i) })
                    }
                }
            }
        }
    }
}
