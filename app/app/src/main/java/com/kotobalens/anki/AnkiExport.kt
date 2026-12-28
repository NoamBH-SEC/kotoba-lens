package com.kotobalens.anki

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.ichi2.anki.api.AddContentApi
import com.kotobalens.AppState
import com.kotobalens.Settings
import com.kotobalens.audio.Speech
import com.kotobalens.data.Card
import com.kotobalens.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Sends flashcards to AnkiDroid in the Kaishi 1.5k layout.
 * It reads the field names of your own "Kaishi 1.5k" note type and fills each one by name,
 * so the cards look exactly like the rest of your Kaishi deck (with word and sentence audio and the photo).
 * If AnkiDroid isn't installed, it makes a .tsv file you can import in Anki instead.
 */
class AnkiExport(private val ctx: Context, private val store: Store, private val speech: Speech) {
    private val settings = Settings.get(ctx)

    companion object {
        const val PERMISSION = "com.ichi2.anki.permission.READ_WRITE_DATABASE"
        const val ANKI_PACKAGE = "com.ichi2.anki"

        /** The fields of Kaishi 1.5k, in order (used when making a new note type or a .tsv). */
        val KAISHI_FIELDS = listOf(
            "Word", "Word Furigana", "Word Meaning", "Word Audio", "Sentence", "Sentence Furigana",
            "Sentence Meaning", "Sentence Audio", "Picture", "Notes", "Pitch Accent", "Pitch Accent Notes",
        )
    }

