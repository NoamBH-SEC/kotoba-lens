package com.kotobalens.privacy

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.kotobalens.AppState
import com.kotobalens.Settings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** A place where the clip pauses by itself (home bathroom, work, gym…). */
class Place(val name: String, val lat: Double, val lon: Double, val radius: Int = 150)

/**
 * When the clip pauses and resumes by itself for private places. No Android code, so it is unit tested.
 * [autoPaused]: it was paused by this, not by you (kept through a restart of the service).
 */
class PlaceRules(var autoPaused: Boolean = false) {
    enum class Do { NOTHING, PAUSE, RESUME }
    /** You paused or resumed yourself while in a private place: leave it be until you leave. */
    private var userChoseHere = false
    /** The last check found you in a private place. */
    private var inside = false

    /**
     * You paused or resumed yourself (on the clip, in the app, on the watch…). That choice wins over the automatic
     * pause: a resume isn't undone at the next check, and a pause isn't lifted when you leave.
     */
    fun userChanged() {
        autoPaused = false
        // Only inside a place: a tap just before you arrive mustn't switch the automatic pause off for that visit
        userChoseHere = inside
    }

    /** Your location is known: in a private place or not. [paused]: whether the clip is paused now. */
    fun at(insideNow: Boolean, paused: Boolean): Do {
        inside = insideNow
        if (insideNow) {
            if (userChoseHere || paused) return Do.NOTHING
            autoPaused = true
            return Do.PAUSE
        }
        userChoseHere = false
        return lift(paused)
    }

    /** There are no private places any more. */
    fun placesGone(paused: Boolean): Do { inside = false; userChoseHere = false; return lift(paused) }

    private fun lift(paused: Boolean): Do {
        if (!autoPaused) return Do.NOTHING
        autoPaused = false
        return if (paused) Do.RESUME else Do.NOTHING
    }
}

/**
 * Automatic privacy pause: checks the phone's location every 2 minutes and pauses the clip inside a place
 * you marked, then resumes when you leave (only if it paused by itself, never if you paused it).
 * Locations stay on the phone. If it can't work (no permission, Location off, no location for a while), it says so
 * ([AppState.privacyProblem]) instead of letting the clip go on capturing without a word.
 */
class PrivacyGuard(private val ctx: Context, private val scope: CoroutineScope, private val setPaused: (Boolean) -> Unit) {
    private val settings = Settings.get(ctx)
    private val kept = ctx.getSharedPreferences("privacy", Context.MODE_PRIVATE)
    private val rules = PlaceRules(kept.getBoolean("autoPaused", false))
    private var job: Job? = null
    private var noFix = 0

    init {
        // The service was restarted in a private place: paused from the start, not only after the first check
        if (rules.autoPaused && places(settings).isNotEmpty()) AppState.paused.value = true
    }

    private fun keep() { if (kept.getBoolean("autoPaused", false) != rules.autoPaused) kept.edit().putBoolean("autoPaused", rules.autoPaused).apply() }

    fun userChanged() = synchronized(rules) { rules.userChanged(); keep() }

    companion object {
        fun places(s: Settings): List<Place> = runCatching {
            val a = JSONArray(s.privacyPlaces)
            (0 until a.length()).map { val o = a.getJSONObject(it)
                Place(o.getString("name"), o.getDouble("lat"), o.getDouble("lon"), o.optInt("radius", 150)) }
        }.getOrDefault(emptyList())

        fun savePlaces(s: Settings, list: List<Place>) {
            s.privacyPlaces = JSONArray(list.map {
                JSONObject().put("name", it.name).put("lat", it.lat).put("lon", it.lon).put("radius", it.radius)
            }).toString()
        }

        /** A remembered location counts as the current one for at most 5 minutes. Both times in nanoseconds since boot. */
        fun freshEnough(fixNanos: Long, nowNanos: Long): Boolean = nowNanos - fixNanos in 0..5 * 60_000_000_000L

        fun hasPermission(ctx: Context) =
            ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun locationOn(ctx: Context): Boolean {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            return if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled else runCatching { lm.getProviders(true).any { it != LocationManager.PASSIVE_PROVIDER } }.getOrDefault(true)
        }

        /** Why private places don't work now, or "". [misses]: checks in a row that found no location (one every 2 minutes). */
        fun problem(allowed: Boolean, locationOn: Boolean, misses: Int): String = when {
            !allowed -> "Private places don't work: allow Location for this app. The clip isn't paused there."
            !locationOn -> "Private places don't work: Location is off on this phone. The clip isn't paused there."
            misses >= 3 -> "Private places: the phone hasn't known where it is for ${misses * 2} minutes, so the clip may not pause there."
            else -> ""
        }

        /** The phone's current location, or null. */
        @SuppressLint("MissingPermission")
        suspend fun currentLocation(ctx: Context): Location? {
            if (!hasPermission(ctx)) return null
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val providers = buildList {
                if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER); add(LocationManager.GPS_PROVIDER)
            }.filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
            for (p in providers) {
                if (Build.VERSION.SDK_INT >= 30) {
                    val d = CompletableDeferred<Location?>()
                    runCatching { lm.getCurrentLocation(p, null, ctx.mainExecutor) { d.complete(it) } }
                        .onFailure { d.complete(null) }
                    withTimeoutOrNull(20_000) { d.await() }?.let { return it }
                }
                // An old fix isn't where you are now: indoors without a new one, it could say you had left a
                // private place and resume there. (Before Android 11 there's nothing else to go by.)
                runCatching { lm.getLastKnownLocation(p) }.getOrNull()
                    ?.takeIf { Build.VERSION.SDK_INT < 30 || freshEnough(it.elapsedRealtimeNanos, android.os.SystemClock.elapsedRealtimeNanos()) }
                    ?.let { return it }
            }
            return null
        }
    }

    fun start() {
        if (job != null) return
        job = scope.launch {
            while (true) {
                check()
                delay(120_000)
            }
        }
    }

    /** The last private place was removed: a pause it made is lifted. */
    fun stop() {
        job?.cancel(); job = null
        noFix = 0; AppState.privacyProblem.value = ""
        act(synchronized(rules) { rules.placesGone(AppState.paused.value).also { keep() } }, "")
    }

    private fun act(what: PlaceRules.Do, place: String) = when (what) {
        PlaceRules.Do.PAUSE -> { AppState.log("Private place \"${com.kotobalens.AppLog.hide(place)}\": paused"); setPaused(true) }
        PlaceRules.Do.RESUME -> { AppState.log("Left the private place: resumed"); setPaused(false) }
        PlaceRules.Do.NOTHING -> {}
    }

    private suspend fun check() {
        val list = places(settings)
        if (list.isEmpty()) return
        val allowed = hasPermission(ctx); val on = locationOn(ctx)
        val here = if (allowed && on) currentLocation(ctx) else null
        noFix = if (here == null) noFix + 1 else 0
        val bad = problem(allowed, on, noFix)
        if (bad.isNotEmpty() && bad.take(40) != AppState.privacyProblem.value.take(40)) AppState.log(bad)
        AppState.privacyProblem.value = bad
        if (here == null) return                           // (a pause made here stays: where you are now isn't known)
        val inside = list.firstOrNull { p ->
            val r = FloatArray(1)
            Location.distanceBetween(here.latitude, here.longitude, p.lat, p.lon, r)
            r[0] <= p.radius + here.accuracy.coerceAtMost(100f)
        }
        act(synchronized(rules) { rules.at(inside != null, AppState.paused.value).also { keep() } }, inside?.name ?: "")
    }
}
