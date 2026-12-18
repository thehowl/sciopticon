package org.siloserver.silo.linux.platform

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

internal val packageRoot = System.getProperty("jpackage.app-path")?.let { Path.of(it).toRealPath().parent.parent }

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
            val override = System.getenv("SCIOPTICON_DATA_DIR")?.trim()?.takeIf { it.isNotEmpty() }
            val dataDir = if (override != null) {
                Paths.get(override).toAbsolutePath().normalize()
            } else {
                val xdg = System.getenv("XDG_DATA_HOME")?.trim()?.takeIf { it.isNotEmpty() }
                val base = if (xdg != null) {
                    Paths.get(xdg)
                } else {
                    Paths.get(System.getProperty("user.home"), ".local", "share")
                }
                // The keyring lookup includes the full path. Keep existing logins usable.
                val previous = base.resolve("silo-linux-tv")
                val current = base.resolve("sciopticon")
                (if (!Files.exists(current) && Files.exists(previous)) previous else current).toAbsolutePath().normalize()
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
