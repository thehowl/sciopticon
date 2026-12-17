package org.siloserver.silo.linux.playback

import org.siloserver.silo.audiobook.AudioPlaybackTrack
import org.siloserver.silo.audiobook.AudiobookTimeline
import org.siloserver.silo.linux.app.SiloAppState
import org.siloserver.silo.network.ApiResult
import org.siloserver.silo.network.AuthScopeSnapshot
import org.siloserver.silo.network.api.DownloadProgressReceipt
import java.time.Instant

/**
 * v3 sessions measure one file. An audiobook's resume point and bookmarks are
 * offsets into the entire book, even when a seek changes the active session.
 */
class AudioPart(
    val timeline: AudiobookTimeline,
    val track: AudioPlaybackTrack,
    val poster: String?,
    private val owner: AuthScopeSnapshot,
) {
    val offsetMs = (track.startOffsetSeconds * 1000).toLong()
    val durationMs = (timeline.totalSeconds * 1000).toLong()
    val next get() = timeline.tracks.getOrNull(track.index + 1)

    fun chapterIndex(globalMs: Long) = timeline.chapters.indexOfLast { it.startSeconds <= globalMs / 1000.0 }

    suspend fun save(app: SiloAppState, id: String, localMs: Long, at: Instant) {
        val global = timeline.globalTimeFor(localMs / 1000.0, track)
        if (global <= 0.0 || timeline.totalSeconds <= 0) return
        val answer = app.personalApi.syncDownloadProgress(owner, id, global, timeline.totalSeconds, at.toString())
        val accepted = answer is ApiResult.Success && answer.data == DownloadProgressReceipt.ACCEPTED
        app.trace("book-position:global_ms=${(global * 1000).toLong()}:saved=$accepted")
    }
}
