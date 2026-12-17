package org.siloserver.silo.linux.platform

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.nio.file.Path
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

fun preferencesKey(file: Path): SecretKey? = try {
    val service = Native.load("secret-1", SecretService::class.java)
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
            file.toFile().exists() -> null
            else -> {
                val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
                val encoded = Base64.getEncoder().encodeToString(key.encoded)
                val saved = service.secret_password_store_sync(
                    schema, null, "Silo Linux TV", encoded, null, null, "store", id, null,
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
