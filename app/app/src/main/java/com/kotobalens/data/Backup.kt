package com.kotobalens.data

import android.content.Context
import com.kotobalens.AppState
import com.kotobalens.Settings
import com.kotobalens.assist.ReminderList
import com.kotobalens.assist.Reminders
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.ZoneId
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Everything of yours in one ZIP file, for a new phone: history, photos, flashcards, memories, where things are,
 * reminders, the diary, summaries and settings (not the secret ones, see [SettingsBackup]). Videos aren't in it.
 *
 * Restoring only ever adds: what is on the phone stays, and what it has already isn't added twice. So a backup can be
 * restored on a phone in use, and again after it stopped halfway.
 */
object Backup {
    private const val FORMAT = 1
    private const val INFO = "backup.json"
    private const val SETTINGS = "settings.json"
    private const val REMINDERS = "reminders.json"
    /** The last thing in the file: without it, the file was cut short. */
    private const val END = "end"
    private const val MAX_TEXT = 64L * 1024 * 1024
    private const val MAX_PICTURE = 32L * 1024 * 1024

    /** Not a backup, or one this version can't read. Nothing was changed. */
    class NotABackup(message: String) : Exception(message)

    // ------------------------------------------------------------ saving
    /** Writes it all to [os] and closes it. [progress]: photos written, and of how many. Returns the number of photos. */
    fun write(ctx: Context, store: Store, os: OutputStream, progress: (Int, Int) -> Unit = { _, _ -> }): Int {
        var n = 0
        ZipOutputStream(os.buffered()).use { zip ->
            fun put(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
            }
            put(INFO, JSONObject().put("app", "kotoba-lens").put("format", FORMAT).put("made", System.currentTimeMillis()).toString())
            put(SETTINGS, Settings.get(ctx).forBackup().toString())
            Reminders.load(ctx)
            put(REMINDERS, ReminderList.write(Reminders.list.value.filter { it.active }))
            for (name in store.backupTexts()) store.backupText(name)?.let { put(name, it) }
            // The pictures are JPEGs: compressing them again only costs time
            zip.setLevel(Deflater.NO_COMPRESSION)
            val pictures = store.backupPictures()
            for ((i, p) in pictures.withIndex()) {
                val (name, f) = p
                // (one deleted meanwhile is left out)
                val bytes = try { f.readBytes() } catch (e: IOException) { if (f.exists()) throw e else continue }
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
                n++
                if (i % 20 == 0) progress(i + 1, pictures.size)
            }
            put(END, "")
        }
        return n
    }

    // ------------------------------------------------------------ restoring
    class Result(
        val history: Int, val photos: Int, val cards: Int, val memories: Int, val things: Int, val days: Int, val reminders: Int,
        val settings: Int,
        /** What went wrong, or "". What was restored before that stays. */
        val problem: String,
    ) {
        fun text(): String {
            val parts = listOf(history to "history line", photos to "photo", cards to "flashcard", memories to "memory", things to "saved thing",
                days to "diary entry or summary", reminders to "reminder", settings to "setting").filter { it.first > 0 }
                .map { (n, what) -> "$n " + if (n == 1) what else plural(what) }
            val done = if (parts.isEmpty()) "Everything in this backup is on the phone already." else "Restored " + parts.joinToString(", ") + "."
            return if (problem.isEmpty()) done else "$problem " + (if (parts.isEmpty()) "Nothing was restored." else done)
        }
        private fun plural(what: String) = when (what) {
            "memory" -> "memories"
            "diary entry or summary" -> "diary entries and summaries"
            else -> what + "s"
        }
    }

