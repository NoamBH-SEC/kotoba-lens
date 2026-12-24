package com.kotobalens.ai

import android.content.Context
import android.util.Base64
import com.kotobalens.AppState
import com.kotobalens.Settings
import com.kotobalens.audio.Codec
import com.kotobalens.audio.Pcm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.ZoneId

sealed class Part {
    class Text(val text: String) : Part()
    class Image(val jpeg: ByteArray) : Part()
    class Audio(val data: ByteArray, val mime: String = "audio/wav") : Part()
}

class AiResult(val ok: Boolean, val text: String, val model: String, val error: String = "", val noConnection: Boolean = false)

/**
 * Talks to Google's Gemini API on the free tier.
 * Tries the models in order; when one's free allowance is used up it moves to the next,
 * and goes back to the first after midnight Pacific time (when Google resets them).
 */
class Gemini(ctx: Context) {
    private val settings = Settings.get(ctx)
    private val quota = ctx.getSharedPreferences("quota", Context.MODE_PRIVATE)

    // Settings a model may reject (Gemma accepts fewer than Gemini). Remembered per model.
    // Calls run at the same time (a sentence, a voice, a question), so this state is shared between threads:
    // concurrent collections, and the per-model option bits are only ever added to (merge with or).
    private val dropped = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val missing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val minuteBlock = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val noAudio: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()   // "Audio input modality is not enabled"
    /** Google Search was refused for now (it has its own, smaller free allowance): answer without it until then. */
    @Volatile private var searchOffUntil = 0L
    /** The daily call counters are read, increased and written back: one call at a time. */
    private val quotaLock = Any()

    companion object {
        private const val TIMED_OUT = -2
        const val OPT_RES = 1
        const val OPT_THINK = 2
        const val OPT_JSON = 4
        const val OPT_SYSTEM = 8
        const val OPT_SEARCH = 16
        const val STYLE_NORMAL = "calm, clear and natural, slightly slow"
        const val STYLE_SLOW = "very slowly and clearly, like a teacher, with small pauses between words"
        private const val BASE = "https://generativelanguage.googleapis.com/v1beta/models/"

        fun pacificDay(): String = LocalDate.now(ZoneId.of("America/Los_Angeles")).toString()

        /** Finds the first {...} in the text and reads it, or returns null. */
        fun parseJson(text: String): JSONObject? {
            val a = text.indexOf('{')
            val b = text.lastIndexOf('}')
            if (a < 0 || b <= a) return null
            return runCatching { JSONObject(text.substring(a, b + 1)) }.getOrNull()
        }

        /**
         * Whether an answer counts against the free allowance: the request has to have reached Google (not "no
         * connection") and not been turned away for being over a limit. Counting those made the usage bars, the
         * pacing and the limits the app learns wrong after a while offline or a busy minute.
         */
        fun countsAsCall(httpCode: Int): Boolean = httpCode > 0 && httpCode != 429

        /** True if the answer stopped because it reached the length limit (so its JSON is cut off). */
        fun cutOff(body: String): Boolean = runCatching {
            JSONObject(body).getJSONArray("candidates").getJSONObject(0).optString("finishReason") == "MAX_TOKENS"
        }.getOrDefault(false)

        /**
         * How long to wait for an answer. Short ones normally take 1 to 4 s; now and then one never comes, and every
         * later question waits behind it, so those are given up sooner. Looking things up takes longer.
         */
        fun patienceMs(sound: Boolean, search: Boolean, maxTokens: Int): Int =
            if (maxTokens > MAX_TOKENS) 60_000 else if (search) 30_000 else if (sound) 15_000 else 20_000

        const val MAX_TOKENS = 1500        // a sentence with its word list and card, or a spoken answer
        const val MAX_TOKENS_LONG = 6000   // the recap with its cards, the journal, a day's summary
    }

    // ---------------------------------------------------------------- allowance tracking
    private fun usedUpToday(model: String) = quota.getString("out_$model", "") == pacificDay()
    private fun markUsedUp(model: String) {
        quota.edit().putString("out_$model", pacificDay()).apply()
        AppState.log("$model: free allowance used up for today, moving to the next model")
        // Google's real number: it stopped after this many calls today, so that's the limit (when lower than
        // the one the app had). Keeps Settings' bars right even when Google changes its limits.
        val n = callsToday(model)
        if (settings.learnLimit(model, n)) AppState.log("$model: free limit looks like $n a day; the app now uses that")
    }
    private fun available(model: String): Boolean =
        model !in missing && !usedUpToday(model) && System.currentTimeMillis() > (minuteBlock[model] ?: 0L)

