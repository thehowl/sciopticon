package org.siloserver.silo.model.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SettingsModesTest {
    @Test
    fun disablingNextUpTakesPrecedenceOverAnEarlierAutoplayChoice() {
        assertEquals(NextEpisodeMode.Off, NextEpisodeMode.from(nextUpEnabled = false, autoPlayNext = true))
        assertFalse(NextEpisodeMode.Off.autoPlayNext)
        for (mode in NextEpisodeMode.entries) {
            assertEquals(mode, NextEpisodeMode.from(mode.nextUpEnabled, mode.autoPlayNext))
        }
    }

    @Test
    fun disablingThemeMusicAlsoClearsLooping() {
        assertEquals(ThemeMusicMode.Off, ThemeMusicMode.from(enabled = false, loop = true))
        assertFalse(ThemeMusicMode.Off.loop)
        for (mode in ThemeMusicMode.entries) {
            assertEquals(mode, ThemeMusicMode.from(mode.enabled, mode.loop))
        }
    }
}