    /**
     * Adds what is in a backup to what's on the phone. Throws [NotABackup] (nothing changed) if it isn't one; anything
     * that goes wrong after that is in the result. [settings]: the settings too.
     */
    fun read(ctx: Context, store: Store, input: InputStream, settings: Boolean, progress: (Int) -> Unit = {}): Result {
        var history = 0; var photos = 0; var cards = 0; var memories = 0; var things = 0; var days = 0; var reminders = 0; var set = 0
        var problem = ""
        var seen = 0
        ZipInputStream(input.buffered()).use { zip ->
            check(zip)
            var ended = false
            try {
                while (!ended) {
                    val name = (zip.nextEntry ?: break).name
                    when {
                        name == END -> ended = true
                        name == SETTINGS -> if (settings) set = Settings.get(ctx).fromBackup(JSONObject(text(zip)))
                        // (a reminder Android won't set an alarm for mustn't stop the rest)
                        name == REMINDERS -> try { reminders = addReminders(ctx, text(zip)) } catch (e: Exception) {
                            if (e is ZipException) throw e
                            AppState.log("Backup: the reminders couldn't be restored ($e)")
                            problem = "The reminders couldn't be restored."
                        }
                        name == Store.CARDS -> cards = store.addCards(text(zip))
                        name == Store.MEMORIES -> memories = store.addMemories(text(zip))
                        name == Store.THINGS -> things = store.addThings(text(zip))
                        Store.HISTORY_NAME.matches(name) -> history += store.addHistory(name, text(zip))
                        Store.DAY_NAME.matches(name) -> if (store.addDayText(name, text(zip))) days++
                        Store.PICTURE_NAME.matches(name) -> {
                            if (store.addPicture(name) { bytes(zip, MAX_PICTURE) } && !name.startsWith("webpics/")) photos++
                            if (++seen % 20 == 0) progress(seen)
                        }
                        // Anything else is from a newer version, or not ours: left alone
                    }
                }
                if (!ended) problem = CUT_SHORT
            } catch (e: Exception) {
                AppState.log("Backup: restoring stopped: $e")
                problem = if (e is java.io.EOFException || e is ZipException) CUT_SHORT else "Restoring stopped: ${e.message ?: e.javaClass.simpleName}."
            }
        }
        return Result(history, photos, cards, memories, things, days, reminders, set, problem)
    }

    private const val CUT_SHORT = "The file is damaged or not complete."

    private fun check(zip: ZipInputStream) {
        val info = try {
            if (zip.nextEntry?.name != INFO) null else JSONObject(String(bytes(zip, 10_000)))
        } catch (e: Exception) { null }
        if (info == null || info.optString("app") != "kotoba-lens") throw NotABackup("This isn't a Kotoba Lens backup.")
        if (info.optInt("format") > FORMAT) throw NotABackup("This backup was made by a newer version of the app. Update the app first.")
    }

    private fun text(zip: InputStream) = String(bytes(zip, MAX_TEXT), Charsets.UTF_8)

    /** What is left of this entry; more than [most] is refused, so a made-up file can't fill the memory. */
    private fun bytes(zip: InputStream, most: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val b = ByteArray(64 * 1024)
        while (true) {
            val n = zip.read(b)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > most) throw IOException("something in the file is too big")
            out.write(b, 0, n)
        }
    }

    /** Only those still to come: one that should have gone off meanwhile isn't said now. Repeating ones go on. */
    private fun addReminders(ctx: Context, text: String): Int {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        Reminders.load(ctx)
        val have = Reminders.list.value.map { it.id }.toSet()
        val new = ReminderList.fire(ReminderList.rezone(ReminderList.read(text), now, zone), now, zone).list
            .filter { it.active && it.due > now && it.id !in have }
        if (new.isNotEmpty()) Reminders.restore(ctx, new)
        return new.size
    }

    /** The file name a line in a backup gives for its photo, or "" if it isn't a name this app makes (it could point anywhere). */
    internal fun photoName(name: String) = if (Regex("(thing_)?\\d{1,19}\\.jpg").matches(name)) name else ""
    internal fun webName(name: String) = if (Regex("web_\\d{1,19}(_\\d{1,9})?\\.(jpg|png)").matches(name)) name else ""
}