    fun callsToday(): Int = if (quota.getString("day", "") == pacificDay()) quota.getInt("calls", 0) else 0
    private val recentCalls = HashMap<String, ArrayDeque<Long>>()
    private fun countCall(model: String) {
        synchronized(recentCalls) {
            val q = recentCalls.getOrPut(model) { ArrayDeque() }
            val now = System.currentTimeMillis()
            q.addLast(now)
            while (q.isNotEmpty() && now - q.first() > 60_000) q.removeFirst()
        }
        synchronized(quotaLock) {
            val day = pacificDay()
            val n = if (quota.getString("day", "") == day) quota.getInt("calls", 0) else 0
            val m = callsToday(model)
            quota.edit().putString("day", day).putInt("calls", n + 1)
                .putString("day_$model", day).putInt("calls_$model", m + 1).apply()
        }
    }

    /** Calls made today (Pacific time) with one model. */
    fun callsToday(model: String): Int =
        if (quota.getString("day_$model", "") == pacificDay()) quota.getInt("calls_$model", 0) else 0

    /** Roughly how many free requests are left today across the sentence-writing models in use. */
    fun visionCallsLeft(): Int = settings.activeVisionModels().filter { it !in missing }.sumOf { m ->
        if (usedUpToday(m)) 0 else (settings.limitFor(m) - callsToday(m)).coerceAtLeast(0)
    }

    /** Milliseconds until the "make it last until" hour (local time), at least one hour. */
    private fun msUntilDayEnd(): Long {
        val now = java.time.LocalDateTime.now()
        var end = now.toLocalDate().atTime(settings.dayEndHour, 0)
        if (!end.isAfter(now)) end = end.plusDays(1)
        return java.time.Duration.between(now, end).toMillis().coerceAtLeast(3_600_000L)
    }

    /**
     * The smallest gap between automatic sentences that makes the free calls last until bedtime.
     * Button presses and questions are never held back. Keeps 10% spare for those.
     */
    fun pacedGapMs(): Long {
        if (!settings.paceCalls) return 0
        val left = (visionCallsLeft() * 0.9).toLong()
        if (left <= 0) return Long.MAX_VALUE
        return msUntilDayEnd() / left
    }

    /** One model's use, for the usage section in Settings. Counts are this app's own calls with your key. */
    class Usage(val model: String, val voice: Boolean, val used: Int, val limit: Int, val lastMinute: Int,
                val usedUp: Boolean, val busyMs: Long, val missing: Boolean, val noAudio: Boolean)

    fun usage(): List<Usage> {
        val now = System.currentTimeMillis()
        fun one(m: String, voice: Boolean): Usage {
            val minute = synchronized(recentCalls) { recentCalls[m]?.count { now - it <= 60_000 } ?: 0 }
            return Usage(m, voice, callsToday(m), settings.limitFor(m), minute, usedUpToday(m),
                ((minuteBlock[m] ?: 0L) - now).coerceAtLeast(0), m in missing, m in noAudio || m.startsWith("gemma"))
        }
        return settings.activeVisionModels().map { one(it, false) } +
            (if (settings.useGeminiVoice) settings.ttsModelList().map { one(it, true) } else emptyList())
    }

    /** When the free allowance starts again (midnight Pacific), in the phone's own time, e.g. "09:00". */
    fun resetsAtLocal(): String {
        val pac = ZoneId.of("America/Los_Angeles")
        val next = LocalDate.now(pac).plusDays(1).atStartOfDay(pac).withZoneSameInstant(ZoneId.systemDefault())
        return "%02d:%02d".format(next.hour, next.minute)
    }

    /** Text for the Settings screen. */
    fun quotaSummary(): String {
        val lines = ArrayList<String>()
        lines.add("${callsToday()} AI calls today (the count restarts at midnight Pacific time).")
        for (m in settings.activeVisionModels()) {
            val state = if (usedUpToday(m)) "used up" else "${callsToday(m)} of about ${settings.limitFor(m)}"
            lines.add("• $m: $state")
        }
        lines.add("About ${visionCallsLeft()} sentence calls left today.")
        if (settings.paceCalls) {
            val gap = pacedGapMs()
            lines.add(if (gap == Long.MAX_VALUE) "Automatic sentences are paused until the allowance resets."
            else "To last until ${settings.dayEndHour}:00, automatic sentences come at most every ${gap / 1000} s " +
                "(or your own setting, if longer).")
        }
        val voiceOut = settings.ttsModelList().filter { usedUpToday(it) }
        if (voiceOut.isNotEmpty()) lines.add("Voices used up: " + voiceOut.joinToString(", ") + " (the phone's voice is used).")
        return lines.joinToString("\n")
    }

