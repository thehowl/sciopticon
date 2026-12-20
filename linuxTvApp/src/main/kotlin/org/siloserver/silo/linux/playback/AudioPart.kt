package org.siloserver.silo.linux.playback

import org.siloserver.silo.audiobook.AudioPlaybackTrack
import org.siloserver.silo.audiobook.AudiobookTimeline

// The first millisecond inside a chapter or file. Truncating a fractional
// start can land in the previous file. Keep exact millisecond bookmarks
// stable even if multiplying their seconds by 1000 rounds slightly down.
internal fun audioPositionMs(seconds: Double): Long {
    val ms = (seconds * 1000).toLong()
    return if (ms / 1000.0 < seconds) ms + 1 else ms
}

/**
 * v3 sessions measure one file. An audiobook's resume point and bookmarks are
 * offsets into the entire book, even when a seek changes the active session.
 */
class AudioPart(
    val timeline: AudiobookTimeline,
    val track: AudioPlaybackTrack,
    val poster: String?,
) {
    val offsetMs = audioPositionMs(track.startOffsetSeconds)
    val durationMs = (timeline.totalSeconds * 1000).toLong()
    val next get() = timeline.tracks.getOrNull(track.index + 1)

    fun chapterIndex(globalMs: Long) = timeline.chapters.indexOfLast { it.startSeconds <= globalMs / 1000.0 }
}