    fun ankiInstalled(): Boolean = AddContentApi.getAnkiDroidPackageName(ctx) != null

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(ctx, PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** What goes in a field, chosen from the field's name. */
    private fun valueFor(field: String, c: Card, wordAudio: String, sentenceAudio: String, picture: String): String {
        val f = field.lowercase().replace("_", " ").trim()
        return when {
            f == "word" || f == "expression" || f == "vocab" -> c.word
            f.contains("word") && (f.contains("furigana")) -> c.wordFurigana
            f.contains("word") && (f.contains("reading") || f.contains("kana")) -> c.wordReading
            f.contains("word") && (f.contains("meaning") || f.contains("english") || f.contains("definition")) -> c.wordMeaning
            f.contains("word") && (f.contains("audio") || f.contains("sound")) -> wordAudio
            f == "sentence" || f == "example" -> c.sentence
            f.contains("sentence") && f.contains("furigana") -> c.sentenceFurigana
            f.contains("sentence") && (f.contains("meaning") || f.contains("english") || f.contains("translation")) -> c.sentenceMeaning
            f.contains("sentence") && (f.contains("audio") || f.contains("sound")) -> sentenceAudio
            f.contains("picture") || f.contains("image") || f.contains("photo") -> picture
            f == "meaning" -> c.wordMeaning
            f == "reading" -> c.wordReading
            else -> ""
        }
    }

    private fun shareUri(file: File): Uri {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
        ctx.grantUriPermission(ANKI_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return uri
    }

    /** Adds the cards to AnkiDroid. Returns a message for the screen. */
    suspend fun export(cards: List<Card>): String = withContext(Dispatchers.IO) { exportNow(cards) }   // (files, and AnkiDroid's database)

    private suspend fun exportNow(cards: List<Card>): String {
        if (cards.isEmpty()) return "No cards to export."
        if (!ankiInstalled()) return "AnkiDroid isn't installed. Use \"Save as file\" instead."
        if (!hasPermission()) return "Allow access to AnkiDroid first (Learn tab → Allow access to AnkiDroid)."
        val api = AddContentApi(ctx)

        // Find your Kaishi note type, or make a copy of its layout if it isn't there.
        val models = api.modelList ?: return "Couldn't read AnkiDroid. Open AnkiDroid once, then try again."
        val wanted = settings.ankiNoteType
        var modelId = models.entries.firstOrNull { it.value.equals(wanted, ignoreCase = true) }?.key
            ?: models.entries.firstOrNull { it.value.contains("kaishi", ignoreCase = true) }?.key
        var made = ""
        if (modelId == null) {
            modelId = api.addNewCustomModel(
                "Kotoba Lens (Kaishi layout)",
                KAISHI_FIELDS.toTypedArray(),
                arrayOf("Recognition"),
                arrayOf("<div style='font-size:40px'>{{Word}}</div><br>{{Sentence}}<br>{{Picture}}"),
                arrayOf("{{FrontSide}}<hr id=answer><div style='font-size:28px'>{{furigana:Word Furigana}}</div>" +
                    "{{Word Meaning}}<br>{{Word Audio}}<br><br>{{furigana:Sentence Furigana}}<br>{{Sentence Meaning}}" +
                    "<br>{{Sentence Audio}}"),
                ".card { font-family: sans-serif; text-align: center; }",
                null, null,
            ) ?: return "Couldn't create a note type in AnkiDroid."
            made = " (your \"$wanted\" note type wasn't found, so a copy of its layout was made)"
        }
        val fields = api.getFieldList(modelId) ?: return "Couldn't read the note type's fields."

        val deckName = settings.ankiDeck
        val deckId = api.deckList?.entries?.firstOrNull { it.value == deckName }?.key
            ?: api.addNewDeck(deckName) ?: return "Couldn't create the deck \"$deckName\"."

        var added = 0
        var dupes = 0
        val done = HashSet<Long>()
        try {
            for (c in cards) {
                AppState.busy.value = "Making card ${added + dupes + 1} of ${cards.size}: ${c.word}"
                if (api.findDuplicateNotes(modelId, c.word)?.isNotEmpty() == true) { dupes++; done.add(c.id); continue }
                val needsAudio = fields.any { it.lowercase().contains("audio") || it.lowercase().contains("sound") }
                var wordAudio = ""
                var sentAudio = ""
                if (needsAudio) {
                    val wf = File(store.audio, "kl_word_${c.id}.wav")
                    if (speech.toWavFile(c.word, wf, phoneOnly = true)) wordAudio = api.addMediaFromUri(shareUri(wf), "kl_word_${c.id}", "audio") ?: ""
                    if (c.sentence.isNotBlank()) {
                        val sf = File(store.audio, "kl_sent_${c.id}.wav")
                        if (speech.toWavFile(c.sentence, sf, phoneOnly = true)) sentAudio = api.addMediaFromUri(shareUri(sf), "kl_sent_${c.id}", "audio") ?: ""
                    }
                }
                // The card's picture choice (or Settings → Anki's): the moment, one from the web, or none. "From the
                // web" with none picked yet takes the first match for the meaning.
                var card = c
                if (c.pic.ifBlank { settings.ankiPicture } == "web" && store.webPicFile(c.webPic) == null) {
                    val name = WebPictures.firstFor(c.wordMeaning, c.id, store.webPics)
                    if (name.isNotEmpty()) card = c.copy(webPic = name).also { upd -> store.updateCard(upd) }
                }
                var picture = ""
                store.cardPicture(card, settings.ankiPicture)?.let { f ->
                    picture = api.addMediaFromUri(shareUri(f), "kl_${c.id}" + (if (f.name.startsWith("web_")) "_web" else ""), "image") ?: ""
                }
                val values = fields.map { valueFor(it, c, wordAudio, sentAudio, picture) }.toTypedArray()
                val id = api.addNote(modelId, deckId, values, setOf("Kotoba_Lens"))
                if (id != null) { added++; done.add(c.id) }
            }
        } finally {
            // Also if AnkiDroid stops part way: the cards that did go stay marked as sent, and the status line clears
            AppState.busy.value = ""
            store.setExported(done.toSet(), true)
        }
        return "Added $added card(s) to \"$deckName\"" + (if (dupes > 0) ", skipped $dupes already in Anki" else "") + made + "."
    }

    /** Writes the cards to a tab-separated file in the Kaishi field order, for importing in Anki. */
    fun exportTsv(cards: List<Card>): File {
        val f = File(File(ctx.cacheDir, "share").apply { mkdirs() }, "kotoba_lens_cards.tsv")
        val sb = StringBuilder()
        sb.append("#separator:tab\n#html:true\n#notetype:").append(settings.ankiNoteType)
            .append("\n#deck:").append(settings.ankiDeck).append("\n#tags:Kotoba_Lens\n")
        sb.append("#columns:").append(KAISHI_FIELDS.joinToString("\t")).append("\n")
        fun clean(x: String) = x.replace("\t", " ").replace("\n", "<br>")
        for (c in cards) {
            sb.append(KAISHI_FIELDS.joinToString("\t") { clean(valueFor(it, c, "", "", "")) }).append("\n")
        }
        f.writeText(sb.toString())
        return f
    }

    fun shareIntent(file: File): Intent {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/tab-separated-values"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
