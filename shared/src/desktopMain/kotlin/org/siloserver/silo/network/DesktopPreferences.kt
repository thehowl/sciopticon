package org.siloserver.silo.network

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Create private files before writing credentials or playback history. */
fun Path.writePrivateFile(write: (java.io.OutputStream) -> Unit) {
    Files.createDirectories(parent)
    val temporary = Files.createTempFile(parent, fileName.toString(), ".tmp")
    try {
        Files.newOutputStream(temporary).use(write)
        try {
            Files.move(temporary, this, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temporary, this, StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(temporary)
    }
}

/** The registry and credential slots share one authenticated, atomic snapshot. */
class DesktopPreferences(val file: Path, private val key: SecretKey?) {
    private val lock = Any()
    private val values = LinkedHashMap<String, String>()
    private val header = "SILO1".toByteArray()
    val persistent: Boolean

    init {
        persistent = key != null && try {
            val legacy = file.resolveSibling("state.properties")
            val props = Properties()
            when {
                Files.exists(file) -> {
                    val bytes = Files.readAllBytes(file)
                    require(bytes.copyOfRange(0, header.size).contentEquals(header))
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, header.size, 12))
                    val offset = header.size + 12
                    cipher.doFinal(bytes, offset, bytes.size - offset).inputStream().use(props::load)
                }
                Files.exists(legacy) -> {
                    Files.newInputStream(legacy).use(props::load)
                    save(props)
                    Files.delete(legacy)
                }
            }
            props.stringPropertyNames().forEach { values[it] = props.getProperty(it) }
            true
        } catch (_: Exception) {
            // Leave an unreadable snapshot intact, including on a later sign-in.
            false
        }
        if (!persistent) System.err.println("[storage] Secure storage unavailable. Using a temporary session.")
    }

    private fun save(props: Properties) {
        val bytes = ByteArrayOutputStream().apply { props.store(this, null) }.toByteArray()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, requireNotNull(key))
        require(cipher.iv.size == 12)
        file.writePrivateFile { out ->
            out.write(header)
            out.write(cipher.iv)
            out.write(cipher.doFinal(bytes))
        }
    }

    fun getString(key: String, default: String? = null): String? = synchronized(lock) {
        values[key] ?: default
    }

    fun getLong(key: String, default: Long = 0L): Long = synchronized(lock) {
        values[key]?.toLongOrNull() ?: default
    }

    fun getBoolean(key: String, default: Boolean = false): Boolean = synchronized(lock) {
        values[key]?.toBooleanStrictOrNull() ?: default
    }

    fun getInt(key: String, default: Int = 0): Int = synchronized(lock) {
        values[key]?.toIntOrNull() ?: default
    }

    fun contains(key: String): Boolean = synchronized(lock) { key in values }

    val all: Map<String, String> get() = synchronized(lock) { values.toMap() }

    fun edit(): Editor = Editor(this)

    internal fun applyChanges(changes: Map<String, String?>) {
        synchronized(lock) {
            val next = LinkedHashMap(values)
            changes.forEach { (key, value) ->
                if (value == null) next.remove(key) else next[key] = value
            }
            if (persistent) save(Properties().apply { putAll(next) })
            values.clear()
            values.putAll(next)
        }
    }

    class Editor internal constructor(private val prefs: DesktopPreferences) {
        private val changes = LinkedHashMap<String, String?>()

        fun putString(key: String, value: String?): Editor {
            changes[key] = value
            return this
        }

        fun putLong(key: String, value: Long): Editor {
            changes[key] = value.toString()
            return this
        }

        fun putBoolean(key: String, value: Boolean): Editor {
            changes[key] = value.toString()
            return this
        }

        fun putInt(key: String, value: Int): Editor {
            changes[key] = value.toString()
            return this
        }

        fun remove(key: String): Editor {
            changes[key] = null
            return this
        }

        fun commit(): Boolean {
            return try {
                prefs.applyChanges(changes)
                true
            } catch (failure: Exception) {
                System.err.println("Silo DesktopPreferences commit failed: " + failure.message)
                false
            }
        }

        fun apply() {
            commit()
        }
    }
}