    // ---------------------------------------------------------------- HTTP
    private class Http(val code: Int, val body: String)

    private suspend fun post(model: String, body: String, readMs: Int = 60_000): Http {
        val t0 = System.currentTimeMillis()
        val h = postInner(model, body, readMs)
        val secs = (System.currentTimeMillis() - t0) / 1000.0
        // Failures and slow answers go in the log (the reason Gemini gave, shortened)
        if (h.code != 200) AppState.log("AI: $model answered ${if (h.code < 0) "nothing (${h.body.take(80)})" else
            "HTTP ${h.code}: ${errorMessage(h).take(140)}"} after ${"%.1f".format(secs)} s")
        else if (secs > 10) AppState.log("AI: $model was slow: ${"%.1f".format(secs)} s")
        return h
    }

    private suspend fun postInner(model: String, body: String, readMs: Int): Http = withContext(Dispatchers.IO) {
        val c = URL("$BASE$model:generateContent").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 15000
            c.readTimeout = readMs
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setRequestProperty("x-goog-api-key", settings.apiKey)
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            Http(code, stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "")
        } catch (e: java.net.SocketTimeoutException) {
            Http(TIMED_OUT, e.message ?: "no answer in time")
        } catch (e: IOException) {
            Http(-1, e.message ?: "no connection")
        } finally {
            c.disconnect()
        }
    }

    private fun errorMessage(h: Http): String =
        runCatching { JSONObject(h.body).getJSONObject("error").optString("message") }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: h.body.take(200)

    private fun partJson(p: Part): JSONObject = when (p) {
        is Part.Text -> JSONObject().put("text", p.text)
        is Part.Image -> JSONObject().put("inline_data", JSONObject()
            .put("mime_type", "image/jpeg").put("data", Base64.encodeToString(p.jpeg, Base64.NO_WRAP)))
        is Part.Audio -> JSONObject().put("inline_data", JSONObject()
            .put("mime_type", p.mime).put("data", Base64.encodeToString(p.data, Base64.NO_WRAP)))
    }

    private fun buildRequest(system: String, parts: List<Part>, json: Boolean, search: Boolean,
                             temperature: Double, drop: Int, maxTokens: Int): String {
        val req = JSONObject()
        val userParts = JSONArray()
        parts.forEach { userParts.put(partJson(it)) }
        if (system.isNotBlank()) {
            if (drop and OPT_SYSTEM == 0) {
                req.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            } else {
                userParts.put(JSONObject().put("text", system))
            }
        }
        req.put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", userParts)))
        val gen = JSONObject().put("temperature", temperature).put("maxOutputTokens", maxTokens)
        // JSON mode can't be combined with the search tool, so with search the prompt asks for JSON instead.
        if (json && !search && drop and OPT_JSON == 0) gen.put("responseMimeType", "application/json")
        if (drop and OPT_RES == 0 && parts.any { it is Part.Image }) gen.put("mediaResolution", "MEDIA_RESOLUTION_LOW")
        if (drop and OPT_THINK == 0) gen.put("thinkingConfig", JSONObject().put("thinkingLevel", "minimal"))
        req.put("generationConfig", gen)
        if (search && drop and OPT_SEARCH == 0) req.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        return req.toString()
    }

    /** After a "400 bad request", picks which setting to leave out next. Returns false if none are left. */
    private fun dropNext(model: String, msg: String, search: Boolean): Boolean {
        val d = dropped[model] ?: 0
        val m = msg.lowercase()
        val next = when {
            d and OPT_THINK == 0 && "thinking" in m -> OPT_THINK
            d and OPT_RES == 0 && "resolution" in m -> OPT_RES
            d and OPT_JSON == 0 && ("json" in m || "mime" in m) -> OPT_JSON
            d and OPT_SYSTEM == 0 && ("system" in m || "developer instruction" in m) -> OPT_SYSTEM
            search && d and OPT_SEARCH == 0 && ("search" in m || "tool" in m) -> OPT_SEARCH
            d and OPT_THINK == 0 -> OPT_THINK
            d and OPT_RES == 0 -> OPT_RES
            d and OPT_JSON == 0 -> OPT_JSON
            d and OPT_SYSTEM == 0 -> OPT_SYSTEM
            search && d and OPT_SEARCH == 0 -> OPT_SEARCH
            else -> 0
        }
        if (next == 0) return false
        dropped.merge(model, next) { a, b -> a or b }
        return true
    }

    /**
     * A "429". Google's message is the same for every limit ("You exceeded your current quota"), so the kind is
     * read from the details it sends with it: the quota's name (…PerDay… or …PerMinute…) and how long to wait.
     */
    private fun handleLimit(model: String, msg: String, body: String = "") {
        val m = (msg + " " + body).lowercase()
        if ("per day" in m || "perday" in m || "daily" in m || "requests_per_day" in m || "per_day" in m) { markUsedUp(model); return }
        val wait = Regex("\"retrydelay\"\\s*:\\s*\"(\\d+(?:\\.\\d+)?)s\"").find(m)?.groupValues?.get(1)?.toDoubleOrNull()
        val ms = ((wait ?: 60.0) * 1000).toLong().coerceIn(2_000, 60_000)
        minuteBlock[model] = System.currentTimeMillis() + ms
        AppState.log("$model: too many requests this minute (free again in ${ms / 1000} s), trying the next model")
    }

    /**
     * Sends a request, trying each model in turn.
     * json = ask for a JSON answer. search = let the model look things up on Google Search.
     */
    suspend fun generate(
        system: String,
        parts: List<Part>,
        json: Boolean = true,
        search: Boolean = false,
        temperature: Double = 0.8,
        models: List<String> = settings.activeVisionModels(),
        maxTokens: Int = MAX_TOKENS,
    ): AiResult {
        if (settings.apiKey.isBlank()) return AiResult(false, "", "", "No Gemini API key yet: add it in Settings")
        if (callsToday() >= settings.dailyLimit) return AiResult(false, "", "", "Daily safety limit reached (Settings)")
        // Search works best on Gemini models, so try those first when searching.
        val hasAudio = parts.any { it is Part.Audio }
        // Gemma models can't take sound: a voice recording only goes to models that can
        val order = (if (search) models.sortedBy { if (it.startsWith("gemma")) 1 else 0 } else models)
            .filter { !hasAudio || (!it.startsWith("gemma") && it !in noAudio) }
        var lastError = "all free models are used up for today"
        var triedAny = false
        // Something you said (a question, "Hi ESP, start recording"): if every model that can take sound is only
        // busy for this minute, wait for the first to be free again (up to 35 s) instead of giving up
        if (hasAudio && order.none { available(it) }) {
            val wait = order.filter { it !in missing && !usedUpToday(it) }
                .minOfOrNull { (minuteBlock[it] ?: 0L) - System.currentTimeMillis() } ?: -1L
            if (wait in 1..35_000) {
                AppState.log("Voice: waiting ${wait / 1000 + 1} s for Gemini's per-minute limit")
                if (AppState.talkStep.value == "understanding" || AppState.talkStep.value.startsWith("Waiting"))
                    AppState.talkStepTo("Waiting ${wait / 1000 + 1} s for Gemini's per-minute limit…")
                kotlinx.coroutines.delay(wait + 500)
                if (AppState.talkStep.value.startsWith("Waiting")) AppState.talkStepTo("understanding")
            }
        }
        for (model in order) {
            if (!available(model)) continue
            triedAny = true
            var useSearch = search && System.currentTimeMillis() >= searchOffUntil
            var searchRefused = false
            var askedAgain = false
            for (attempt in 0 until 6) {
                val body = buildRequest(system, parts, json, useSearch, temperature, dropped[model] ?: 0, maxTokens)
                val t0 = System.currentTimeMillis()
                val h = post(model, body, patienceMs(hasAudio, useSearch, maxTokens))
                if (countsAsCall(h.code)) countCall(model)
                if (h.code == 200) AppState.log("$model: answered in ${System.currentTimeMillis() - t0} ms")   // failures: post()
                if (h.code == 200) {
                    val text = runCatching {
                        val ps = JSONObject(h.body).getJSONArray("candidates").getJSONObject(0)
                            .getJSONObject("content").getJSONArray("parts")
                        buildString {
                            for (i in 0 until ps.length()) {
                                val p = ps.getJSONObject(i)
                                if (!p.optBoolean("thought")) append(p.optString("text"))
                            }
                        }
                    }.getOrDefault("")
                    if (text.isNotBlank()) {
                        AppState.modelUsed.value = model
                        if (searchRefused) {          // it was the search that was over its limit, not the model
                            searchOffUntil = System.currentTimeMillis() + 3_600_000L
                            AppState.log("Google Search isn't available on the free allowance right now: answering without it for an hour")
                        }
                        if (cutOff(h.body)) AppState.log("$model: the answer was cut off at $maxTokens tokens")
                        return AiResult(true, text, model)
                    }
                    lastError = "$model gave an empty answer"
                    break
                }
                val msg = errorMessage(h)
                lastError = "$model: $msg"
                when {
                    // Something you said: ask once more (without looking things up) before saying it failed
                    h.code == TIMED_OUT && hasAudio && !askedAgain -> { askedAgain = true; useSearch = false }
                    h.code == TIMED_OUT -> return AiResult(false, "", model, "Gemini took too long to answer")
                    h.code < 0 -> return AiResult(false, "", model, "No internet connection", noConnection = true)
                    // Search has its own allowance (none on some free models): try the same model without it before
                    // calling the model used up, which would also stop its sentences for the day, or the key refused
                    (h.code == 429 || h.code == 403) && useSearch -> { useSearch = false; searchRefused = true }
                    (h.code == 400 && "api key" in msg.lowercase()) || h.code == 401 || h.code == 403 ->
                        return AiResult(false, "", model, "The API key was refused: check it in Settings")
                    h.code == 429 -> { handleLimit(model, msg, h.body); break }
                    h.code == 404 -> { missing.add(model); AppState.log("$model not found, skipping it"); break }
                    // A model that can't take sound (Gemma): leaving settings out won't change that
                    h.code == 400 && "modality" in msg.lowercase() -> { noAudio.add(model); break }
                    h.code == 400 && dropNext(model, msg, useSearch) ->
                        AppState.log("$model rejected a setting, retrying without it")
                    else -> break
                }
            }
        }
        if (!triedAny) lastError = if (hasAudio) "the Gemini models that understand speech are used up for now " +
            "(per minute or for today; Gemma models can't take speech)"
        else if (order.any { it !in missing && !usedUpToday(it) })      // only this minute's limit
            "the free models are busy for this minute; try again in a moment"
        else "all free models are used up for today (they reset at midnight Pacific)"
        return AiResult(false, "", "", lastError)
    }

    // ---------------------------------------------------------------- voice
    /** Gemini's voices, best first. Returns null if none worked (the app then uses the phone's own voice). */
    suspend fun tts(text: String, style: String = STYLE_NORMAL): Pcm? {
        if (settings.apiKey.isBlank() || !settings.useGeminiVoice || text.isBlank()) return null
        for (model in settings.ttsModelList()) {
            if (!available(model)) continue
            var d = dropped[model] ?: 0
            for (attempt in 0 until 3) {
                val part = JSONObject().put("text", text)
                if (d and 1 == 0) part.put("speech_metadata", JSONObject().put("style", style))
                val voice = JSONObject()
                if (d and 2 == 0) voice.put("voice", settings.voiceName)
                else voice.put("prebuiltVoiceConfig", JSONObject().put("voiceName", settings.voiceName))
                val req = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(part))))
                    .put("generationConfig", JSONObject()
                        .put("responseModalities", JSONArray().put("AUDIO"))
                        .put("speechConfig", JSONObject().put("voiceConfig", voice)))
                val h = post(model, req.toString())
                if (countsAsCall(h.code)) countCall(model)
                if (h.code == 200) {
                    val pcm = runCatching {
                        val ps = JSONObject(h.body).getJSONArray("candidates").getJSONObject(0)
                            .getJSONObject("content").getJSONArray("parts")
                        var found: Pcm? = null
                        for (i in 0 until ps.length()) {
                            val inline = ps.getJSONObject(i).optJSONObject("inlineData")
                                ?: ps.getJSONObject(i).optJSONObject("inline_data") ?: continue
                            val bytes = Base64.decode(inline.optString("data"), Base64.DEFAULT)
                            val mime = inline.optString("mimeType", inline.optString("mime_type"))
                            val rate = Regex("rate=(\\d+)").find(mime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
                            found = Codec.fromWav(bytes) ?: Codec.fromRaw(bytes, rate)
                            break
                        }
                        found
                    }.getOrNull()
                    if (pcm != null && pcm.samples.isNotEmpty()) return pcm
                    break
                }
                val msg = errorMessage(h)
                when {
                    h.code < 0 -> return null
                    h.code == 401 || h.code == 403 -> return null
                    h.code == 429 -> { handleLimit(model, msg, h.body); break }
                    h.code == 404 -> { missing.add(model); break }
                    h.code == 400 && d and 1 == 0 -> { d = d or 1; dropped.merge(model, d) { a, b -> a or b } }
                    h.code == 400 && d and 2 == 0 -> { d = d or 2; dropped.merge(model, d) { a, b -> a or b } }
                    else -> break
                }
            }
        }
        return null
    }
}
