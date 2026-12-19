package org.siloserver.silo.playback

import org.siloserver.silo.domain.player.SpeedTestMeter
import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.playback.ClientCodecCapabilities
import org.siloserver.silo.player.DolbyVisionDetection

private fun FileVersion.isDolbyVision(): Boolean {
    val track = videoTracks?.firstOrNull()
    return track?.dolbyVisionConfigPresent == true || !track?.dolbyVision.isNullOrBlank() ||
        DolbyVisionDetection.isDolbyVision(track?.dolbyVisionProfile, track?.hdrFormat, codecVideo) ||
        DolbyVisionDetection.isDolbyVision(hdrFormat = track?.videoRangeType, videoCodec = track?.codec)
}

/** Require the source tags the GPU renderer uses. A Dolby Vision base layer
 * can carry the same tags without being a usable standalone HDR image. */
fun FileVersion.canToneMapToSdr(): Boolean {
    val track = videoTracks?.firstOrNull() ?: return false
    return track.colorTransfer?.lowercase() in setOf("smpte2084", "arib-std-b67") &&
        track.colorPrimaries.equals("bt2020", ignoreCase = true) && !isDolbyVision()
}

/** Auto on an SDR player that can downscale locally. Silo still validates the route. */
class AutoVideoQuality(
    private val width: Int,
    private val height: Int,
    private val caps: ClientCodecCapabilities,
    private val capKbps: Int? = null,
    estimateKbps: Int? = null,
    private val toneMapHdr: Boolean = false,
) {
    // Silo reserves a fifth of a measured link. A viewer's explicit cap has no reserve.
    private val budget = minOf(capKbps ?: Int.MAX_VALUE, estimateKbps?.let { (it * 4L / 5).toInt() } ?: Int.MAX_VALUE)

    private fun FileVersion.sourceHeight() = videoTracks?.firstOrNull()?.height?.takeIf { it > 0 }
        ?: playbackResolutionRank(resolution ?: videoTracks?.firstOrNull()?.resolution)

    // Match Silo's video bitrate, including older catalog entries stored in bps.
    private fun FileVersion.videoKbps(): Int {
        val rate = videoTracks?.firstOrNull()?.bitrate?.takeIf { it > 0 } ?: bitrate
        return if (rate > 10_000_000) rate / 1000 else rate
    }

    private fun needsVideoConversion(file: FileVersion): Boolean {
        val track = file.videoTracks?.firstOrNull()
        val codec = when (val name = (track?.codec?.takeIf { it.isNotBlank() } ?: file.codecVideo)?.trim()?.lowercase()) {
            "h265", "h.265", "x265" -> "hevc"
            "h.264", "avc", "x264" -> "h264"
            else -> name
        }
        if (!codec.isNullOrEmpty() && codec !in caps.codecsVideo) return true
        val hdr = file.hdr || track?.hdr == true || file.isDolbyVision() ||
            listOfNotNull(track?.videoRangeType, track?.hdrFormat).any {
                it.contains("hdr", ignoreCase = true) || it.contains("hlg", ignoreCase = true)
            } ||
            track?.colorTransfer?.lowercase() in setOf("smpte2084", "arib-std-b67")
        if (hdr && !(toneMapHdr && file.canToneMapToSdr())) return true
        // Silo cannot allow an unmeasured original under an explicit bitrate cap.
        val rate = file.videoKbps()
        return if (rate <= 0) capKbps != null else rate > budget
    }

    private fun smallestAlternateHeight(source: FileVersion, sourceKbps: Int, versions: List<FileVersion>): Int? {
        if (sourceKbps <= SpeedTestMeter.MIN_KBPS) return null
        val limit = minOf(sourceKbps - 1, SpeedTestMeter.MAX_KBPS)
        return versions.asSequence().filter {
            it.fileId != source.fileId && it.isSamePresentationAs(source) &&
                (it.presentationPartIndex ?: 1) == (source.presentationPartIndex ?: 1) &&
                it.videoKbps() in 1..limit && !needsVideoConversion(it)
        }.map { it.sourceHeight() }.filter { it > 0 }.minOrNull()
    }

    /** After undocking, a smaller original can still be larger than the screen.
     * Allow the lowest offered step that can play it instead of forcing an encode. */
    fun decoderHeight(source: FileVersion?, sourceKbps: Int, lowerHeights: List<Int>, versions: List<FileVersion>): Int {
        val target = lowerHeights.filter { it <= height }.maxOrNull() ?: lowerHeights.min()
        val alternate = source?.let { smallestAlternateHeight(it, sourceKbps, versions) } ?: return target
        return lowerHeights.filter { it >= target && it >= alternate }.minOrNull() ?: target
    }

    /**
     * A height limit alone asks Silo to encode the current file. Auto looks
     * for a smaller original first when the current rate exceeds a cap. Use
     * the least restrictive such cap only if a candidate exists. This is a
     * temporary playback limit, never a measurement of connection speed.
     */
    fun decoderCapKbps(source: FileVersion, sourceKbps: Int, maxHeight: Int, versions: List<FileVersion>): Int? {
        val alternate = smallestAlternateHeight(source, sourceKbps, versions) ?: return capKbps
        return if (alternate <= maxHeight) minOf(sourceKbps - 1, capKbps ?: SpeedTestMeter.MAX_KBPS) else capKbps
    }

    /**
     * max_resolution is a hard limit on original and remux routes too. Give
     * compatible video room to play above the display size. Missing dimensions
     * are no reason to force an encode.
     */
    fun maxResolution(file: FileVersion?): String? {
        if (width <= 0 || height <= 0 || file == null) return null
        if (needsVideoConversion(file)) return "${height}p"
        val source = file.sourceHeight()
        return if (source > 0) "${maxOf(height, source)}p" else null
    }

    internal fun choose(versions: List<FileVersion>): FileVersion? {
        if (width <= 0 || height <= 0) return null
        // Older servers can include later parts of a split film in the flat list.
        val playable = versions.filter { (it.presentationPartIndex ?: 1) <= 1 && !needsVideoConversion(it) }
        val original = playable.filter { file ->
            val tracks = file.audioTracks.orEmpty()
            val chosen = file.effectiveAudioTrackIndex?.let { tracks.getOrNull(it) } ?: tracks.singleOrNull()
            val audio = chosen?.codec?.takeIf { it.isNotBlank() } ?: file.codecAudio
            file.container?.lowercase() in caps.containers && (audio.isNullOrBlank() || audio.lowercase() in caps.codecsAudio)
        }
        // The smallest source that fills the fitted picture, else the largest
        // available. Equal fits retain server order. A scope film may fill
        // the width long before it fills the height.
        val candidates = original.ifEmpty { playable }
        val fits = candidates.mapNotNull { file ->
            val track = file.videoTracks?.firstOrNull()
            val size = if (track?.width != null && track.width > 0 && track.height != null && track.height > 0) {
                maxOf(track.width.toDouble() / width, track.height.toDouble() / height)
            } else {
                file.sourceHeight() / minOf(height.toDouble(), width * 9.0 / 16)
            }
            if (size > 0) file to size else null
        }
        return (fits.filter { it.second >= 1 }.minByOrNull { it.second } ?: fits.maxByOrNull { it.second })?.first
            ?: candidates.firstOrNull()
    }
}
