package org.siloserver.silo.linux.screens

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.AppRoute
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.RemoteImage
import org.siloserver.silo.linux.ui.TvCardShape
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.notifications.NotificationPreferencesUpdate
import org.siloserver.silo.model.notifications.NotificationRow
import org.siloserver.silo.model.notifications.NotificationType
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.repository.NotificationsError
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun ViewerUpdates(app: SiloAppState) {
    val profile = app.activeProfile ?: return
    LaunchedEffect(app.accessChanges, profile.id) {
        app.accessChanges.changes.collect { app.viewerAccessChanged() }
    }
    if (!LocalWindowInfo.current.isWindowFocused) return
    when (app.route) {
        AppRoute.Shell, AppRoute.Settings, is AppRoute.Notifications, is AppRoute.Detail,
        is AppRoute.Shelf, is AppRoute.Links, is AppRoute.LibraryOptions, is AppRoute.Requests, AppRoute.HomeRows -> Unit
        else -> return
    }
    val repo = app.notifications
    // The catalog connection reports viewer changes even with the inbox off.
    // HomeViewModel defers its row refreshes while another page is visible.
    LaunchedEffect(app.homeRealtime, profile.id) {
        app.homeRealtime.connect(this).join()
    }
    LaunchedEffect(repo, profile.id) {
        // A new ticket is required even when the same profile re-verifies its PIN.
        repo.resetSignals.onStart { emit(Unit) }.collectLatest {
            repo.loadCapability()
            if (repo.capability.value?.inApp?.enabled == true) coroutineScope {
                repo.refresh()
                repo.connectRealtime(this)
            }
        }
    }
    val unread by repo.unreadCount.collectAsState()
    LaunchedEffect(unread) { app.trace("inbox-unread:$unread") }
}

private val dateFormat = DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH).withZone(ZoneId.systemDefault())

private fun NotificationRow.age(now: Instant): String {
    val created = runCatching { Instant.parse(createdAt) }.getOrNull() ?: return ""
    val seconds = now.epochSecond - created.epochSecond
    return when {
        seconds < 60 -> "Now"
        seconds < 3600 -> "${seconds / 60}m ago"
        seconds < 86400 -> "${seconds / 3600}h ago"
        seconds < 604800 -> "${seconds / 86400}d ago"
        else -> dateFormat.format(created)
    }
}

private fun NotificationRow.label(now: Instant): String {
    val event = when (type) {
        NotificationType.EpisodeAvailable -> "New episode"
        NotificationType.RequestFulfilled -> "Request available"
        NotificationType.WatchlistAvailable -> "Available from your watchlist"
        NotificationType.Unknown -> if (rawType == "webhook.auto_disabled") "Webhook disabled" else "Update"
    }
    val episode = if (seasonNumber != null && episodeNumber != null) "S%02dE%02d".format(seasonNumber, episodeNumber) else ""
    val parts = listOf(event, seriesTitle, episode, episodeTitle).filter { it.isNotBlank() }.distinct()
    val date = age(now)
    return (if (isRead) "" else "●  ") + parts.joinToString(" · ") + if (date.isEmpty()) "" else "    ·    $date"
}

