package com.kotobalens

import com.kotobalens.data.FailReason
import com.kotobalens.data.Opened
import com.kotobalens.data.SealException
import com.kotobalens.data.SecretCipher
import com.kotobalens.data.SecretKeySource
import com.kotobalens.data.SecretVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Secrets must never be saved unencrypted because encryption failed (data/SecretBox.kt, data/SecretVault.kt). */
class SecretBoxTest {
    private class MemKeys : SecretKeySource {
        var key: SecretKey? = null
        var failCreate = false
        var failGet = false
        override fun existing(): SecretKey? { if (failGet) throw IllegalStateException("keystore down"); return key }
        override fun create(): SecretKey {
            if (failCreate) throw java.security.ProviderException("no keystore")
            return KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
        }
    }

    private val secret = "test-api-key-not-real-0123456789"

    @Test fun roundTrip() {
        val c = SecretCipher(MemKeys())
        val sealed = c.seal(secret)
        assertTrue(c.isSealed(sealed))
        assertFalse(sealed.contains(secret))
        assertEquals(Opened.Ok(secret), c.open(sealed))
    }

    @Test fun unicodeRoundTrip() {
        val c = SecretCipher(MemKeys())
        assertEquals(Opened.Ok("パスワード🔑"), c.open(c.seal("パスワード🔑")))
    }

    @Test fun emptyValues() {
        val c = SecretCipher(MemKeys())
        assertEquals("", c.seal(""))
        assertEquals(Opened.Ok(""), c.open(""))
    }

    @Test fun encryptionFailureThrowsAndNeverReturnsPlaintext() {
        val keys = MemKeys().apply { failCreate = true }
        try {
            SecretCipher(keys).seal(secret)
            fail("seal must not succeed without a key")
        } catch (e: SealException) {
            assertFalse("the message must not contain the secret", e.message!!.contains(secret))
        }
    }

    @Test fun missingKeyIsReportedNotRecreated() {
        val keys = MemKeys()
        val sealed = SecretCipher(keys).seal(secret)
        keys.key = null   // e.g. the app's data was restored onto another phone
        assertEquals(Opened.Failed(FailReason.KEY_MISSING), SecretCipher(keys).open(sealed))
        assertEquals("open must not create a new key", null, keys.key)
    }

    @Test fun keystoreErrorOnReadIsKeyMissing() {
        val keys = MemKeys()
        val sealed = SecretCipher(keys).seal(secret)
        keys.failGet = true
        assertEquals(Opened.Failed(FailReason.KEY_MISSING), SecretCipher(keys).open(sealed))
    }

    @Test fun replacedKeyIsUnreadable() {
        val keys = MemKeys()
        val sealed = SecretCipher(keys).seal(secret)
        keys.create()   // invalidated and replaced
        assertEquals(Opened.Failed(FailReason.UNREADABLE), SecretCipher(keys).open(sealed))
    }

    @Test fun damagedValuesAreReported() {
        val keys = MemKeys()
        val c = SecretCipher(keys)
        val sealed = c.seal(secret)
        val flipped = sealed.dropLast(2) + (if (sealed[sealed.length - 2] == 'A') "B" else "A") + sealed.last()
        assertEquals(Opened.Failed(FailReason.UNREADABLE), c.open(flipped))
        for (bad in listOf("enc1:", "enc1:abc", "enc1::", "enc1:!!!:###", "enc1:AAAA:AAAA", "enc1:a:b:c")) {
            assertEquals(bad, Opened.Failed(FailReason.MALFORMED), c.open(bad))
        }
    }

    @Test fun legacyPlainValueIsRecognised() {
        assertEquals(Opened.Legacy("old-plain"), SecretCipher(MemKeys()).open("old-plain"))
    }

    // ---------------------------------------------------------------- the vault (what Settings does)

    private class Harness(val keys: MemKeys = MemKeys()) {
        val disk = HashMap<String, String>()
        val problems = mutableListOf<String>()
        val cipher = SecretCipher(keys)
        fun vault() = SecretVault(cipher::seal, cipher::open, { disk[it] ?: "" }, { k, v -> disk[k] = v }, { _, m -> problems += m })
    }

    @Test fun vaultStoresEncrypted() {
        val h = Harness()
        assertTrue(h.vault().set("apiKey", secret))
        assertTrue(h.cipher.isSealed(h.disk["apiKey"]!!))
        assertEquals(secret, h.vault().get("apiKey"))   // a fresh vault reads it back from disk
    }

    @Test fun vaultNeverWritesPlaintextWhenEncryptionFails() {
        val h = Harness(MemKeys().apply { failCreate = true })
        h.disk["apiKey"] = "enc1:previous"
        val v = h.vault()
        assertFalse(v.set("apiKey", secret))
        assertEquals("the old stored value is untouched", "enc1:previous", h.disk["apiKey"])
        assertFalse(h.disk.values.any { it.contains(secret) })
        assertEquals("usable in memory for this run", secret, v.get("apiKey"))
        assertEquals(1, h.problems.size)
        assertFalse(h.problems.single().contains(secret))
    }

    @Test fun vaultMigratesLegacyPlaintext() {
        val h = Harness()
        h.disk["githubToken"] = "ghp_legacy"
        assertEquals("ghp_legacy", h.vault().get("githubToken"))
        assertTrue(h.cipher.isSealed(h.disk["githubToken"]!!))
        assertEquals("ghp_legacy", h.vault().get("githubToken"))
        assertTrue(h.problems.isEmpty())
    }

    @Test fun vaultLegacyMigrationFailureKeepsValueAndReports() {
        val h = Harness(MemKeys().apply { failCreate = true })
        h.disk["githubToken"] = "ghp_legacy"
        assertEquals("ghp_legacy", h.vault().get("githubToken"))
        assertEquals("ghp_legacy", h.disk["githubToken"])
        assertEquals(1, h.problems.size)
        assertFalse(h.problems.single().contains("ghp_legacy"))
    }

    @Test fun vaultUnreadableValueIsEmptyReportedAndPreserved() {
        val h = Harness()
        h.vault().set("clipNetworks", """[{"s":"Home","p":"hunter2"}]""")
        val stored = h.disk["clipNetworks"]!!
        h.keys.key = null
        val v = h.vault()
        assertEquals("", v.get("clipNetworks"))
        assertEquals("not overwritten by a failed read", stored, h.disk["clipNetworks"])
        assertEquals(1, h.problems.size)
        assertFalse(h.problems.single().contains("hunter2"))
    }

    @Test fun vaultEmptyValue() {
        val h = Harness()
        assertEquals("", h.vault().get("apiKey"))
        assertTrue(h.vault().set("apiKey", ""))
        assertEquals("", h.disk["apiKey"])
        assertTrue(h.problems.isEmpty())
    }

    @Test fun existingAndroidFormatStillDecrypts() {
        // A value in the exact format the old SecretBox wrote (android.util.Base64.NO_WRAP = standard, no wrap)
        val keys = MemKeys().apply { create() }
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply { init(javax.crypto.Cipher.ENCRYPT_MODE, keys.key) }
        val out = c.doFinal(secret.toByteArray())
        val b64 = java.util.Base64.getEncoder()
        val old = "enc1:" + b64.encodeToString(c.iv) + ":" + b64.encodeToString(out)
        assertEquals(Opened.Ok(secret), SecretCipher(keys).open(old))
    }
}
