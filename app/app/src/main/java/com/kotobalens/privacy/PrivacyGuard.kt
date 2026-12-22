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
 * Automatic privacy pause: checks the phone's location every 2 minutes and pauses the clip inside a place
 * you marked, then resumes when you leave (only if it paused by itself, never if you paused it).
 * Locations stay on the phone.
 */
class PrivacyGuard(private val ctx: Context, private val scope: CoroutineScope, private val setPaused: (Boolean) -> Unit) {
    private val settings = Settings.get(ctx)
    private var job: Job? = null
    @Volatile private var autoPaused = false
    /** You paused or resumed yourself while in a private place: leave it be until you leave. */
    @Volatile private var userChoseHere = false
    /** The last check found you in a private place. */
    @Volatile private var insidePlace = false

    /**
     * You paused or resumed yourself (on the clip, in the app, on the watch…). That choice wins over the automatic
     * pause: a resume isn't undone at the next check, and a pause isn't lifted when you leave.
     */
    fun userChanged() {
        autoPaused = false
        // Only inside a place: a tap just before you arrive mustn't switch the automatic pause off for that visit
        userChoseHere = insidePlace
    }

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

    fun stop() { job?.cancel(); job = null; insidePlace = false; userChoseHere = false }

    private suspend fun check() {
        val list = places(settings)
        if (list.isEmpty() || !hasPermission(ctx)) return
        val here = currentLocation(ctx) ?: return
        val inside = list.firstOrNull { p ->
            val r = FloatArray(1)
            Location.distanceBetween(here.latitude, here.longitude, p.lat, p.lon, r)
            r[0] <= p.radius + here.accuracy.coerceAtMost(100f)
        }
        insidePlace = inside != null
        if (inside == null) userChoseHere = false
        if (inside != null && userChoseHere) return
        if (inside != null && !AppState.paused.value) {
            autoPaused = true
            AppState.log("Private place \"${inside.name}\": paused")
            setPaused(true)
        } else if (inside == null && autoPaused) {
            autoPaused = false
            if (AppState.paused.value) { AppState.log("Left the private place: resumed"); setPaused(false) }
        }
    }
}