@Composable
internal fun NotificationsScreen(app: SiloAppState, route: AppRoute.Notifications) {
    val repo = app.notifications
    val rows by repo.rows.collectAsState()
    val unread by repo.unreadCount.collectAsState()
    val next by repo.nextCursor.collectAsState()
    val preferences by repo.preferences.collectAsState()
    val issue by repo.error.collectAsState()
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(attempt) {
        loading = true
        error = null
        repo.loadCapability()
        if (repo.capability.value?.inApp?.enabled == false) {
            error = "This server has turned off in-app notifications."
            loading = false
            return@LaunchedEffect
        }
        if (attempt > 0 || route.focusedId == null || rows.none { it.id == route.focusedId }) repo.refresh()
        repo.loadPreferences()
        loading = false
        app.trace("notifications:count=${repo.rows.value.size}:unread=${repo.unreadCount.value}:ok=${repo.error.value == null}")
    }
    fun update(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { block() } finally { busy = false }
        }
    }
    fun change(patch: NotificationPreferencesUpdate) {
        update {
            val result = repo.updatePreferences(patch)
            if (result !is ApiResult.Success) error = result.displayError()
            else app.trace("notifications:enabled=${result.data.enabled}:next=${result.data.notifyNextUp}")
        }
    }
    if (loading) {
        RegisterTvInput { if (it == TvAction.Back) app.back() }
        LoadingView("Checking notifications…")
        return
    }
    if (repo.capability.value?.inApp?.enabled == false) {
        TvOptionList("Notifications", listOf(TvOption("Refresh") { attempt++ }), { app.back() }, error = error)
        return
    }
    var now by remember(rows) { mutableStateOf(Instant.now()) }
    LaunchedEffect(rows) {
        while (rows.isNotEmpty()) {
            delay(60_000)
            now = Instant.now()
        }
    }
    val options = buildList {
        add(TvOption("Refresh") { attempt++ })
        preferences?.let { prefs ->
            add(TvOption("Notifications    ${if (prefs.enabled) "On" else "Off"}") {
                change(NotificationPreferencesUpdate(enabled = !prefs.enabled))
            })
            add(TvOption("Up Next alerts    ${if (prefs.notifyNextUp) "On" else "Off"}") {
                change(NotificationPreferencesUpdate(notifyNextUp = !prefs.notifyNextUp))
            })
        }
        if (unread > 0) add(TvOption("Mark all as read") { update { repo.markAllRead() } })
    }
    val start = options.size
    // Keep the same delivery selected when a newer row arrives or the last
    // unread delivery disappears from the count. The route survives a detail visit.
    val previous = remember { mutableIntStateOf(0) }
    val focus = remember(rows, start) {
        val index = rows.indexOfFirst { it.id == route.focusedId }
        mutableIntStateOf(if (index >= 0) start + index else previous.intValue.coerceAtMost(start - 1))
    }
    val selected = rows.getOrNull(focus.intValue - start)
    SideEffect {
        route.focusedId = selected?.id
        previous.intValue = focus.intValue
    }
    val nearEnd = selected != null && focus.intValue >= start + rows.size - 3
    var paging by remember { mutableStateOf(false) }
    LaunchedEffect(nearEnd, next) {
        if (!nearEnd || issue != null) return@LaunchedEffect
        val cursor = next ?: return@LaunchedEffect
        paging = true
        try { repo.loadMore(cursor) } finally { paging = false }
    }
    val deliveries = buildList {
        rows.forEach { row ->
            add(TvOption(row.label(now)) {
                update {
                    if (!row.isRead) repo.markRead(row.id)
                    val episode = row.episodeId?.trim()
                    val series = row.seriesId?.trim()
                    val library = row.libraryId?.toIntOrNull()
                    when {
                        !episode.isNullOrEmpty() -> app.openEpisode(episode, library, series, row.seasonNumber, row.seriesTitle)
                        !series.isNullOrEmpty() -> app.openDetail(series, library)
                        else -> error = "No title link is available for this notification."
                    }
                }
            })
        }
        next?.let { cursor -> add(TvOption(if (paging) "Loading…" else "Load earlier notifications") {
            if (!paging) update { repo.loadMore(cursor) }
        }) }
    }
    val message = when (issue) {
        NotificationsError.RefreshFirst -> "Refresh before marking notifications as read."
        NotificationsError.MarkAllUnconfirmed, NotificationsError.ReadUnconfirmed -> "Read status wasn't confirmed. Refresh to check."
        NotificationsError.OlderFailed -> "Couldn't load earlier notifications."
        null -> null
        else -> "Couldn't refresh notifications. Try again."
    }
    val hint = when {
        rows.isEmpty() -> "No notifications yet."
        selected == null -> "$unread unread    ·    {Select} Select     {Back} Back"
        else -> "$unread unread    ·    {Select} Open title     {Back} Back"
    }
    TvOptionList("Notifications", options + deliveries, { app.back() }, hint, error ?: message, busy, focus = focus, preview = {
        selected?.posterUrl?.takeIf { it.isNotBlank() }?.let {
            RemoteImage(it, Modifier.height(300.dp).width(200.dp).clip(TvCardShape))
        }
    })
}
