package com.kotobalens.features

import android.content.Context
import com.kotobalens.AppLog
import com.kotobalens.AppState
import com.kotobalens.Settings
import com.kotobalens.ai.AiResult
import com.kotobalens.ai.Gemini
import com.kotobalens.ai.OfflineAi
import com.kotobalens.ai.Part
import com.kotobalens.ai.Prompts
import com.kotobalens.audio.Codec
import com.kotobalens.audio.Say
import com.kotobalens.audio.Speech
import com.kotobalens.ble.BleClient
import com.kotobalens.ble.Protocol
import com.kotobalens.data.Card
import com.kotobalens.data.Entry
import com.kotobalens.data.Store
import com.kotobalens.data.str
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * The brain: what happens when a photo, a button press or a voice recording arrives from the clip.
 */
class Pipeline(
    private val ctx: Context,
    private val store: Store,
    private val gemini: Gemini,
    private val offline: OfflineAi,
    private val speech: Speech,
    private val ble: () -> BleClient?,
    private val ankiProgress: com.kotobalens.anki.AnkiProgress,
    /** Carries out a spoken command ("Hi ESP, start recording"): video_start, video_stop, pause, resume, look. */
    private val onCommand: (String) -> Unit = {},
    /** Records a short answer on the clip (after a question like "Add it? Say yes or no"). False if it can't. */
    private val listenForAnswer: suspend () -> Boolean = { false },
) {
    private val s = Settings.get(ctx)
    private val busy = Mutex()
    /** The recap, the diary and the summaries. */
    val day = DayTexts(s, store, gemini, speech, ankiProgress)

    /** Assistant mode: a general smart-glasses assistant, with nothing Japanese unless you ask or it's in view. */
    private val assistantMode get() = s.mode == "assistant"

    /** Answers questions and does what you ask (timers, reminders, calendar, finding things). */
    val assistant = Assistant(ctx, store, gemini, speech, { ok -> beep(if (ok) Protocol.BEEP_READY else Protocol.BEEP_ERROR) },
        { freshPhoto() }, { forAi(it, 1024) }, listenForAnswer) { intent, heard -> command(intent, heard) }

    /** Someone is waiting for the photo the clip was just asked for ("remember where I put this"). */
    @Volatile private var photoWaiter: kotlinx.coroutines.CompletableDeferred<ByteArray?>? = null

    /** Asks the clip for a photo now and waits for it (at most 15 s). Null if paused, not connected or nothing came. */
    private suspend fun freshPhoto(): ByteArray? {
        if (AppState.paused.value) return null
        val b = ble() ?: return null
        if (!b.ready) return null
        val d = kotlinx.coroutines.CompletableDeferred<ByteArray?>()
        photoWaiter = d
        return try {
            if (!b.command(Protocol.CMD_CAPTURE)) null else kotlinx.coroutines.withTimeoutOrNull(15_000) { d.await() }
        } finally { photoWaiter = null }
    }

    private var lastPhoto: ByteArray? = null
    private var lastPhotoAt = 0L

    /** What the clip sees now, to go with a question: the last photo, if it's fresh. Nothing while paused, and never again after that. */
    private fun inView(): ByteArray? {
        if (AppState.paused.value) lastPhoto = null
        return lastPhoto?.takeIf { System.currentTimeMillis() - lastPhotoAt < 90_000 }
    }

    // The open quiz question, if any
    private var quizQuestion = ""
    private var quizAnswer = ""
    private var quizSay: List<Say> = emptyList()
    private var quizCard: JSONObject? = null
    private var quizPhoto = ""

    private suspend fun beep(kind: Int) { ble()?.command(Protocol.CMD_BEEP, kind.toByte()) }

    private fun status(text: String) { AppState.busy.value = text }

    // ------------------------------------------------------------ photos
    private var lastAwayDescribed = 0L
    private var lastAutoAt = 0L
    /** When the photo came that was last spoken about by itself (see [staysQuiet]). */
    private var lastSaidAt = 0L

    /**
     * Full-size photos (Wi-Fi mode) are made smaller for the AI; the full one is what gets saved.
     * The photo as sent to the AI: at most [maxSide] pixels on its longest side. A bigger photo is decoded at a
     * reduced size (inSampleSize) instead of full size, so a large photo never needs its full-size bitmap.
     */
    private fun forAi(jpeg: ByteArray, maxSide: Int = 1600): ByteArray = runCatching {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, o)
        if (maxOf(o.outWidth, o.outHeight) <= maxSide) return jpeg
        val small = com.kotobalens.ui.Decode.bounded(jpeg, maxSide) ?: return jpeg
        try {
            val out = java.io.ByteArrayOutputStream()
            small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
            out.toByteArray()
        } finally { small.recycle() }
    }.getOrDefault(jpeg)

    /** Automatic speech stays quiet: paused or stopped while the sentence was being made, or you're talking to it. */
    private fun quietNow() = AppState.paused.value || !AppState.capturing.value || AppState.talking()

    /**
     * [done] is called once the clip may forget a photo from its card: it's saved here, or never will be. Not called:
     * the clip keeps it and sends it again later.
     */
    suspend fun onPhoto(original: ByteArray, reason: Int, takenAt: Long = 0, done: suspend () -> Unit = {}) {
        // Paused: nothing is looked at, saved or sent, "Keep every photo" included (a photo can still arrive if it
        // was on its way when you paused, or if the clip's button is pressed). Not capturing: only a press counts.
        if (AppState.paused.value) {
            AppState.log("Photo not used: paused")
            if (reason == Protocol.REASON_BUTTON) beep(Protocol.BEEP_PAUSED)   // so a press isn't met with silence
            return
        }
        val card = reason == Protocol.REASON_QUEUED && !AppState.keepCardPhotos
        if (!AppState.capturing.value && (reason == Protocol.REASON_AUTO || card)) {
            AppState.log("Photo not used: not capturing"); return
        }
        // With Blur faces on, a photo that couldn't be checked is dropped: it is never sent, shown or saved
        val full = if (!s.blurFaces) original else when (val b = com.kotobalens.privacy.FaceBlur.blur(original)) {
            is com.kotobalens.privacy.BlurResult.Ok -> { if (b.faces > 0) AppState.log("Blurred ${b.faces} face(s)"); b.jpeg }
            is com.kotobalens.privacy.BlurResult.Failed -> {
                AppState.log("Photo not used: face blur failed (${b.reason}). With Blur faces on, a photo that " +
                    "can't be blurred is never sent or saved.")
                if (reason == Protocol.REASON_BUTTON || reason == Protocol.REASON_REQUEST) beep(Protocol.BEEP_ERROR)
                if (reason == Protocol.REASON_REQUEST) photoWaiter?.complete(null)
                done()
                return
            }
        }
        val jpeg = forAi(full)
        // Photos kept on the card while away follow the same rule: nothing while paused or not capturing
        if (reason == Protocol.REASON_QUEUED) {
            if (AppState.paused.value || (!AppState.capturing.value && !AppState.keepCardPhotos)) {
                AppState.log("A photo from the card wasn't used: paused"); return
            }
            onAwayPhoto(full, jpeg, takenAt, done); return
        }
        if (AppState.paused.value) return            // (paused while its faces were being blurred)
        if (reason == Protocol.REASON_REQUEST) photoWaiter?.let { w ->      // asked for by the assistant: no sentence about it
            lastPhoto = jpeg; lastPhotoAt = System.currentTimeMillis()
            if (w.complete(full)) return
        }
        // "Keep every photo" (for time-lapses): saved now, even if no sentence is made for it
        val kept = if (s.keepAllPhotos) store.savePhoto(full, System.currentTimeMillis()) else ""
        lastPhoto = jpeg
        lastPhotoAt = System.currentTimeMillis()
        val pressed = reason != Protocol.REASON_AUTO
        // Not capturing (connected only): a press still gets an answer, automatic photos don't
        if (!pressed && !AppState.capturing.value) return
        // An automatic photo while still busy with the last one is skipped (the clip sends another later).
        if (!pressed && busy.isLocked) return
        // Pacing: automatic sentences are spaced out so the free calls last the day. Presses always go through.
        if (!pressed) {
            val gap = gemini.pacedGapMs()
            if (System.currentTimeMillis() - lastAutoAt < gap) return
            lastAutoAt = System.currentTimeMillis()
        }
        busy.withLock {
            try {
                if (!assistantMode && s.extras && s.quiz) quizFromPhoto(jpeg, pressed, full, kept)
                else describe(jpeg, pressed, full = full, kept = kept)
            } finally {
                status("")
            }
        }
    }

    /**
     * A photo the clip kept on its microSD card while the phone was away. It's old news, so nothing is
     * spoken: it goes into History (with a sentence, if that setting is on) for the recap and journal.
     * At most one sentence per 3 minutes of away time, to save the free allowance. The photo is saved first: the
     * sentence is added when there is one, so nothing is lost without internet or when the free calls are used up.
     */
    private suspend fun onAwayPhoto(full: ByteArray, jpeg: ByteArray, takenAt: Long, done: suspend () -> Unit) {
        val time = if (takenAt > 1_700_000_000L) takenAt * 1000 else System.currentTimeMillis()
        // The clip sends a photo again if it didn't hear that the phone has it: already in History, so skip it
        if (takenAt > 1_700_000_000L && store.entries(store.dayOf(time)).any { it.time == time }) {
            AppState.log("A photo from the card was already here; skipped"); done(); return
        }
        val kept = if (s.keepAllPhotos || s.savePhotos) store.savePhoto(full, time) else ""
        if (kept.isNotEmpty()) store.add(Entry(time, "away", "", "", "", photo = kept))
        done()
        busy.withLock {
            try {
                if (s.describeAway && kotlin.math.abs(time - lastAwayDescribed) >= 180_000) {
                    lastAwayDescribed = time
                    describe(jpeg, pressed = false, silent = true, time = time, full = full, kept = kept)
                }
            } finally { status("") }
        }
    }

    private fun useOfflineFirst() = s.offline == "always"

    /** Asks the AI (online, or the phone's built-in model), returns the parsed JSON or null. */
    private suspend fun ask(system: String, parts: List<Part>, json: Boolean = true, search: Boolean = false,
                            offlinePhoto: ByteArray? = null): Pair<JSONObject?, AiResult> {
        if (!useOfflineFirst()) {
            val r = gemini.generate(system, parts, json = json, search = search)
            if (r.ok) return Gemini.parseJson(r.text) to r
            AppState.log(r.error)
            if (s.offline == "off" || offlinePhoto == null) return null to r
        }
        if (offlinePhoto != null && s.offline != "off") {
            status("Thinking (offline)…")
            if (assistantMode) {
                val text = offline.run(Prompts.ASSISTANT_OFFLINE, offlinePhoto).trim()
                if (text.isNotEmpty()) return JSONObject().put("say", text).put("changed", true).put("offline", true) to
                    AiResult(true, text, "gemini-nano (offline)")
                return null to AiResult(false, "", "", "Offline AI needs the app open on screen")
            }
            val text = offline.run(Prompts.offline(s), offlinePhoto)
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isNotEmpty()) {
                val o = JSONObject().put("sentence", lines[0]).put("reading", lines.getOrElse(1) { "" })
                    .put("english", lines.getOrElse(2) { "" }).put("changed", true).put("offline", true)
                return o to AiResult(true, text, "gemini-nano (offline)")
            }
            return null to AiResult(false, "", "", "Offline AI needs the app open on screen")
        }
        return null to AiResult(false, "", "", "No answer")
    }

    private suspend fun describe(jpeg: ByteArray, pressed: Boolean, silent: Boolean = false,
                                 time: Long = System.currentTimeMillis(), full: ByteArray = jpeg, kept: String = "") {
        status(if (silent) "Catching up on photos taken while away…" else "Looking…")
        val recent = store.recentForAi(5)
        if (assistantMode) { describeAssistant(jpeg, pressed, silent, time, full, kept, recent); return }
        val vocab = if (s.useAnkiProgress) ankiProgress.forPrompt(weakPicks = 3) else null
        val (sys, user) = Prompts.narrate(s, recent, pressed, vocab)
        val (o, r) = ask(sys, listOf(Part.Image(jpeg), Part.Text(user)), offlinePhoto = jpeg)
        if (o == null) {
            if (pressed) { beep(Protocol.BEEP_ERROR); AppState.log("Couldn't describe: ${r.error}") }
            else if (silent && kept.isNotEmpty()) AppState.log("No sentence for a photo from the card; the photo is in History")
            return
        }
        if (!pressed && !silent && staysQuiet(o.optBoolean("changed", true), s.maxQuietSec, time - lastSaidAt)) {
            AppState.log("Nothing new in view, staying quiet")
            return
        }
        val ja = o.str("sentence").trim()
        val note = o.str("note").trim()
        if (ja.isEmpty() && note.isEmpty()) return
        val now = time
        val photo = kept.ifEmpty { if (s.savePhotos) store.savePhoto(full, now) else "" }
        val wordsJson = o.optJSONArray("words")?.toString() ?: ""
        val practice = vocab?.let { ankiProgress.noteUsed(it.weak, ja, wordsJson) } ?: ""
        val e = Entry(now, if (silent) "away" else if (note.isNotEmpty()) "sign" else "narrate",
            ja, o.str("reading"), o.str("english"), note, "", r.model, photo, wordsJson, practice, o.str("seen").take(400))
        // (a photo from the card is in History already, as long as you didn't delete it meanwhile)
        if (silent && kept.isNotEmpty()) { if (!store.fillInAway(e)) return } else store.add(e)
        saveCard(o.optJSONObject("card"), photo)
        if (silent) return
        AppState.last.value = e
        if (!pressed && quietNow()) return
        lastSaidAt = time

        val online = !o.optBoolean("offline")
        // English first, Japanese first, or Japanese only (Settings); the note is a tip about a sign or menu
        val says = ArrayList<Say>()
        when (s.englishMode) {
            1 -> { says.add(Say(e.en, true)); says.add(Say(ja, false)); says.add(Say(note, true)) }
            2 -> { says.add(Say(ja, false)); says.add(Say(e.en, true)); says.add(Say(note, true)) }
            else -> says.add(Say(ja, false))
        }
        status("Speaking…")
        speech.speak(says.filter { it.text.isNotBlank() }, online)
    }

    /** Assistant mode: one plain answer about what's in view, spoken. No Japanese, no flashcards. */
    private suspend fun describeAssistant(jpeg: ByteArray, pressed: Boolean, silent: Boolean, time: Long,
                                          full: ByteArray, kept: String, recent: List<Entry>) {
        val (sys, user) = Prompts.assistant(s, recent, store.memories(), pressed)
        val (o, r) = ask(sys, listOf(Part.Image(jpeg), Part.Text(user)), offlinePhoto = jpeg)
        if (o == null) {
            if (pressed) { beep(Protocol.BEEP_ERROR); AppState.log("Couldn't describe: ${r.error}") }
            else if (silent && kept.isNotEmpty()) AppState.log("No sentence for a photo from the card; the photo is in History")
            return
        }
        val say = o.str("say").trim()
        if (say.isEmpty()) return
        if (!pressed && !silent && !o.optBoolean("changed", true)) {
            AppState.log("Nothing new in view, staying quiet")
            return
        }
        val photo = kept.ifEmpty { if (s.savePhotos) store.savePhoto(full, time) else "" }
        val e = Entry(time, if (silent) "away" else "assistant", "", "", say, "", "", r.model, photo, seen = o.str("seen").take(400))
        if (silent && kept.isNotEmpty()) { store.fillInAway(e); return }
        store.add(e)
        if (silent) return
        AppState.last.value = e
        if (!pressed && quietNow()) return
        status("Speaking…")
        speech.speak(listOf(Say(say, true)), !o.optBoolean("offline"))
    }

    private fun saveCard(card: JSONObject?, photo: String) {
        if (assistantMode || !(s.extras && s.flashcards)) return
        Card.fromAi(card, photo)?.let { if (store.addCard(it)) AppState.log("New flashcard: ${it.word}") }
    }

    // ------------------------------------------------------------ quiz
    private suspend fun quizFromPhoto(jpeg: ByteArray, pressed: Boolean, full: ByteArray = jpeg, kept: String = "") {
        if (quizQuestion.isNotEmpty() && !pressed) return       // still waiting for an answer
        status("Making a quiz question…")
        val (sys, user) = Prompts.quiz(s, store.recentForAi(5))
        val r = gemini.generate(sys, listOf(Part.Image(jpeg), Part.Text(user)))
        val o = if (r.ok) Gemini.parseJson(r.text) else null
        if (o == null) { beep(Protocol.BEEP_ERROR); AppState.log(r.error); return }
        quizQuestion = o.str("question")
        quizAnswer = o.str("answer") + " (" + o.str("answer_reading") + ", " + o.str("answer_english") + ")"
        quizSay = listOf(Say(o.str("answer"), false), Say(o.str("answer_english"), true))
        quizCard = o.optJSONObject("card")
        quizPhoto = kept.ifEmpty { if (s.savePhotos) store.savePhoto(full, System.currentTimeMillis()) else "" }
        AppState.quizQuestion.value = quizQuestion + "  (" + o.str("question_english") + ")"
        val says = ArrayList<Say>()
        val hint = o.str("hint")
        if (hint.isNotBlank()) says.add(Say("Look at $hint.", true))
        says.add(Say(quizQuestion, false))
        status("Asking…")
        speech.speak(says)
        beep(Protocol.BEEP_QUIZ)
    }

    private fun clearQuiz() {
        quizQuestion = ""; quizAnswer = ""; quizSay = emptyList(); quizCard = null
        AppState.quizQuestion.value = ""
    }

    // ------------------------------------------------------------ button presses
    /** Two presses: repeat the last sentence (or give the quiz answer). */
    suspend fun onDoublePress() {
        if (quizQuestion.isNotEmpty() && !assistantMode) {
            busy.withLock {
                speech.speak(listOf(Say("The answer is", true)) + quizSay)
                saveCard(quizCard, quizPhoto)
                clearQuiz()
            }
            return
        }
        speech.repeat()
    }

    // ------------------------------------------------------------ voice
    /**
     * Something said to the clip. [wake]: after "Hi ESP". Asking is always assistant-style (commands, or one
     * plain answer). Only practice started from Learn (or an open quiz question) takes Talk and 3 presses
     * instead; "Hi ESP" never goes to practice.
     */
    suspend fun onVoice(data: ByteArray, rate: Int, codec: Int, wake: Boolean = false) {
        if (data.size < rate / 4) { AppState.log("Recording too short"); return }
        busy.withLock {
            try { handleVoice(data, rate, codec, wake) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                AppState.log("Voice failed: $e")
                speech.speak(listOf(Say("That didn't work. Nothing was added or changed.", true)), online = false)
            } finally {
                status("")
                // Every way out sets the next step; if something failed unexpectedly, don't show "Understanding…" forever
                if (AppState.talkStep.value == "understanding") AppState.talkStepTo("Something went wrong. Try again.")
            }
        }
    }

    /** A spoken command: carried out at once, confirmed with the clip's beep and shown in the Talk box. */
    private suspend fun command(intent: String, heard: String): Boolean {
        if (intent == "video_start" || intent == "video_stop") {
            AppState.log("Voice command: $intent")
            val done = video(intent == "video_start")      // (the clip makes the sound itself, for what really happened)
            AppState.talkAdd(heard, done)
            if (!AppState.clipHasSpeaker.value) speech.speak(listOf(Say(done, true)), online = false)
            return true
        }
        val (done, beepKind) = when (intent) {
            "pause" -> "Capturing paused" to Protocol.BEEP_PAUSED
            "resume" -> "Capturing on" to Protocol.BEEP_READY
            "look" -> "Looking now" to 0
            else -> return false
        }
        AppState.log("Voice command: $intent")
        onCommand(intent)
        if (beepKind != 0) beep(beepKind)
        AppState.talkAdd(heard, done)
        // Without a speaker the clip can't beep: say it, so you know it was heard
        if (!AppState.clipHasSpeaker.value && intent != "look") speech.speak(listOf(Say(done, true)), online = false)
        return true
    }

    /** Starts or stops a recording and waits for what the clip says about it: "started" is only said when it has. */
    private suspend fun video(start: Boolean): String {
        if (ble()?.ready != true) return "The clip isn't connected"
        val was = AppState.clipVideo.value.startsWith("rec")
        if (start && was) return "It's already recording video"
        val before = AppState.clipVideoSaid.value.first
        onCommand(if (start) "video_start" else "video_stop")
        val said = kotlinx.coroutines.withTimeoutOrNull(if (start || was) 10_000L else 2_000L) {
            AppState.clipVideoSaid.first { it.first != before && it.second != (if (start) 0 else 1) }.second
        }
        return videoReply(start, was, said, AppState.clipVideo.value.startsWith("rec"))
    }

    private suspend fun handleVoice(data: ByteArray, rate: Int, codec: Int, wake: Boolean) {
        status("Listening…")
        AppState.talkStepTo("understanding")
        val pcm = if (codec == Protocol.CODEC_MULAW) Codec.decodeMuLaw(data, rate) else Codec.fromRaw(data, rate)
        val wav = Codec.toWav(pcm)
        val view = inView()
        val waiting = AppState.pending.value != null        // answering "Add it?" comes before anything else
        val practice = if (wake || assistantMode || waiting) "" else practiceOpen()
        if (practice == "conversation") { conversationTurn(Part.Audio(wav), opening = false); return }
        val learner = practice == "pronunciation" || (!wake && !waiting && !assistantMode && s.extras && quizQuestion.isNotEmpty())
        if (!learner) { assistant.turn(Part.Audio(wav), view, null, japanese = !assistantMode); return }
        if (practice == "pronunciation") AppState.practiceAt = System.currentTimeMillis()
        val (sys, user) = Prompts.voice(s, store.recentForAi(5), store.memories(), quizQuestion, quizAnswer, view != null,
            pronounce = if (practice == "pronunciation") pronounceTarget else null)
        val parts = ArrayList<Part>()
        parts.add(Part.Audio(wav))
        if (view != null) parts.add(Part.Image(view))
        parts.add(Part.Text(user))
        val r = gemini.generate(sys, parts, json = true, search = s.search, temperature = 0.5)
        val o = if (r.ok) Gemini.parseJson(r.text) else null
        if (o == null) {
            beep(Protocol.BEEP_ERROR)
            AppState.log(if (r.noConnection) "Voice needs internet" else "Voice: ${r.error}")
            AppState.talkStepTo(if (r.noConnection) "Talking needs internet." else "Couldn't get an answer: ${r.error}")
            return
        }
        val intent = o.str("intent")
        val heard = o.str("heard")
        AppState.log("Heard: \"${AppLog.hide(heard)}\" → $intent")
        // Not for practice after all (a timer, the calendar, where something is): the assistant takes it, and says what it did
        if (assistant.setIfClear(heard)) return
        if (intent == "assistant") { assistant.turn(Part.Audio(wav), view, null, japanese = true); return }
        if (command(intent, heard)) return

        if (intent == "repeat") { AppState.talkAdd(heard, "(saying the last sentence again, slowly)"); speech.repeatSlowly(); return }

        val remember = o.str("remember").trim()
        if (remember.isNotEmpty()) {
            store.addMemory(remember)
            AppState.log("Remembered: ${AppLog.hide(remember)}")
        }
        val now = System.currentTimeMillis()
        val ja = o.str("say_ja").trim()
        val en = o.str("say_en").trim()
        val e = Entry(now, "voice", ja, o.str("reading"), o.str("meaning"),
            en + (if (!o.isNull("score")) "  (score ${o.optInt("score")})" else ""), heard, r.model)
        store.add(e)
        AppState.last.value = e
        val photo = if (view != null && s.savePhotos) store.savePhoto(view, now) else ""
        saveCard(o.optJSONObject("card"), photo)
        if (intent == "quiz_answer") clearQuiz()
        AppState.talkAdd(heard, ja.ifEmpty { en.ifEmpty { if (remember.isNotEmpty()) "OK, I'll remember that." else "" } },
            if (ja.isNotEmpty()) en else "")

        val says = ArrayList<Say>()
        if (en.isNotEmpty()) says.add(Say(en, true))
        if (ja.isNotEmpty()) says.add(Say(ja, false))
        if (says.isEmpty() && remember.isNotEmpty()) says.add(Say("OK, I'll remember that.", true))
        status("Speaking…")
        speech.speak(says)
    }

    // ------------------------------------------------------------ learning screen
    // ------------------------------------------------------------ practice (started from Learn only)
    /** The open practice ("conversation", "pronunciation" or ""), ending it if it's been left alone for 10 minutes. */
    fun practiceOpen(): String {
        val p = AppState.practice.value
        if (p.isNotEmpty() && System.currentTimeMillis() - AppState.practiceAt > AppState.PRACTICE_KEEP_MS) {
            AppState.log("Practice ended (10 minutes without talking)")
            endPractice()
            return ""
        }
        return p
    }

    fun endPractice() {
        AppState.practice.value = ""
        AppState.conversation.value = emptyList()
    }

    /** The sentence pronunciation practice is about. */
    private var pronounceTarget = ""

    private fun openPractice(kind: String) {
        AppState.practiceAt = System.currentTimeMillis()
        AppState.practice.value = kind
    }

    /** Starts a new conversation: the partner asks the first question (about what you see, if a photo is fresh). */
    suspend fun startConversation(): String = busy.withLock {
        AppState.conversation.value = emptyList()
        openPractice("conversation")
        try { conversationTurn(null, opening = true) } finally { status("") }
        if (AppState.conversation.value.isEmpty()) { endPractice(); "Couldn't start the conversation (the activity log says why)." }
        else ""
    }

    /** A typed reply, for when you can't speak out loud. */
    suspend fun conversationTyped(text: String) = busy.withLock {
        if (practiceOpen() != "conversation") { AppState.log("The conversation had ended; start a new one in Learn"); return@withLock }
        try { conversationTurn(Part.Text("They typed: " + text), opening = false, typed = text) } finally { status("") }
    }


    /**
     * Pronunciation practice: says the last sentence slowly; then Talk or 3 presses and saying it back gets a
     * score and a tip. Returns what to show, or why it can't start.
     */
    suspend fun startPronunciation(): String {
        val recent = store.recent(30)
        val last = (recent.lastOrNull { it.ja.isNotBlank() && (it.kind == "narrate" || it.kind == "sign") }
            ?: recent.lastOrNull { it.ja.isNotBlank() })
            ?: return "There's no Japanese sentence yet to practise. Capture for a moment first."
        pronounceTarget = last.ja
        AppState.conversation.value = emptyList()
        openPractice("pronunciation")
        busy.withLock { status("Speaking…"); try { speech.speak(listOf(Say(last.ja, false))) } finally { status("") } }
        return "Say it back: ${last.ja}"
    }

    private suspend fun conversationTurn(input: Part?, opening: Boolean, typed: String = "") {
        AppState.practiceAt = System.currentTimeMillis()
        status("Thinking of a reply…")
        val view = inView()
        val history = AppState.conversation.value
        val vocab = if (s.useAnkiProgress) ankiProgress.forPrompt() else null
        val (sys, user) = Prompts.conversation(s, history, view != null, opening || history.isEmpty() && input == null, vocab)
        val parts = ArrayList<Part>()
        if (input != null) parts.add(input)
        if (view != null && (opening || history.size < 2)) parts.add(Part.Image(view))
        parts.add(Part.Text(user))
        val r = gemini.generate(sys, parts, temperature = 0.8)
        val o = if (r.ok) Gemini.parseJson(r.text) else null
        if (o == null) {
            beep(Protocol.BEEP_ERROR); AppState.log("Conversation: ${r.error}")
            if (input is Part.Audio) AppState.talkStepTo("Couldn't get an answer: ${r.error}")
            return
        }
        val heard = typed.ifBlank { o.str("heard") }
        if (input != null && assistant.setIfClear(heard)) return
        val reply = o.str("reply")
        val lines = ArrayList(history)
        if (heard.isNotBlank()) lines.add("You" to heard)
        val better = o.str("better")
        if (better.isNotBlank()) lines.add("Better" to better)
        lines.add("Partner" to reply + "  (" + o.str("reply_english") + ")")
        AppState.conversation.value = lines
        if (input is Part.Audio) AppState.talkAdd(heard, reply, o.str("reply_english"))
        val now = System.currentTimeMillis()
        store.add(Entry(now, "conversation", reply, o.str("reply_reading"), o.str("reply_english"),
            listOf(o.str("correction"), better).filter { it.isNotBlank() }.joinToString(" → "), heard, r.model))
        val says = ArrayList<Say>()
        if (o.str("correction").isNotBlank()) says.add(Say(o.str("correction"), true))
        if (better.isNotBlank()) says.add(Say(better, false))
        when (s.englishMode) {
            1 -> { says.add(Say(o.str("reply_english"), true)); says.add(Say(reply, false)) }
            2 -> { says.add(Say(reply, false)); says.add(Say(o.str("reply_english"), true)) }
            else -> says.add(Say(reply, false))
        }
        status("Speaking…")
        speech.speak(says.filter { it.text.isNotBlank() })
        if (o.optBoolean("end")) endPractice() else beep(Protocol.BEEP_QUIZ)
    }

    companion object {
        /** A photo can come a little sooner than "Speak at least every" says: it still counts as that one. */
        private const val QUIET_SLACK_MS = 10_000L

        /**
         * An automatic photo that shows nothing new ([changed] false) gets no sentence, unless it's time for one anyway
         * ("Speak at least every", [maxQuietSec], 0: never). [sinceSaid]: between that photo and the last one spoken about.
         */
        internal fun staysQuiet(changed: Boolean, maxQuietSec: Int, sinceSaid: Long): Boolean =
            !changed && (maxQuietSec <= 0 || sinceSaid < maxQuietSec * 1000L - QUIET_SLACK_MS)

        /** What to say after a recording was to start or stop. [said]: the clip's answer (Protocol.EV_VIDEO), null if none came. */
        internal fun videoReply(start: Boolean, was: Boolean, said: Int?, recording: Boolean): String = when {
            start && (said == 1 || said == null && recording) -> "Started recording video"
            start && said == 2 -> "The clip's card is full, so it isn't recording"
            start && said != null -> "The video couldn't start"
            start -> "The clip didn't answer, so it may not be recording"
            said == 2 -> "The video stopped: the clip's card is full"
            said == 4 -> "The video stopped: the clip's card had an error"
            said != null || was && !recording -> "Stopped recording video"
            !was -> "No video was being recorded"
            else -> "The clip hasn't stopped recording yet. Try again."
        }
    }

    /** Typed in the app instead of spoken: the same assistant. Things it adds are still confirmed out loud. */
    suspend fun askTyped(question: String): String = busy.withLock {
        try { assistant.turn(null, null, question, japanese = !assistantMode) } finally { status("") }
    }
}
