package org.siloserver.silo.domain.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoFrameDropsTest {
    private val drops = VideoFrameDrops()

    @Test
    fun requiresTwoConsecutiveBadIntervalsAndIgnoresStartup() {
        assertFalse(drops.sample(0, 24.0, 0))
        assertFalse(drops.sample(5_000, 24.0, 60))
        assertFalse(drops.sample(10_000, 24.0, 100))
        assertFalse(drops.sample(15_000, 24.0, 101))
        assertFalse(drops.sample(20_000, 24.0, 130))
        assertTrue(drops.sample(25_000, 24.0, 160))
    }

    @Test
    fun ignoresCounterResetsInterruptionsAndMissingStats() {
        for (i in 0..2) assertFalse(drops.sample(i * 5000L, 24.0, i * 40))
        assertFalse(drops.sample(15_000, 24.0, 0))
        assertFalse(drops.sample(20_000, 24.0, 40))
        drops.reset()
        assertFalse(drops.sample(45_000, 24.0, 400))
        assertFalse(drops.sample(50_000, null, 600))
        assertFalse(drops.sample(55_000, 24.0, null))
        for (i in 0..4) assertFalse(drops.sample(i * 5000L, 120.0, i * 300))
    }
}
