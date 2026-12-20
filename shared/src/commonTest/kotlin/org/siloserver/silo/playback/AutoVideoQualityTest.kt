package org.siloserver.silo.playback

import org.siloserver.silo.model.catalog.AudioTrack
import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.catalog.VideoTrack
import org.siloserver.silo.model.catalog.playbackEditions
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
    fun editionAutoFollowsTheDisplayWithoutChangingCutsOrStartingOnALaterDisc() {
        val cut = full.copy(fileId = 4, editionKey = "extended", presentationKind = "multipart_movie", presentationPartIndex = 1)
        val second = cut.copy(fileId = 5, resolution = "720p", presentationPartIndex = 2)
        val big = uhd.copy(fileId = 6, editionKey = "extended")
        val edition = playbackEditions(listOf(hd, big, second, cut)).last()
        assertEquals(cut, edition.autoVersion("auto", deck))
        assertEquals(big, edition.autoVersion("auto", tv))
        assertEquals(cut, edition.autoVersion("1080p", tv))
        assertEquals(cut, edition.autoVersion("auto", AutoVideoQuality(3840, 2160, caps, estimateKbps = 10_000)))
        assertEquals(cut, edition.autoVersion("auto", tv, resumeFile = second))
        assertEquals(big, edition.autoVersion("auto", deck, resumeFile = big))
        assertEquals(big, edition.autoVersion("auto", tv, resumeFile = hd))
    }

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
        assertEquals(unknown, deck.pick(listOf(uhd.copy(codecVideo = "unsupported"), unknown)))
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
    fun ranksOriginalsByTheAudioTrackSiloChose() {
        val alternate = uhd.copy(container = "mkv", effectiveAudioTrackIndex = 1,
            audioTracks = listOf(AudioTrack(codec = "aac"), AudioTrack(codec = "other")))
        assertEquals(full, tv.pick(listOf(alternate, full)))
        val playable = alternate.copy(codecAudio = "other",
            audioTracks = listOf(AudioTrack(codec = "other"), AudioTrack(codec = "aac")))
        assertEquals(playable, tv.pick(listOf(playable, full)))
    }

    @Test
    fun localToneMappingRequiresAKnownTransferAndExcludesDolbyVision() {
        val gpu = AutoVideoQuality(1280, 800, caps, toneMapHdr = true)
        val track = VideoTrack(codec = "hevc", colorTransfer = "smpte2084", colorPrimaries = "bt2020")
        fun source(video: VideoTrack) = uhd.copy(hdr = true, videoTracks = listOf(video))
        assertEquals("2160p", gpu.maxResolution(source(track)))
        assertEquals("2160p", gpu.maxResolution(source(track.copy(colorTransfer = "arib-std-b67"))))
        assertEquals("800p", deck.maxResolution(source(track)))
        assertEquals("800p", gpu.maxResolution(source(track.copy(dolbyVisionProfile = 8))))
        assertEquals("800p", gpu.maxResolution(source(track.copy(dolbyVisionConfigPresent = true))))
        assertEquals("800p", gpu.maxResolution(source(track.copy(videoRangeType = "DOVIWithHDR10"))))
        assertEquals("800p", gpu.maxResolution(source(track.copy(colorTransfer = null))))
        assertEquals("800p", gpu.maxResolution(source(track.copy(colorPrimaries = null))))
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
        assertEquals(full, limited.pick(listOf(uhd.copy(bitrate = 0), full)))
        assertEquals("800p", limited.maxResolution(uhd.copy(bitrate = 0)))
        assertEquals("2160p", AutoVideoQuality(1280, 800, caps, capKbps = 20_000)
            .maxResolution(uhd.copy(bitrate = 20_000_000)))
        assertEquals("2160p", deck.maxResolution(uhd.copy(bitrate = 0)))
    }

    @Test
    fun slowDecoderCanRequestASmallerOriginalWithoutChangingTheConnectionEstimate() {
        assertEquals(5_999, deck.decoderCapKbps(full, 6_000, 720, files))
        assertEquals(23_999, tv.decoderCapKbps(uhd, 24_000, 1080, files))
        val capped = AutoVideoQuality(1280, 800, caps, capKbps = 4_000)
        assertEquals(4_000, capped.decoderCapKbps(full, 6_000, 720, files))
        val slowLink = AutoVideoQuality(1280, 800, caps, estimateKbps = 3_000)
        assertNull(slowLink.decoderCapKbps(full, 6_000, 720, files))
        assertNull(deck.decoderCapKbps(full, 100, 720, listOf(hd.copy(bitrate = 50))))
        assertNull(deck.decoderCapKbps(uhd, 24_000, 720, listOf(full)))
        for (alternate in listOf(
            hd.copy(bitrate = 0), hd.copy(bitrate = 6_000), hd.copy(codecVideo = "unsupported"),
            hd.copy(editionKey = "other"), hd.copy(presentationPartIndex = 2), hd.copy(hdr = true),
        )) {
            assertNull(deck.decoderCapKbps(full, 6_000, 720, listOf(full, alternate)))
        }
    }

    @Test
    fun undockingDoesNotForceAnEncodeWhenTheOnlySmallerOriginalIsAboveTheScreenSize() {
        val heights = listOf(1080, 720, 480, 360)
        val pair = listOf(uhd, full)
        val reduced = deck.decoderHeight(uhd, 24_000, heights, pair)
        assertEquals(1080, reduced)
        assertEquals(23_999, deck.decoderCapKbps(uhd, 24_000, reduced, pair))
        assertEquals(720, deck.decoderHeight(uhd, 24_000, heights, files))
        assertEquals(720, deck.decoderHeight(null, 24_000, heights, pair))
        assertEquals(720, deck.decoderHeight(uhd, 24_000, heights, listOf(uhd, full.copy(hdr = true))))
        assertEquals(720, deck.decoderHeight(uhd, 24_000, listOf(720, 480), pair))
        assertEquals(720, AutoVideoQuality(1280, 800, caps, capKbps = 4_000)
            .decoderHeight(uhd, 24_000, heights, pair))
    }

    @Test
    fun smallerOriginalMustMatchThePlayingPartAndPresentation() {
        fun part(file: FileVersion) = file.copy(presentationKind = "multipart_movie", presentationGroupKey = "a",
            presentationPartIndex = 1, presentationPartTotal = 2)
        fun cap(other: FileVersion) = deck.decoderCapKbps(part(full), 6_000, 720, listOf(other))
        assertEquals(5_999, cap(part(hd)))
        assertNull(cap(part(hd).copy(presentationGroupKey = "b")))
        assertNull(cap(part(hd).copy(presentationPartIndex = 2)))
        assertNull(cap(hd))
    }

    @Test
    fun explicitQualityResumeAndEditionWinOverTheViewport() {
        assertEquals(full, selectPlaybackVersion(files, null, "1080p", auto = deck))
        assertEquals(uhd, selectPlaybackVersion(files, uhd.fileId, "auto", auto = deck))
        assertEquals(hd, selectPlaybackVersion(files, -1, "auto", auto = deck))
        assertEquals(uhd, deck.pick(listOf(uhd, hd.copy(editionKey = "different-cut"))))
        assertEquals(uhd, deck.pick(listOf(uhd, hd.copy(presentationPartIndex = 2))))
    }
}
