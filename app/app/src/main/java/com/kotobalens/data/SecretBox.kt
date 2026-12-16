package com.kotobalens.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts small secrets (the Gemini key, the GitHub token, the clip's Wi-Fi passwords) before they go into the
 * app's settings file. The AES key lives in Android's Keystore (in the phone's secure hardware where it has one)
 * and never leaves it, so the settings file alone is useless.
 *
 * It fails closed: if encryption fails, [seal] throws [SealException] and nothing may be written. Decryption
 * reports why it failed ([Opened.Failed]) instead of handing back an empty or garbled value as if it were real.
 * Values written before encryption existed (plain text) come back as [Opened.Legacy] so they can be migrated.
 */
object SecretBox {
    private val cipher = SecretCipher(AndroidKeystoreKeys)

    fun isSealed(stored: String) = cipher.isSealed(stored)
    /** Encrypts [plain]. Throws [SealException] (with a message safe to show or log) if it can't. */
    fun seal(plain: String): String = cipher.seal(plain)
    fun open(stored: String): Opened = cipher.open(stored)
}

/** Encryption failed; the secret must not be saved. The message never contains the secret. */
class SealException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The result of reading a stored secret. */
sealed class Opened {
    /** Decrypted (or empty: nothing was saved). */
    data class Ok(val plain: String) : Opened()
    /** Saved as plain text by an older version: readable, but should be encrypted now. */
    data class Legacy(val plain: String) : Opened()
    /** Encrypted, but can't be decrypted: [reason] says why (safe to log; contains no secret). */
    data class Failed(val reason: FailReason) : Opened()
}

enum class FailReason(val text: String) {
    /** The Keystore key is gone (the app's data was restored to another phone, or the key was deleted). */
    KEY_MISSING("its encryption key is missing from this phone"),
    /** The key exists but the value doesn't match it (key invalidated or replaced, or the value was damaged). */
    UNREADABLE("it can't be decrypted (the key was replaced or the saved value is damaged)"),
    /** Not in the format this app writes. */
    MALFORMED("the saved value is not in a known format"),
}

/** Where the AES key comes from: Android's Keystore in the app, a plain in-memory key in tests. */
interface SecretKeySource {
    /** The existing key, or null if there is none. Must not create one. */
    fun existing(): SecretKey?
    /** Creates (and keeps) a new key. Only called when encrypting and no key exists. */
    fun create(): SecretKey
}

/** The format and the fail-closed rules, separate from Android so they can be unit tested. */
class SecretCipher(private val keys: SecretKeySource) {
    fun isSealed(stored: String) = stored.startsWith(PREFIX)

    fun seal(plain: String): String {
        if (plain.isEmpty()) return ""
        try {
            val key = keys.existing() ?: keys.create()
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.ENCRYPT_MODE, key)
            val out = c.doFinal(plain.toByteArray(Charsets.UTF_8))
            val iv = c.iv ?: throw SealException("the cipher gave no IV")
            return PREFIX + B64E.encodeToString(iv) + ":" + B64E.encodeToString(out)
        } catch (e: SealException) {
            throw e
        } catch (e: Exception) {
            // Only the exception's type: a message could, in principle, echo input
            throw SealException("Couldn't encrypt (${e.javaClass.simpleName})", e)
        }
    }

    fun open(stored: String): Opened {
        if (stored.isEmpty()) return Opened.Ok("")
        if (!isSealed(stored)) return Opened.Legacy(stored)
        val parts = stored.removePrefix(PREFIX).split(':')
        if (parts.size != 2 || parts[0].isEmpty() || parts[1].isEmpty()) return Opened.Failed(FailReason.MALFORMED)
        val iv: ByteArray
        val body: ByteArray
        try {
            iv = B64D.decode(parts[0]); body = B64D.decode(parts[1])
        } catch (e: IllegalArgumentException) {
            return Opened.Failed(FailReason.MALFORMED)
        }
        if (iv.size != IV_BYTES || body.size < TAG_BITS / 8) return Opened.Failed(FailReason.MALFORMED)
        // Never create a key here: a new key can't decrypt the old value, and would hide that the old key is gone
        val key = runCatching { keys.existing() }.getOrNull() ?: return Opened.Failed(FailReason.KEY_MISSING)
        return try {
            val c = Cipher.getInstance(TRANSFORM)
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            Opened.Ok(String(c.doFinal(body), Charsets.UTF_8))
        } catch (e: Exception) {
            // AEADBadTagException (wrong key or damaged value), KeyPermanentlyInvalidatedException, ...
            Opened.Failed(FailReason.UNREADABLE)
        }
    }

    companion object {
        const val PREFIX = "enc1:"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
        private const val IV_BYTES = 12
        // Same alphabet and no line breaks, as android.util.Base64.NO_WRAP wrote before (values stay readable)
        private val B64E = Base64.getEncoder()
        private val B64D = Base64.getDecoder()
    }
}

/** The real key, in Android's Keystore. */
object AndroidKeystoreKeys : SecretKeySource {
    private const val ALIAS = "kotobalens-secrets"

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    override fun existing(): SecretKey? = store().getKey(ALIAS, null) as? SecretKey

    @Synchronized
    override fun create(): SecretKey {
        existing()?.let { return it }   // another thread may have just made it
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }
}
