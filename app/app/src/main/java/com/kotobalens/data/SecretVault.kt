package com.kotobalens.data

import java.util.concurrent.ConcurrentHashMap

/**
 * Stored secrets by name: encrypted on disk, decrypted in memory only. Kept apart from SharedPreferences so the
 * rules can be unit tested:
 *  - A secret is never written as plain text. If encryption fails, [set] writes nothing, keeps the new value in
 *    memory for this run only (so the app keeps working until it restarts) and reports the problem.
 *  - A value that can't be decrypted reads as empty and is reported, but is left on disk untouched (a later
 *    save replaces it): nothing garbled is handed back as if it were the real secret.
 *  - A plain-text value from an older version is encrypted the first time it's read. If that fails it stays
 *    as it was (it is no worse than before) and the problem is reported.
 *
 * [onProblem] gets a message that names the setting and the reason, never the secret.
 */
class SecretVault(
    private val cipher: (String) -> String,
    private val opener: (String) -> Opened,
    private val read: (String) -> String,
    private val write: (String, String) -> Unit,
    private val onProblem: (key: String, message: String) -> Unit,
) {
    private val cache = ConcurrentHashMap<String, String>()

    @Synchronized
    fun get(k: String): String = cache[k] ?: load(k).also { cache[k] = it }

    private fun load(k: String): String {
        val stored = read(k)
        return when (val o = opener(stored)) {
            is Opened.Ok -> o.plain
            is Opened.Failed -> { onProblem(k, "The saved $k can't be read: ${o.reason.text}. Please enter it again."); "" }
            is Opened.Legacy -> {
                try {
                    write(k, cipher(o.plain))
                } catch (e: SealException) {
                    onProblem(k, "The saved $k is still unencrypted: ${e.message}")
                }
                o.plain
            }
        }
    }

    /** Saves [v] encrypted. Returns false (and writes nothing) if it couldn't be encrypted. */
    @Synchronized
    fun set(k: String, v: String): Boolean {
        val sealed = try {
            cipher(v)
        } catch (e: SealException) {
            cache[k] = v   // usable until the app restarts, but never written down unencrypted
            onProblem(k, "This wasn't saved, because the phone couldn't encrypt it. Try again. (${e.message})")
            return false
        }
        write(k, sealed)
        cache[k] = v
        return true
    }
}
