package com.kotobalens

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import kotlinx.coroutines.flow.update
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The activity log. Every line is shown in Settings → Advanced and also written to a file in the app's
 * storage (two files of up to 1 MB each, the older one replaced), so it survives restarts and crashes and
 * can be shared. When the app starts it notes its version, the phone and Android version, and why Android
 * last stopped the app (a crash, "not responding", too little memory, and so on). A crash in the app is
 * written down, with where it happened, before the app closes.
 */
object AppLog {
    /** For the scopes that outlive a screen: an error nobody caught is written down instead of closing the app. */
    fun errors(where: String) = kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
        add("Error in $where: " + e.stackTraceToString().lines().take(8).joinToString("\n    "))
    }

    // DateTimeFormatter is safe to share between threads (SimpleDateFormat is not, and lines come from many)
    private val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss", Locale.US)
    private fun stamp(ms: Long = System.currentTimeMillis()): String =
        fmt.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
    /** The file is appended to by the writer thread and, on a crash, by the crashing thread: one at a time. */
    private val fileLock = Any()
    private val writer = Executors.newSingleThreadExecutor()
    @Volatile private var file: File? = null
    private const val MAX_BYTES = 1_000_000L
    private const val SHOWN = 400

    /**
     * Marks part of a line as private (what was heard, memories, reminders, network names). You see it in the app; it is
     * left out when the log is shared, and of Android's own log in the released app.
     */
    fun hide(s: String) = "$MARK${s.replace(MARK, "")}$MARK"
    private const val MARK = "\u2063"             // (an invisible character)
    private const val LEFT_OUT = "(left out)"
    private val marked = Regex("$MARK[^$MARK]*$MARK")
    /** The same for lines written before there were marks. */
    private val old = listOf(Regex("(Heard: \").*(\" →)"), Regex("((?:Remembered|Going off|Confirmed|Not done): )(?!$MARK).+()"),
        Regex("(couldn't say \").*(\")"), Regex("(Private place \").*(\":)"), Regex("((?:Wi-Fi: |can't reach the clip at ).*?\")[^\"]+(\")"))
    fun redact(text: String): String = old.fold(marked.replace(text, LEFT_OUT)) { t, r -> r.replace(t, "$1$LEFT_OUT$2") }
    /** A line from the clip: network names in it are private. */
    fun fromClip(s: String) = if ("Wi-Fi" in s) Regex("\"([^\"]+)\"").replace(s) { "\"${hide(it.groupValues[1])}\"" } else s
    @Volatile private var debug = false

    fun add(s: String) {
        android.util.Log.i("KotobaLens", if (debug) s else redact(s))
        val line = stamp() + "  " + s
        // update() retries if another thread logged at the same moment, so no line is lost
        AppState.log.update { (it + line).takeLast(SHOWN) }
        val f = file ?: return
        writer.execute { append(f, line) }
    }

    private fun append(f: File, line: String) = runCatching { synchronized(fileLock) {
        if (f.length() > MAX_BYTES) {
            val old = File(f.parentFile, "log.1.txt")
            old.delete(); f.renameTo(old)
        }
        f.appendText(line + "\n")
    } }

    /** Called when the app or its service starts (only the first call does anything). */
    @Synchronized
    fun init(ctx: Context) {
        if (file != null) return
        val dir = File(ctx.filesDir, "logs").apply { mkdirs() }
        val f = File(dir, "log.txt")
        // Show what was logged before this start (the screen keeps the last few hundred lines)
        val earlier = runCatching { f.readLines().takeLast(SHOWN) }.getOrDefault(emptyList())
        AppState.log.update { (earlier + it).takeLast(SHOWN) }
        file = f
        val app = ctx.applicationContext
        debug = app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "?"
        val am = app.getSystemService(ActivityManager::class.java)
        add("—— App started: version $version, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} " +
            "(SDK ${Build.VERSION.SDK_INT}), memory limit ${am?.memoryClass ?: 0} MB")
        lastExits(app, am)
        installCrashHandler()
    }

    /** Why Android stopped the app since it last started (Android 11 and later keep a record). */
    private fun lastExits(ctx: Context, am: ActivityManager?) {
        if (Build.VERSION.SDK_INT < 30 || am == null) return
        runCatching {
            val prefs = ctx.getSharedPreferences("applog", Context.MODE_PRIVATE)
            val seen = prefs.getLong("lastExit", 0L)
            val exits = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 10).filter { it.timestamp > seen }
            for (e in exits.sortedBy { it.timestamp }) {
                val why = when (e.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "crashed"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "crashed (native code)"
                    ApplicationExitInfo.REASON_ANR -> "stopped responding (ANR)"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "closed by Android: phone low on memory"
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "closed by Android: used too much (battery or CPU)"
                    ApplicationExitInfo.REASON_USER_REQUESTED -> "closed by you (force stop or swipe away)"
                    ApplicationExitInfo.REASON_USER_STOPPED -> "stopped by you"
                    ApplicationExitInfo.REASON_EXIT_SELF -> "closed itself"
                    ApplicationExitInfo.REASON_SIGNALED -> "killed by the system"
                    ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "closed after a permission change"
                    ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "closed (something it depended on stopped)"
                    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
                    ApplicationExitInfo.REASON_OTHER -> "closed by Android (other)"
                    else -> "closed (reason ${e.reason})"
                }
                // Only the notable ones: a normal close after an update or by the system in the background is quiet
                if (e.reason == ApplicationExitInfo.REASON_PACKAGE_UPDATED || e.reason == ApplicationExitInfo.REASON_UNKNOWN) continue
                val at = stamp(e.timestamp)
                add("Last time ($at) the app $why" + (e.description?.takeIf { it.isNotBlank() }?.let { ": ${it.take(160)}" } ?: "") +
                    " · it was using ${e.pss / 1024} MB")
            }
            exits.maxOfOrNull { it.timestamp }?.let { prefs.edit().putLong("lastExit", it).apply() }
        }
    }

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val trace = e.stackTraceToString().lines().take(25).joinToString("\n    ")
                val line = stamp() + "  CRASH in ${t.name}: $trace"
                file?.let { append(it, line) }        // straight away: the app is about to close
            }
            previous?.uncaughtException(t, e)
        }
    }

    /** Both log files as one text file to share (newest last), without the private parts. */
    fun exportFile(ctx: Context): File? = runCatching { synchronized(fileLock) {
        val dir = File(ctx.filesDir, "logs")
        val out = File(File(ctx.cacheDir, "share").apply { mkdirs() }, "kotoba-lens-log.txt")
        out.writeText("")
        for (name in listOf("log.1.txt", "log.txt")) File(dir, name).takeIf { it.exists() }?.let { out.appendText(redact(it.readText())) }
        out
    } }.getOrNull()

    fun clear(ctx: Context) {
        writer.execute {
            synchronized(fileLock) { File(ctx.filesDir, "logs").listFiles()?.forEach { it.delete() } }
        }
        AppState.log.value = emptyList()
    }
}
