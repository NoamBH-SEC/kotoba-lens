package com.kotobalens.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.kotobalens.AppState
import com.kotobalens.Settings
import com.kotobalens.ai.Gemini
import com.kotobalens.ble.BleClient
import com.kotobalens.ble.Protocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale

/** Something to say out loud. [lang]: its language ("es"), if it's neither English nor Japanese; those have [english]. */
class Say(val text: String, val english: Boolean, val lang: String = "") {
    companion object {
        /** An answer in whatever language it was asked in: [code] as the AI gave it, "" or nonsense for English. */
        fun answer(text: String, code: String): Say {
            val lang = Locale.forLanguageTag(code.trim().replace('_', '-')).language
            return Say(text, lang != "ja", if (lang == "en" || lang == "ja") "" else lang)
        }
    }
}

/**
 * Turns text into speech and plays it.
 * Voice: Gemini's natural voices first; if those are used up or there is no internet,
 * the phone's own Android voice (Samsung or Google text-to-speech).
 * Where it plays: the phone (its speaker, or your earbuds when they're connected) or the clip's speaker.
 */
class Speech(private val ctx: Context, private val gemini: Gemini, private val ble: () -> BleClient?) {
    private val settings = Settings.get(ctx)
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val playLock = Mutex()
    private val ttsLock = Mutex()
    private var tts: TextToSpeech? = null
    @Volatile private var ttsOk = false
    @Volatile private var track: AudioTrack? = null
    /**
     * Goes up on every [stop]. Speech remembers the number from when it was asked for and plays only while it's
     * unchanged, so a stop (Pause, Talk, "Hi ESP") also silences speech that is still being made or is waiting
     * for its turn, not only what is already playing.
     */
    private val stops = java.util.concurrent.atomic.AtomicInteger(0)

    /** Runs after each piece of speech (used to keep the earbud buttons pointed at this app). */
    var afterSpeaking: () -> Unit = {}

    /** The last thing said, kept so "repeat" is instant and free. */
    var lastAudio: Pcm? = null
        private set
    private var lastSays: List<Say> = emptyList()
    private var lastSpeeds = 0f to 0f
    private fun speeds() = settings.androidRate to settings.japaneseRate

