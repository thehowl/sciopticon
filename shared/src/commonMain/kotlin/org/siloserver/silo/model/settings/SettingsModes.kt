package org.siloserver.silo.model.settings

/** Combined `playback.next_up_enabled` (revision 33+) and `playback.auto_play_next`. */
enum class NextEpisodeMode {
    AutoPlay, Ask, Off;

    val nextUpEnabled: Boolean get() = this != Off
    val autoPlayNext: Boolean get() = this == AutoPlay

    companion object {
        fun from(nextUpEnabled: Boolean, autoPlayNext: Boolean): NextEpisodeMode = when {
            !nextUpEnabled -> Off
            autoPlayNext -> AutoPlay
            else -> Ask
        }
    }
}

/** Combined `ui.theme_music_enabled` and `ui.theme_music_loop`. */
enum class ThemeMusicMode {
    Off, Once, Loop;

    val enabled: Boolean get() = this != Off
    val loop: Boolean get() = this == Loop

    companion object {
        fun from(enabled: Boolean, loop: Boolean): ThemeMusicMode = when {
            !enabled -> Off
            loop -> Loop
            else -> Once
        }
    }
}
