package org.siloserver.silo.playback

import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.catalog.VideoTrack
import org.siloserver.silo.model.playback.ClientCodecCapabilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AutoVideoQualityTest {
    private val caps = ClientCodecCapabilities(
        codecsVideo = listOf("h264", "hevc"), codecsAudio = listOf("aac"), containers = listOf("mp4", "mkv"),
    )
    private val deck = AutoVideoQuality(1280, 800, caps)
    private val tv = AutoVideoQuality(3840, 2160, caps)
    private val hd = FileVersion(1, resolution = "720p", codecVideo = "h264", codecAudio = "aac", container = "mp4", bitrate = 2_500)
    private val full = hd.copy(fileId = 2, resolution = "1080p", bitrate = 6_000)
    private val uhd = hd.copy(fileId = 3, resolution = "4k", codecVideo = "hevc", bitrate = 24_000)
    private val files = listOf(uhd, full, hd)

    private fun AutoVideoQuality.pick(versions: List<FileVersion> = files) =
        selectPlaybackVersion(versions, null, "auto", auto = this)

    @Test
    fun usesTheFittedPictureAndKeepsServerOrderForTies() {
        assertEquals(hd, deck.pick())
        assertEquals(full, AutoVideoQuality(1920, 1080, caps).pick(files.reversed()))
        assertEquals(uhd, AutoVideoQuality(2560, 1440, caps).pick())
        assertEquals(uhd, tv.pick(files.reversed()))
        assertEquals(full, tv.pick(listOf(hd, full)))
        assertEquals(full, deck.pick(listOf(uhd, full)))
        val first = full.copy(fileId = 4)
        assertEquals(first, deck.pick(listOf(first, full)))
    }

    @Test
    fun usesProbedDimensionsForCroppedFilmsAndAnUnlabelledSource() {
        val scope = full.copy(resolution = null, videoTracks = listOf(VideoTrack(width = 1920, height = 800)))
        assertEquals(scope, AutoVideoQuality(1920, 1080, caps).pick(listOf(uhd, scope, hd)))
        assertEquals(uhd, AutoVideoQuality(2560, 1080, caps).pick(listOf(scope, uhd)))
        val unknown = full.copy(resolution = null)
        assertEquals(hd, deck.pick(listOf(unknown, hd)))
        assertNull(deck.maxResolution(unknown))
    }

    @Test
    fun displayIsNotADecoderLimit() {
        assertEquals("800p", deck.maxResolution(hd))
        assertEquals("1080p", deck.maxResolution(full))
        assertEquals("2160p", deck.maxResolution(uhd))
        assertEquals("2160p", tv.maxResolution(full))
        assertEquals("1440p", AutoVideoQuality(2560, 1440, caps).maxResolution(uhd.copy(hdr = true)))
        assertNull(AutoVideoQuality(0, 0, caps).maxResolution(uhd))
    }

    @Test
    fun prefersPlayableVideoAndLetsSiloRemuxWithoutReducingIt() {
        for (incompatible in listOf(
            uhd.copy(codecVideo = "unknown-codec"), uhd.copy(hdr = true),
            uhd.copy(videoTracks = listOf(VideoTrack(dolbyVisionProfile = 8))),
            uhd.copy(videoTracks = listOf(VideoTrack(colorTransfer = "smpte2084"))),
        )) {
            assertEquals(full, tv.pick(listOf(incompatible, full)))
            assertEquals("800p", deck.maxResolution(incompatible))
        }
        val remux = uhd.copy(container = "other", codecAudio = "other")
        assertEquals("2160p", deck.maxResolution(remux))
        assertEquals(full, tv.pick(listOf(remux, full)))
        assertEquals(uhd, tv.pick(listOf(uhd, full.copy(codecVideo = "unsupported"))))
    }

    @Test
    fun prefersAnExistingEncodeInsideTheLinkBudgetAndHardCap() {
        assertEquals(full, AutoVideoQuality(3840, 2160, caps, estimateKbps = 7_500).pick())
        assertEquals(hd, AutoVideoQuality(3840, 2160, caps, estimateKbps = 7_499).pick())
        assertEquals(full, AutoVideoQuality(3840, 2160, caps, capKbps = 6_000, estimateKbps = 100_000).pick())
        val limited = AutoVideoQuality(1280, 800, caps, capKbps = 6_000)
        assertEquals("800p", limited.maxResolution(uhd))
        assertEquals("1080p", limited.maxResolution(full))
        assertEquals("2160p", limited.maxResolution(uhd.copy(videoTracks = listOf(VideoTrack(bitrate = 5_000)))))
        assertEquals("2160p", deck.maxResolution(uhd.copy(bitrate = 0)))
    }

    @Test
    fun explicitQualityResumeAndEditionWinOverTheViewport() {
        assertEquals(full, selectPlaybackVersion(files, null, "1080p", auto = deck))
        assertEquals(uhd, selectPlaybackVersion(files, uhd.fileId, "auto", auto = deck))
        assertEquals(hd, selectPlaybackVersion(files, -1, "auto", auto = deck))
        assertEquals(uhd, deck.pick(listOf(uhd, hd.copy(editionKey = "different-cut"))))
    }
}
