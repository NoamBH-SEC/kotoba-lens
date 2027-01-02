package com.kotobalens.data

import android.content.SharedPreferences
import org.json.JSONObject

/**
 * The settings in a backup. Every setting is listed here with its kind, so a damaged or foreign file can't put a value
 * of the wrong kind in the settings (reading that would crash the app). SettingsBackupTest checks that none is missing.
 */
object SettingsBackup {
    internal val TEXTS = setOf("visionModels", "ttsModels", "modelLimits", "geminiVoiceFor", "mode", "voiceName", "budsPlayPause", "budsNext",
        "budsPrevious", "output", "theme", "offline", "privacyPlaces", "compressLevel", "ankiDeck", "ankiPicture", "ankiNoteType")
    internal val NUMBERS = setOf("dailyLimit", "dayEndHour", "level", "englishMode", "englishPauseMs", "dailyGoal", "checkSec", "minGapSec",
        "maxQuietSec", "threshold", "restMin", "restCheckMin", "awayMin", "videoQuality", "videoSegMin", "videoRes", "videoLight", "videoMains",
        "videoSteady", "wakeWord", "historyDays", "timelapseFps", "compressAfterDays", "calendarAlert")
    internal val DECIMALS = setOf("japaneseRate", "androidRate", "clipVolume")
    internal val SWITCHES = setOf("modelSwitching", "paceCalls", "polite", "summaries", "search", "extras", "howToSay", "readSigns", "flashcards",
        "showStreaks", "quiz", "useGeminiVoice", "budsControl", "autoMode", "camSleep", "burstPhotos", "sdQueue", "describeAway", "wifiPhotos",
        "videoDim", "videoDenoise", "videoColours", "videoSpeech", "flipVertical", "cameraFlip", "flipHorizontal", "videoDeleteAfter",
        "videoWifiOnly", "liveUpscale", "voiceCommands", "wakeBuzz", "neuralEndpoint", "clipWifi", "videoKeepAvi", "speakerFitted",
        "batteryFitted", "batteryWarning", "watchSync", "watchVibrate", "blurFaces", "savePhotos", "keepAllPhotos", "compressAuto",
        "timelapseClock", "useAnkiProgress", "keepScreenOn")

    /**
     * Never in a backup: secrets (a backup isn't encrypted), where updates come from (a file must not be able to change
     * that), and what belongs to this phone.
     */
    internal val LEFT_OUT = setOf("apiKey", "githubToken", "clipNetworks", "homeSsid", "homeWifiPass", "hotspotSsid", "hotspotPass", "lastClipSsid",
        "githubRepo", "deviceAddress", "capturing", "calendarId", "videosDownloaded", "videoDownloaded", "videoNetwork")

    /** The settings that were ever changed. */
    fun write(p: SharedPreferences): JSONObject {
        val o = JSONObject()
        for ((k, v) in p.all) when {
            k in TEXTS && v is String || k in NUMBERS && v is Int || k in SWITCHES && v is Boolean -> o.put(k, v)
            k in DECIMALS && v is Float -> o.put(k, v.toDouble())
        }
        return o
    }

    /**
     * Puts the settings of a backup in [to]; the ones it doesn't have stay as they are. Privacy is never loosened:
     * private places you have here stay, and Blur faces is never switched off. Returns how many were set.
     */
    fun read(o: JSONObject, now: SharedPreferences, to: SharedPreferences.Editor): Int {
        var n = 0
        for (k in o.keys()) {
            val v = o.opt(k)
            when {
                k == "privacyPlaces" && hasPlaces(now.getString(k, "") ?: "") -> continue
                k == "blurFaces" && v == false -> continue
                k in TEXTS && v is String -> to.putString(k, v)
                k in SWITCHES && v is Boolean -> to.putBoolean(k, v)
                k in NUMBERS && v is Number && v.toDouble() == v.toInt().toDouble() -> to.putInt(k, v.toInt())
                k in DECIMALS && v is Number && v.toDouble().isFinite() -> to.putFloat(k, v.toFloat())
                else -> continue
            }
            n++
        }
        return n
    }

    private fun hasPlaces(json: String) = runCatching { org.json.JSONArray(json).length() > 0 }.getOrDefault(false)
}
