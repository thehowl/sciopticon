package org.siloserver.silo.linux.platform

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/** Where the Linux client keeps its durable local state. */
data class DesktopPaths(
    val dataDir: Path,
    val preferencesFile: Path,
    val playbackJournalFile: Path,
) {
    fun ensureDirectories() {
        Files.createDirectories(dataDir)
    }

    companion object {
        fun resolve(): DesktopPaths {
            val override = System.getenv("SILO_DATA_DIR")?.trim()?.takeIf { it.isNotEmpty() }
            val dataDir = if (override != null) {
                Paths.get(override).toAbsolutePath().normalize()
            } else {
                val xdg = System.getenv("XDG_DATA_HOME")?.trim()?.takeIf { it.isNotEmpty() }
                val base = if (xdg != null) {
                    Paths.get(xdg)
                } else {
                    Paths.get(System.getProperty("user.home"), ".local", "share")
                }
                base.resolve("silo-linux-tv").toAbsolutePath().normalize()
            }
            val paths = DesktopPaths(
                dataDir = dataDir,
                preferencesFile = dataDir.resolve("state.enc"),
                playbackJournalFile = dataDir.resolve("playback-journal.json"),
            )
            paths.ensureDirectories()
            return paths
        }
    }
}
