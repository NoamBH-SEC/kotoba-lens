package com.kotobalens.media

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.view.KeyEvent
import com.kotobalens.AppState
import com.kotobalens.Settings

/**
 * Earbud controls: the Galaxy Buds 3 Pro's pinch gestures (and any headset's play/pause, next and previous
 * buttons) can trigger Kotoba Lens actions. Android sends these buttons to the app that played media last,
 * so while you're listening to music they go to your music app as usual.
 */
class BudsControl(private val ctx: Context, private val run: (String) -> Unit) {
    private val settings = Settings.get(ctx)
    private var session: MediaSession? = null

    companion object {
        /** Actions you can give a gesture, with the names shown in Settings. */
        val ACTIONS = listOf(
            "none" to "Nothing",
            "describe" to "Describe now",
            "repeat" to "Repeat",
            "repeat_slow" to "Repeat slowly",
            "talk" to "Talk (clip microphone)",
            "pause" to "Pause / resume",
            "mode" to "Switch sentences / assistant",
            "english" to "Change English order",
            "conversation" to "Start a conversation",
            "quiz" to "Quiz question / answer",
        )
        fun label(id: String) = ACTIONS.firstOrNull { it.first == id }?.second ?: "Nothing"
    }

    fun start() {
        if (session != null) return
        val s = MediaSession(ctx, "KotobaLens")
        s.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(intent: Intent): Boolean {
                @Suppress("DEPRECATION")
                val ev = intent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                if (ev.action != KeyEvent.ACTION_DOWN || ev.repeatCount > 0) return true
                val action = when (ev.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
                    KeyEvent.KEYCODE_HEADSETHOOK -> settings.budsPlayPause
                    KeyEvent.KEYCODE_MEDIA_NEXT -> settings.budsNext
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> settings.budsPrevious
                    else -> return false
                }
                AppState.log("Earbuds: ${label(action)}")
                if (action != "none") run(action)
                return true
            }
        })
        s.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(PlaybackState.STATE_PAUSED, 0, 1f).build())
        s.isActive = true
        session = s
        claim()
    }

    fun stop() {
        session?.release()
        session = null
    }

    /**
     * Plays a moment of silence as media, so Android sends the earbud buttons here
     * (it sends them to whichever app played media last). Called after each sentence, too.
     */
    fun claim() {
        if (session == null) return
        Thread {
            runCatching {
                val rate = 16000
                val t = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(rate / 5).setTransferMode(AudioTrack.MODE_STATIC).build()
                val silence = ShortArray(rate / 10)
                t.write(silence, 0, silence.size)
                t.play()
                Thread.sleep(150)
                t.stop(); t.release()
            }
        }.start()
    }
}
