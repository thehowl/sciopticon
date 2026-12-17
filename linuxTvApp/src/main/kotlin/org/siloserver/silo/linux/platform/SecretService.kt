package org.siloserver.silo.linux.platform

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.Base64
import java.util.HexFormat
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

// libsecret's synchronous APIs use a NULL-terminated attribute list.
// Resolve the key once before starting Compose, never during a preference edit.
private interface SecretService : Library {
    fun secret_schema_new(name: String, flags: Int, vararg attributes: Any?): Pointer
    fun secret_schema_unref(schema: Pointer)
    fun secret_password_lookup_sync(
        schema: Pointer, cancel: Pointer?, error: PointerByReference, vararg attributes: Any?,
    ): Pointer?
    fun secret_password_store_sync(
        schema: Pointer, collection: String?, label: String, password: String,
        cancel: Pointer?, error: Pointer?, vararg attributes: Any?,
    ): Int
    fun secret_password_free(password: Pointer)
    fun g_error_free(error: Pointer)
}

private val privatePermissions = PosixFilePermissions.fromString("rw-------")

fun preferencesKey(file: Path): SecretKey? {
    val local = file.resolveSibling("state.key")
    return try {
        // Keep using a local key if the next launch has a working desktop keyring.
        if (Files.notExists(local, NOFOLLOW_LINKS)) {
            keyringKey(file)?.let { return it }
            // A locked keyring may still hold the only key to an existing session.
            if (!Files.notExists(file, NOFOLLOW_LINKS)) return null
            createLocalKey(local)
        }
        val info = Files.readAttributes(local, PosixFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!info.isRegularFile || info.owner().name != System.getProperty("user.name") ||
            !privatePermissions.containsAll(info.permissions())) return null
        val bytes = Files.newInputStream(local, NOFOLLOW_LINKS).use { it.readNBytes(33) }
        if (bytes.size == 32) SecretKeySpec(bytes, "AES") else null
    } catch (_: IOException) {
        null
    }
}

private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

private fun createLocalKey(local: Path) {
    // Publish a complete, owner-only key without replacing a concurrent launch's key.
    val permissions = PosixFilePermissions.asFileAttribute(privatePermissions)
    val temp = Files.createTempFile(local.parent, "state.key", ".tmp", permissions)
    try {
        Files.write(temp, newKey().encoded)
        Files.createLink(local, temp)
    } catch (_: FileAlreadyExistsException) {
        // Read the other launch's key.
    } finally {
        Files.deleteIfExists(temp)
    }
}

// GLib keeps registered types for the life of the process. Keep their library loaded too.
private val secretService by lazy { Native.load("secret-1", SecretService::class.java) }

private fun keyringKey(file: Path): SecretKey? = try {
    val service = secretService
    val digest = MessageDigest.getInstance("SHA-256").digest(file.toString().toByteArray())
    val id = HexFormat.of().formatHex(digest)
    val schema = service.secret_schema_new("org.siloserver.Silo.LinuxTV", 0, "store", 0, null)
    try {
        val error = PointerByReference()
        val stored = service.secret_password_lookup_sync(schema, null, error, "store", id, null)
        when {
            error.value != null -> {
                service.g_error_free(error.value)
                null
            }
            stored != null -> try {
                val bytes = Base64.getDecoder().decode(stored.getString(0))
                require(bytes.size == 32)
                SecretKeySpec(bytes, "AES")
            } finally {
                service.secret_password_free(stored)
            }
            // Never replace a key that may still unlock an existing file.
            !Files.notExists(file, NOFOLLOW_LINKS) -> null
            else -> {
                val key = newKey()
                val encoded = Base64.getEncoder().encodeToString(key.encoded)
                val saved = service.secret_password_store_sync(
                    schema, null, "Sciopticon", encoded, null, null, "store", id, null,
                )
                key.takeIf { saved != 0 }
            }
        }
    } finally {
        service.secret_schema_unref(schema)
    }
} catch (_: LinkageError) {
    null
} catch (_: Exception) {
    null
}
