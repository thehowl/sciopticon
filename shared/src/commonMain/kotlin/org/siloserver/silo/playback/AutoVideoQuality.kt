package org.siloserver.silo.playback

import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.playback.ClientCodecCapabilities
import org.siloserver.silo.player.DolbyVisionDetection

/** Auto on an SDR player that can downscale locally. Silo still validates the route. */
class AutoVideoQuality(
    private val width: Int,
    private val height: Int,
    private val caps: ClientCodecCapabilities,
    capKbps: Int? = null,
    estimateKbps: Int? = null,
) {
    // Silo reserves a fifth of a measured link. A viewer's explicit cap has no reserve.
    private val budget = minOf(capKbps ?: Int.MAX_VALUE, estimateKbps?.let { (it * 4L / 5).toInt() } ?: Int.MAX_VALUE)

    private fun FileVersion.sourceHeight() = videoTracks?.firstOrNull()?.height?.takeIf { it > 0 }
        ?: playbackResolutionRank(resolution ?: videoTracks?.firstOrNull()?.resolution)

    private fun needsVideoConversion(file: FileVersion): Boolean {
        val track = file.videoTracks?.firstOrNull()
        val codec = when (val name = (track?.codec ?: file.codecVideo)?.trim()?.lowercase()) {
            "h265", "h.265", "x265" -> "hevc"
            "h.264", "avc", "x264" -> "h264"
            else -> name
        }
        if (!codec.isNullOrEmpty() && codec !in caps.codecsVideo) return true
        if (file.hdr || track?.hdr == true || !track?.dolbyVision.isNullOrBlank() ||
            DolbyVisionDetection.isDolbyVision(track?.dolbyVisionProfile, track?.hdrFormat, codec) ||
            track?.hdrFormat?.contains("hdr", ignoreCase = true) == true ||
            track?.colorTransfer?.lowercase() in setOf("smpte2084", "arib-std-b67")) return true
        // Match Silo's video bitrate, including older catalog entries stored in bps.
        val rate = track?.bitrate?.takeIf { it > 0 } ?: file.bitrate
        return (if (rate > 10_000_000) rate / 1000 else rate) > budget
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
        val playable = versions.filterNot(::needsVideoConversion)
        val original = playable.filter {
            it.container?.lowercase() in caps.containers && (it.codecAudio == null || it.codecAudio.lowercase() in caps.codecsAudio)
        }
        // The smallest source that fills the fitted picture, else the largest
        // available. Equal fits retain server order. A scope film may fill
        // the width long before it fills the height.
        val fits = original.ifEmpty { playable }.mapNotNull { file ->
            val track = file.videoTracks?.firstOrNull()
            val size = if (track?.width != null && track.width > 0 && track.height != null && track.height > 0) {
                maxOf(track.width.toDouble() / width, track.height.toDouble() / height)
            } else {
                file.sourceHeight() / minOf(height.toDouble(), width * 9.0 / 16)
            }
            if (size > 0) file to size else null
        }
        return (fits.filter { it.second >= 1 }.minByOrNull { it.second } ?: fits.maxByOrNull { it.second })?.first
    }
}
