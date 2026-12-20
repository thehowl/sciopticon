package org.siloserver.silo.playback

import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.catalog.PlaybackVariant
import kotlin.math.roundToLong

private val SEQUENTIAL_PART_KINDS = setOf("multipart_movie", "split_episode")

private fun FileVersion.isSequentialPart(): Boolean =
    presentationKind in SEQUENTIAL_PART_KINDS && presentationPartIndex != null

internal fun FileVersion.isSamePresentationAs(other: FileVersion): Boolean =
    presentationKind == other.presentationKind &&
        presentationGroupKey == other.presentationGroupKey &&
        editionKey == other.editionKey

/** Only encodes of the playing cut and part share its clock. A variant
 * can supply the grouping even when individual files omit it. */
fun switchablePlaybackVersions(
    versions: List<FileVersion>,
    variants: List<PlaybackVariant>,
    playingFileId: Int,
): List<FileVersion> {
    val playing = versions.firstOrNull { it.fileId == playingFileId } ?: return emptyList()
    if (variants.isEmpty()) {
        return versions.filter {
            it.isSamePresentationAs(playing) && (it.presentationPartIndex ?: 1) == (playing.presentationPartIndex ?: 1)
        }
    }
    val part = variants.flatMap { it.parts }.singleOrNull { part ->
        part.versions.any { it.fileId == playingFileId }
    } ?: return emptyList()
    val ids = part.versions.map { it.fileId }.toSet()
    return versions.filter { it.fileId in ids }
}

/**
 * The file that plays after [currentFileId] when it is one part of a
 * multi-part movie or split episode: the lowest-numbered later part of the
 * same presentation and edition, preferring the current file's resolution.
 * Null when [currentFileId] is not a part or is the last one.
 */
fun nextPlaybackPartFileId(versions: List<FileVersion>, currentFileId: Int?): Int? {
    val current = versions.firstOrNull { it.fileId == currentFileId } ?: return null
    if (!current.isSequentialPart()) return null
    val currentIndex = current.presentationPartIndex ?: return null
    val later = versions.filter {
        it.isSequentialPart() && it.isSamePresentationAs(current) && it.presentationPartIndex!! > currentIndex
    }
    val nextIndex = later.minOfOrNull { it.presentationPartIndex!! } ?: return null
    val candidates = later.filter { it.presentationPartIndex == nextIndex }
    return (candidates.firstOrNull { it.resolution == current.resolution } ?: candidates.first()).fileId
}

/**
 * The first part of [selected]'s presentation, for a start from the
 * beginning: a multi-part item starts at its lowest-numbered part, preferring
 * [selected]'s resolution. Anything that is not a later part is returned as is.
 */
fun firstPlaybackPart(versions: List<FileVersion>, selected: FileVersion): FileVersion {
    if (!selected.isSequentialPart()) return selected
    val parts = versions.filter { it.isSequentialPart() && it.isSamePresentationAs(selected) }
    val firstIndex = parts.minOfOrNull { it.presentationPartIndex!! } ?: return selected
    if (selected.presentationPartIndex == firstIndex) return selected
    val candidates = parts.filter { it.presentationPartIndex == firstIndex }
    return candidates.firstOrNull { it.resolution == selected.resolution } ?: candidates.first()
}

data class VideoPart(val file: FileVersion, val offsetMs: Long, val endMs: Long) {
    // The title boundary follows the longest encode. A shorter one can only
    // seek as far as its own last frame.
    fun localMs(positionMs: Long) = (positionMs - offsetMs)
        .coerceIn(0, ((file.duration * 1000).roundToLong() - 1).coerceAtLeast(0))
}

/** Silo sessions and markers use file time; the resume point spans the whole title. */
class VideoTimeline internal constructor(val parts: List<VideoPart>, val current: VideoPart) {
    val durationMs = parts.last().endMs
    fun at(positionMs: Long) = parts.firstOrNull { positionMs < it.endMs } ?: parts.last()
    fun canResume(lastFile: FileVersion?) = lastFile == null || current.file.isSamePresentationAs(lastFile)
}

/** Only combine complete, numbered movies and episodes. Like Silo's variant
 * builder, use the longest encode of each part so a switch cannot move the
 * boundary. Prefer the playing resolution when moving between parts. */
fun videoTimeline(versions: List<FileVersion>, playing: FileVersion?): VideoTimeline? {
    if (playing == null || !playing.isSequentialPart()) return null
    val count = playing.presentationPartTotal?.takeIf { it > 1 } ?: return null
    val groups = versions.filter { it.isSamePresentationAs(playing) }.groupBy { it.presentationPartIndex }
    if (groups.size != count) return null
    var offset = 0L
    val parts = (1..count).map { index ->
        val files = groups[index] ?: return null
        if (files.any { it.presentationPartTotal != count || !it.duration.isFinite() || it.duration <= 0 }) return null
        val file = files.firstOrNull { it.fileId == playing.fileId }
            ?: files.firstOrNull { it.resolution == playing.resolution } ?: files.first()
        val end = offset + (files.maxOf { it.duration } * 1000).roundToLong()
        if (end <= offset) return null
        VideoPart(file, offset, end).also { offset = end }
    }
    val current = parts.firstOrNull { it.file.fileId == playing.fileId } ?: return null
    return VideoTimeline(parts, current)
}
