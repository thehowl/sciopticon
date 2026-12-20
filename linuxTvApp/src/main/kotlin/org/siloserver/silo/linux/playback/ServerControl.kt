package org.siloserver.silo.linux.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.siloserver.silo.domain.player.MarkerTimeline
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.model.subtitles.SubtitleSyncState
import org.siloserver.silo.network.PlaybackRealtimeEvent
import org.siloserver.silo.playback.PlaybackAction
import org.siloserver.silo.playback.SubtitleSyncController
import org.siloserver.silo.playback.affects
import org.siloserver.silo.playback.applyAuthoritativeSubtitleReadyTrack
import org.siloserver.silo.playback.decidePlaybackAction
import org.siloserver.silo.playback.decodeMarkersUpdate
import org.siloserver.silo.playback.decodePlaybackSubtitleReady
import org.siloserver.silo.playback.decodePlaybackSubtitleSyncUpdated
import org.siloserver.silo.playback.decodePlaybackSubtitleTimingChanged
import org.siloserver.silo.playback.storedSubtitleId

/** A control connection belongs to exactly one video session. Playback can outlive a lost socket. */
internal suspend fun listenForPlaybackCommands(
    app: SiloAppState,
    sessionId: String,
    stop: (String?) -> Unit,
    control: (PlaybackAction) -> Boolean,
    update: (PlaybackRealtimeEvent.ServerEvent) -> Unit,
) {
    val client = app.newPlaybackControl()
    var retry = 2_000L
    while (currentCoroutineContext().isActive) {
        try {
            client.connect(sessionId).collect { event ->
                when (event) {
                    PlaybackRealtimeEvent.Opened -> {
                        client.sendHello(sessionId)
                        app.trace("playback-control:connected")
                        retry = 2_000L
                    }
                    is PlaybackRealtimeEvent.Command -> {
                        val action = decidePlaybackAction(event)
                        if (action is PlaybackAction.Stop) {
                            // Leaving disposes this connection. A failed reply must not swallow Stop.
                            try {
                                client.sendAck(sessionId, event.commandId)
                                client.sendResult(sessionId, event.commandId, "completed")
                            } finally {
                                stop(action.notice)
                            }
                        } else {
                            client.sendAck(sessionId, event.commandId)
                            val status = if (control(action)) "completed" else "rejected"
                            client.sendResult(sessionId, event.commandId, status)
                        }
                    }
                    is PlaybackRealtimeEvent.ServerEvent -> update(event)
                    is PlaybackRealtimeEvent.Closed -> Unit
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The socket may close between delivery and acknowledgement.
        }
        delay(retry)
        retry = (retry * 2).coerceAtMost(30_000L)
    }
}

// A server can notify a session about the file it requested even when it is
// playing another version. Only change the rows for the effective file.
internal fun DesktopPlaybackSession.withServerEvent(
    event: PlaybackRealtimeEvent.ServerEvent,
    sync: SubtitleSyncController?,
    reload: () -> Unit,
): DesktopPlaybackSession {
    if (event.sessionId != sessionId) return this
    val file = sourceFileId
    fun matches(id: String?, media: Int?) = (id == null || id == sessionId) && (media == null || media == file)
    val subs = plan.subtitle
    when (event.name) {
        "markers_updated" -> {
            val update = decodeMarkersUpdate(event)
            if (update.fileId != null && update.fileId != file) return this
            val timeline = MarkerTimeline.resolve(update.markerSegments, update.intro, update.credits, update.recap, update.preview)
            return copy(markersByFile = markersByFile + (file to timeline))
        }
        "subtitle_ready" -> {
            val update = decodePlaybackSubtitleReady(event)
            if (!matches(update.sessionId, update.mediaFileId)) return this
            val pinned = update.track?.subtitleInfo()?.storedSubtitleId()
            if (pinned != null && update.subtitleId != null && pinned != update.subtitleId) return this
            val rows = applyAuthoritativeSubtitleReadyTrack(subs.inventory.map { it.subtitleInfo() }, update)
            if (rows == null) {
                reload()
                return this
            }
            val item = requireNotNull(update.track)
            val inventory = rows.map { row ->
                if (row.serverTrackId == item.trackId) item.copy(downloadId = row.downloadId)
                else subs.inventory.first { it.trackId == row.serverTrackId }
            }
            return copy(plan = plan.copy(subtitle = subs.copy(inventory = inventory)))
        }
        "subtitle_sync_updated" -> {
            val update = decodePlaybackSubtitleSyncUpdated(event) ?: return this
            if (matches(update.sessionId, update.mediaFileId)) sync?.syncUpdated(update)
        }
        "subtitle_timing_changed" -> {
            val update = decodePlaybackSubtitleTimingChanged(event)
            if (!matches(update.sessionId, update.mediaFileId)) return this
            val key = update.syncKey?.takeIf { it.isNotBlank() } ?: update.subtitleId?.let(SubtitleSyncState::storedKey)
            if (sync != null && key != null) {
                sync.timingChanged(key)
                return this
            }
            if (subs.artifact == null) return this
            val active = subs.inventory.firstOrNull { it.trackId == plan.selectedTracks.subtitle?.id } ?: return this
            if (update.affects(listOf(active.subtitleInfo()))) reload()
        }
    }
    return this
}