    // ------------------------------------------------------------ the phone's own voice
    private suspend fun androidTts(): TextToSpeech? {
        tts?.let { if (ttsOk) return it }
        val ready = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main) {
            tts?.shutdown()
            tts = TextToSpeech(ctx) { status -> ready.complete(status == TextToSpeech.SUCCESS) }
        }
        ttsOk = withTimeoutOrNull(8000) { ready.await() } == true
        return if (ttsOk) tts else null
    }

    /** Tried twice, the second time with the voice started afresh: Android can end or update it while the app runs. */
    private suspend fun synthAndroid(s: Say, slow: Boolean = false): Pcm? = ttsLock.withLock { synthOnce(s, slow) ?: run { ttsOk = false; synthOnce(s, slow) } }

    private suspend fun synthOnce(s: Say, slow: Boolean): Pcm? {
        val t = androidTts() ?: return null
        // (a language this phone has no voice for: the English one, as before)
        if (s.lang.isEmpty() || t.setLanguage(Locale.forLanguageTag(s.lang)) < TextToSpeech.LANG_AVAILABLE)
            t.language = if (s.english) Locale.US else Locale.JAPAN
        t.setSpeechRate((if (s.english) settings.androidRate else settings.japaneseRate) * (if (slow) 0.75f else 1f))
        t.setPitch(1.0f)
        val file = File(ctx.cacheDir, "tts-${System.identityHashCode(this)}.wav")    // (its own: a reminder may be speaking too)
        file.delete()
        val done = CompletableDeferred<Boolean>()
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { done.complete(true) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { done.complete(false) }
            override fun onError(utteranceId: String?, errorCode: Int) { done.complete(false) }
        })
        if (t.synthesizeToFile(s.text, Bundle(), file, "u" + System.nanoTime()) != TextToSpeech.SUCCESS) return null
        if (withTimeoutOrNull(20000) { done.await() } != true) return null
        return try { Codec.fromWav(file.readBytes()) } finally { file.delete() }
    }

    /**
     * One piece of speech: Gemini's voice first (kept on the phone, so playing it again sounds exactly the
     * same and uses no free calls), then the phone's own voice. The phone's voice sounds different (often
     * higher and quicker), so the log says when it stands in.
     */
    suspend fun synth(s: Say, online: Boolean = true, style: String = Gemini.STYLE_NORMAL, played: Boolean = false): Pcm? {
        if (s.text.isBlank()) return null
        val key = cacheFile(s.text, style)
        val slow = style == Gemini.STYLE_SLOW
        if (settings.useGeminiVoice) cached(key)?.let { return atSpeed(it, s, slow) }
        val t0 = System.currentTimeMillis()
        // Gemini's voice has about 10 free a day per model: by default it's kept for speech you play yourself
        // (▶, repeat); automatic sentences use the phone's voice. A sentence played once in Gemini's voice is kept.
        val gem = online && (played || settings.geminiVoiceFor == "all")
        if (gem) gemini.tts(s.text, style)?.let { p ->
            save(key, p)
            AppState.log("Voice: Gemini (${p.rate} Hz, %.1f s of speech, made in %.1f s)".format(p.seconds,
                (System.currentTimeMillis() - t0) / 1000.0))
            return atSpeed(p, s, slow)
        }
        if (gem && settings.useGeminiVoice && settings.apiKey.isNotBlank() &&
            System.currentTimeMillis() - lastFallbackNote > 3_600_000L) {
            lastFallbackNote = System.currentTimeMillis()
            AppState.log("Gemini's voice isn't available right now (free limit or no connection): using the phone's voice")
        }
        val p = synthAndroid(s, slow)
        AppState.log(if (p != null) "Voice: the phone's own voice (${p.rate} Hz)" else "Voice: no voice could be made")
        return p
    }

    /**
     * Gemini's voice takes no speed, so its Japanese is stretched to yours. It speaks at about our usual 0.9 by itself
     * and is kept as it was made, so changing the speed uses no new request. "Slowly" is never made faster than that.
     */
    private fun atSpeed(p: Pcm, s: Say, slow: Boolean): Pcm {
        if (s.english) return p
        val f = settings.japaneseRate / 0.9f
        return Codec.stretch(p, if (slow) minOf(f, 1f) else f)
    }

    // ------------------------------------------------------------ Gemini voice kept on the phone
    private var lastFallbackNote = 0L
    private val VOICE_CACHE_BYTES = 60_000_000L
    private val voiceDir by lazy { File(ctx.filesDir, "voice").apply { mkdirs() } }

    private fun cacheFile(text: String, style: String): File {
        val h = java.security.MessageDigest.getInstance("SHA-1")
            .digest((settings.voiceName + "|" + style + "|" + text).toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(voiceDir, "$h.wav")
    }

    private fun cached(f: File): Pcm? = if (!f.exists()) null else runCatching {
        f.setLastModified(System.currentTimeMillis())        // recently played ones are kept longest
        Codec.fromWav(f.readBytes())
    }.getOrNull()

    private fun save(f: File, p: Pcm) {
        runCatching {
            com.kotobalens.data.TextFiles.writeAtomically(f, Codec.toWav(p))   // never a half-written sentence
            // At most 60 MB (several hundred sentences); the least recently played go first
            com.kotobalens.data.CacheDir.prune(voiceDir, VOICE_CACHE_BYTES, keep = f)
        }
    }

    // ------------------------------------------------------------ where to play
    private fun earbudsConnected(): Boolean =
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }

    private fun useClipSpeaker(): Boolean {
        val b = ble() ?: return false
        if (!b.ready || !AppState.clipHasSpeaker.value) return false
        return when (settings.output) {
            "clip" -> true
            "auto" -> !earbudsConnected()
            else -> false
        }
    }

    // ------------------------------------------------------------ playing
    /**
     * Prepares every part first (so the pauses are even), then plays them as one. True if it played to the end.
     * [alert]: a timer or reminder, which may use the alarm volume when the media volume is off.
     */
    suspend fun speak(says: List<Say>, online: Boolean = true, played: Boolean = false, alert: Boolean = false): Boolean {
        val since = stops.get()
        val parts = ArrayList<Pcm>()
        for ((i, s) in says.withIndex()) {
            val p = synth(s, online, played = played) ?: continue
            if (parts.isNotEmpty() && i > 0) parts.add(Codec.silence(p.rate, settings.englishPauseMs))
            parts.add(p)
        }
        if (parts.isEmpty()) { AppState.log("No voice available"); return false }
        val all = Codec.concat(parts)
        lastAudio = all
        lastSays = says
        lastSpeeds = speeds()
        return play(all, since, alert)
    }

    /** Plays the last speech again (free: it is kept from last time). */
    suspend fun repeat() {
        val since = stops.get()
        // (the speed was changed since: made again, with a voice that costs nothing)
        if (lastAudio != null && lastSpeeds != speeds()) { speak(lastSays, online = false); return }
        lastAudio?.let { play(it, since) }
    }

    /** Says the last Japanese again, slowly and clearly (makes a new voice request). */
    suspend fun repeatSlowly() {
        val since = stops.get()
        val ja = lastSays.lastOrNull { !it.english } ?: return
        val p = synth(ja, true, Gemini.STYLE_SLOW, played = true) ?: synth(ja, false) ?: return
        play(p, since)
    }

    /** [since]: the value of [stops] when this speech was asked for; it's dropped if there was a stop since. */
    private suspend fun play(p: Pcm, since: Int, alert: Boolean = false): Boolean = playLock.withLock {
        if (stops.get() != since) return@withLock false
        if (useClipSpeaker()) {
            val b = ble() ?: return@withLock false
            val pcm16k = Codec.resample(p, 16000)
            val ok = b.sendSpeaker(Codec.encodeMuLaw(pcm16k), 16000)
            if (ok) {
                // Wait while it plays, so speech doesn't overlap. A stop is passed on to the clip (firmware before
                // 2.0.160 doesn't know it, and plays on to the end)
                var left = (pcm16k.seconds * 1000).toLong() + 300
                try {
                    while (left > 0 && stops.get() == since) { delay(minOf(left, 50)); left -= 50 }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    withContext(kotlinx.coroutines.NonCancellable) { b.command(Protocol.CMD_SPK_STOP) }
                    throw e
                }
                if (left > 0) { b.command(Protocol.CMD_SPK_STOP); return@withLock false }
                return@withLock true
            }
            AppState.log("Clip speaker didn't answer, playing on the phone instead")
        }
        playOnPhone(p, since, alert)
    }

    /** The media volume is off, but the phone isn't on silent or vibrate: a reminder speaks at the alarm volume, like a clock would. */
    private fun asAlarm() = am.getStreamVolume(AudioManager.STREAM_MUSIC) == 0 && am.ringerMode == AudioManager.RINGER_MODE_NORMAL

    private suspend fun playOnPhone(p: Pcm, since: Int, alert: Boolean): Boolean = withContext(Dispatchers.IO) {
        // Same kind of sound as navigation directions: goes to your earbuds when connected,
        // and turns music down while it talks.
        val attrs = AudioAttributes.Builder()
            .setUsage(if (alert && asAlarm()) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        // If another app takes the sound for good or for a while (a phone call, a voice message), this
        // speech stops instead of talking over it
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop()
            }
            .build()
        if (am.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            AppState.log("Speech not played: another app is using the sound (a call?)")
            afterSpeaking()
            return@withContext false
        }
        var played = false
        var t: AudioTrack? = null
        try {
            val fmt = AudioFormat.Builder().setSampleRate(p.rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            val minBuf = AudioTrack.getMinBufferSize(p.rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            t = AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(fmt)
                .setBufferSizeInBytes(maxOf(minBuf, p.rate)).setTransferMode(AudioTrack.MODE_STREAM).build()
            track = t
            // a little silence first so Bluetooth earbuds wake up before the first word
            val lead = ShortArray(p.rate / 5)
            t.play()
            t.write(lead, 0, lead.size)
            var off = 0
            while (off < p.samples.size && stops.get() == since && isActive) {
                val n = minOf(4096, p.samples.size - off)
                val w = t.write(p.samples, off, n)
                if (w <= 0) break
                off += w
            }
            val total = lead.size + off
            var waited = 0
            while (stops.get() == since && t.playbackHeadPosition < total && waited < 60000) { delay(20); waited += 20 }
            played = off >= p.samples.size && stops.get() == since
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            AppState.log("Playback failed: ${e.message}")
        } finally {
            track = null
            t?.let { runCatching { it.stop() }; runCatching { it.release() } }
            am.abandonAudioFocusRequest(focus)
            afterSpeaking()
        }
        played
    }

    fun stop() {
        stops.incrementAndGet()
        // (the track may be released by the playing thread at the same moment: that is harmless here)
        track?.let { runCatching { it.pause(); it.flush() } }
    }

    // ------------------------------------------------------------ play buttons in the app
    /** What an app play button is playing right now (its id), or null. */
    val nowPlaying = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** True while that speech is still being made (before any sound). */
    val preparing = kotlinx.coroutines.flow.MutableStateFlow(false)
    private var buttonJob: kotlinx.coroutines.Job? = null

    /**
     * A play button: the first press plays, a press while it plays stops it, and the next press starts
     * from the beginning again. Pressing quickly never queues the same speech up several times.
     */
    fun toggle(scope: kotlinx.coroutines.CoroutineScope, id: String, says: List<Say>) {
        val wasThis = nowPlaying.value == id
        buttonJob?.cancel()
        stop()
        nowPlaying.value = null
        preparing.value = false
        if (wasThis) return
        nowPlaying.value = id
        preparing.value = true
        val since = stops.get()
        buttonJob = scope.launch {
            try {
                val parts = ArrayList<Pcm>()
                for ((i, s) in says.withIndex()) {
                    val p = synth(s, played = true) ?: continue
                    if (parts.isNotEmpty() && i > 0) parts.add(Codec.silence(p.rate, settings.englishPauseMs))
                    parts.add(p)
                }
                preparing.value = false
                if (parts.isEmpty()) { AppState.log("No voice available"); return@launch }
                play(Codec.concat(parts), since)
            } finally {
                if (nowPlaying.value == id) { nowPlaying.value = null; preparing.value = false }
            }
        }
    }

    /**
     * A word tapped in a sentence's breakdown: said once in the phone's own voice (never Gemini's, so it uses
     * none of the free allowance). Tapping it again while it's still being said does nothing, so quick taps
     * never overlap or queue up; tapping another word stops this one and says that one.
     */
    fun sayWord(scope: kotlinx.coroutines.CoroutineScope, id: String, text: String) {
        if (text.isBlank() || nowPlaying.value == id) return
        buttonJob?.cancel()
        stop()
        nowPlaying.value = id
        preparing.value = true
        val since = stops.get()
        buttonJob = scope.launch {
            try {
                val p = synthAndroid(Say(text, false))
                preparing.value = false
                if (p == null) { AppState.log("Voice: the phone's voice couldn't say \"${com.kotobalens.AppLog.hide(text)}\""); return@launch }
                play(p, since)
            } finally {
                if (nowPlaying.value == id) { nowPlaying.value = null; preparing.value = false }
            }
        }
    }

    /** True if the volume this speech plays at is turned all the way down (the clip's speaker has its own). */
    fun volumeOff(alert: Boolean = false): Boolean = !useClipSpeaker() &&
        am.getStreamVolume(if (alert && asAlarm()) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC) == 0

    /** Saves speech to a WAV file (for Anki cards). */
    /** [phoneOnly]: the phone's own voice (flashcard audio), so it uses none of the Gemini voice allowance. */
    suspend fun toWavFile(text: String, file: File, phoneOnly: Boolean = false): Boolean {
        val p = (if (phoneOnly) synthAndroid(Say(text, false)) else synth(Say(text, false))) ?: return false
        com.kotobalens.data.TextFiles.writeAtomically(file, Codec.toWav(p))
        return true
    }

    fun shutdown() {
        stop()
        tts?.shutdown()
        tts = null
        ttsOk = false
    }
}
