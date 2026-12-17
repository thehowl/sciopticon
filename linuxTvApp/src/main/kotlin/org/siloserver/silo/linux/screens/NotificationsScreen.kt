package org.siloserver.silo.linux.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.linux.app.displayError
import org.siloserver.silo.linux.input.RegisterTvInput
import org.siloserver.silo.linux.input.TvAction
import org.siloserver.silo.linux.ui.LoadingView
import org.siloserver.silo.linux.ui.TvOption
import org.siloserver.silo.linux.ui.TvOptionList
import org.siloserver.silo.model.notifications.NotificationPreferencesUpdate
import org.siloserver.silo.model.notifications.NotificationRow
import org.siloserver.silo.model.notifications.NotificationType
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.repository.NotificationsError

private fun NotificationRow.label(): String {
    val event = when (type) {
        NotificationType.EpisodeAvailable -> "New episode"
        NotificationType.RequestFulfilled -> "Request available"
        NotificationType.WatchlistAvailable -> "On your watchlist"
        NotificationType.Unknown -> "Update"
    }
    val episode = if (seasonNumber != null && episodeNumber != null) "S${seasonNumber}E$episodeNumber" else ""
    val parts = listOf(event, seriesTitle, episode, episodeTitle, createdAt.take(10))
    return (if (isRead) "" else "●  ") + parts.filter { it.isNotBlank() }.joinToString("   ·   ")
}

@Composable
internal fun NotificationsScreen(app: SiloAppState) {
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
        repo.refresh()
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
    val options = buildList {
        add(TvOption("Refresh") { attempt++ })
        if (repo.capability.value?.inApp?.enabled == false) return@buildList
        preferences?.let { prefs ->
            add(TvOption("Notifications    ${if (prefs.enabled) "On" else "Off"}") {
                change(NotificationPreferencesUpdate(enabled = !prefs.enabled))
            })
            add(TvOption("Up Next alerts    ${if (prefs.notifyNextUp) "On" else "Off"}") {
                change(NotificationPreferencesUpdate(notifyNextUp = !prefs.notifyNextUp))
            })
        }
        if (unread > 0) add(TvOption("Mark all as read") { update { repo.markAllRead() } })
        rows.forEach { row ->
            add(TvOption(row.label()) {
                update {
                    if (!row.isRead) repo.markRead(row.id)
                    val target = row.seriesId ?: row.episodeId
                    if (!target.isNullOrBlank()) app.openDetail(target, row.libraryId?.toIntOrNull())
                    else error = "No title link is available for this notification."
                }
            })
        }
        next?.let { cursor -> add(TvOption("Load earlier notifications") { update { repo.loadMore(cursor) } }) }
    }
    val message = when (issue) {
        NotificationsError.RefreshFirst -> "Refresh before marking notifications as read."
        NotificationsError.MarkAllUnconfirmed, NotificationsError.ReadUnconfirmed -> "Read status wasn't confirmed. Refresh to check."
        NotificationsError.OlderFailed -> "Couldn't load earlier notifications."
        null -> null
        else -> "Couldn't refresh notifications. Try again."
    }
    val hint = if (rows.isEmpty()) "No notifications yet." else "$unread unread    ·    {Select} Open title     {Back} Back"
    TvOptionList("Notifications", options, { app.back() }, hint, error ?: message, busy)
}
