package org.siloserver.silo.playback

import org.siloserver.silo.model.catalog.FileVersion
import org.siloserver.silo.model.catalog.PlaybackVariant
import org.siloserver.silo.model.catalog.PlaybackVariantPart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PlaybackPartsTest {
    @Test
    fun switchingOnALaterPartUsesThatPartInCatalogOrder() {
        val files = listOf(4, 3, 2, 1).map { FileVersion(it, resolution = "720p") }
        val variant = PlaybackVariant("split", parts = listOf(
            PlaybackVariantPart(1, versions = listOf(FileVersion(1))),
            PlaybackVariantPart(2, versions = listOf(FileVersion(2), FileVersion(3), FileVersion(5))),
        ))
        assertEquals(files.slice(1..2), switchablePlaybackVersions(files, listOf(variant), 2))
        assertEquals(emptyList(), switchablePlaybackVersions(files, listOf(variant), 4))
        assertEquals(emptyList(), switchablePlaybackVersions(files, listOf(variant), 5))
    }

    @Test
    fun switchingWithoutVariantsStaysOnTheSameCutPresentationAndPart() {
        val playing = FileVersion(1, editionKey = "extended", presentationKind = "multipart_movie",
            presentationGroupKey = "a", presentationPartIndex = 2)
        val other = playing.copy(fileId = 2)
        val files = listOf(playing, playing.copy(fileId = 3, editionKey = "theatrical"),
            playing.copy(fileId = 4, presentationGroupKey = "b"), playing.copy(fileId = 5, presentationPartIndex = 1),
            playing.copy(fileId = 6, presentationKind = null), other)
        assertEquals(listOf(playing, other), switchablePlaybackVersions(files, emptyList(), 1))
        assertEquals(emptyList(), switchablePlaybackVersions(files, emptyList(), 99))
    }

    private fun part(id: Int, index: Int?, resolution: String = "1080p", group: String = "Film", edition: String? = null, kind: String = "multipart_movie") =
        FileVersion(
            fileId = id,
            resolution = resolution,
            presentationKind = kind,
            presentationGroupKey = group,
            presentationPartIndex = index,
            editionKey = edition,
        )

    @Test fun nextPartIsTheLowestLaterPartOfTheSamePresentation() {
        val versions = listOf(
            part(1, 1), part(2, 2), part(3, 3),
            part(4, 2, resolution = "720p"),
            part(5, 2, edition = "extended"),
            part(6, 2, group = "Other"),
        )
        assertEquals(2, nextPlaybackPartFileId(versions, 1))
        assertEquals(3, nextPlaybackPartFileId(versions, 2))
        assertNull(nextPlaybackPartFileId(versions, 3))
        // The current file's resolution wins when a part has several versions.
        assertEquals(4, nextPlaybackPartFileId(listOf(part(7, 1, resolution = "720p"), part(2, 2), part(4, 2, resolution = "720p")), 7))
    }

    @Test fun ordinaryFilesAndSplitEpisodesFollowTheirOwnRules() {
        val single = FileVersion(fileId = 9, resolution = "1080p")
        assertNull(nextPlaybackPartFileId(listOf(single), 9))
        assertNull(nextPlaybackPartFileId(listOf(single), null))
        val split = listOf(part(1, 1, kind = "split_episode"), part(2, 2, kind = "split_episode"))
        assertEquals(2, nextPlaybackPartFileId(split, 1))
        val audiobook = listOf(part(1, 1, kind = "audiobook_part"), part(2, 2, kind = "audiobook_part"))
        assertNull(nextPlaybackPartFileId(audiobook, 1))
    }

    @Test fun aStartFromTheBeginningOpensTheFirstPart() {
        val versions = listOf(part(2, 2), part(1, 1), part(3, 1, resolution = "720p"), part(4, 2, resolution = "720p"))
        assertEquals(1, firstPlaybackPart(versions, versions[0]).fileId)
        assertEquals(3, firstPlaybackPart(versions, versions[3]).fileId)
        assertSame(versions[1], firstPlaybackPart(versions, versions[1]))
        val single = FileVersion(fileId = 9, resolution = "1080p")
        assertSame(single, firstPlaybackPart(listOf(single), single))
    }

    @Test fun videoClockCountsEachPartOnceAndUsesTheCurrentEncode() {
        val first = part(1, 1).copy(duration = 12.5, presentationPartTotal = 2)
        val second = first.copy(fileId = 2, presentationPartIndex = 2, duration = 20.25)
        val files = listOf(
            second.copy(fileId = 3, resolution = "720p", duration = 20.0), second,
            first.copy(fileId = 4, editionKey = "extended", duration = 80.0), first,
            first.copy(fileId = 5, presentationGroupKey = "Other", duration = 77.0),
        )
        val timeline = requireNotNull(videoTimeline(files, first))
        assertEquals(32_750L, timeline.durationMs)
        assertTrue(timeline.canResume(null))
        assertTrue(timeline.canResume(files.first()))
        assertFalse(timeline.canResume(files[2]))
        assertFalse(timeline.canResume(files.last()))
        assertEquals(first, timeline.at(12_499).file)
        assertEquals(second, timeline.at(12_500).file)
        assertEquals(12_500L, timeline.at(32_750).offsetMs)
        val alternate = requireNotNull(videoTimeline(files, files.first()))
        assertEquals(timeline.durationMs, alternate.durationMs)
        assertEquals(files.first(), alternate.current.file)
        assertEquals(12_500L, alternate.current.offsetMs)
        assertEquals(first, alternate.at(0).file)
        assertEquals(0L, alternate.current.localMs(12_500))
        assertEquals(7_500L, alternate.current.localMs(20_000))
        assertEquals(19_999L, alternate.current.localMs(32_749))
        assertEquals(20_249L, timeline.at(32_749).localMs(32_749))
    }

    @Test fun incompleteOrUnnumberedPartsHaveNoWholeTitleClock() {
        val first = part(1, 1, kind = "split_episode").copy(duration = 35.0, presentationPartTotal = 2)
        val last = first.copy(fileId = 2, presentationPartIndex = 2)
        assertEquals(70_000L, videoTimeline(listOf(last, first), last)?.durationMs)
        for (invalid in listOf(
            last.copy(presentationPartIndex = 3), last.copy(presentationPartTotal = 3),
            last.copy(duration = 0.0), last.copy(duration = Double.NaN), last.copy(presentationKind = "audiobook_part"),
        )) assertNull(videoTimeline(listOf(first, invalid), first))
        assertNull(videoTimeline(listOf(first), first))
        assertNull(videoTimeline(listOf(first, last), null))
        val unnumbered = first.copy(presentationPartTotal = null)
        assertNull(videoTimeline(listOf(unnumbered, last.copy(presentationPartTotal = null)), unnumbered))
    }
}
