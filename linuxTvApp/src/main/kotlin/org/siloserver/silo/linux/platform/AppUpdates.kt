package org.siloserver.silo.linux.platform

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

// Only the managed launcher can restart into another version. Pin the installer
// to the running package so a concurrent change to current cannot replace it.
internal class AppUpdates(private val scope: CoroutineScope) {
    private val installer = packageRoot?.resolve("resources/install-sciopticon.sh")
    val enabled = installer != null && Files.isExecutable(installer) &&
        System.getenv("SCIOPTICON_INSTALL_ROOT") != null
    private val exitOnly = System.getenv("SCIOPTICON_EXIT_AFTER_UPDATE") == "1"
    private var next: String? = null
    private var checking = false
    var installing by mutableStateOf(false)
        private set
    var exitRequested by mutableStateOf(false)
        private set
    var label by mutableStateOf("Check for updates")
        private set

    init {
        if (enabled) activate()
    }

    fun activate() {
        if (!enabled || checking || installing) return
        val version = next
        installing = version != null
        checking = !installing
        label = when {
            !installing -> "Checking for updates…"
            exitOnly -> "Installing v$version… Open Sciopticon again after it exits."
            else -> "Installing v$version…"
        }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val args = if (version == null) listOf("--check") else listOf("--update", version)
                try {
                    val child = ProcessBuilder(listOf(installer.toString()) + args)
                        .redirectError(ProcessBuilder.Redirect.INHERIT).start()
                    val output = child.inputStream.bufferedReader().use { it.readText().trim() }
                    output.takeIf { child.waitFor() == 0 }
                } catch (_: IOException) {
                    null
                }
            }
            checking = false
            installing = false
            when {
                result == null -> label = "Update failed · Retry"
                version != null -> exitRequested = true
                newer(result) -> {
                    next = result
                    label = if (exitOnly) "Update to v$result & exit" else "Update to v$result & restart"
                }
                else -> label = "Up to date · Check again"
            }
        }
    }

    private fun newer(version: String): Boolean {
        val current = SCIOPTICON_VERSION.split('.').map { it.toInt() }
        val latest = version.split('.').map { it.toIntOrNull() ?: return false }
        if (latest.size != current.size) return false
        val i = latest.indices.firstOrNull { latest[it] != current[it] } ?: return false
        return latest[i] > current[i]
    }
}
