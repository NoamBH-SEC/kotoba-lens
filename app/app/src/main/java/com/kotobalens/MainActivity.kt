package com.kotobalens

import android.Manifest
import android.graphics.BitmapFactory
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.kotobalens.AppState.Conn
import com.kotobalens.ui.*
import androidx.compose.material3.Icon
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import com.kotobalens.anki.AnkiExport
import com.kotobalens.audio.Say
import com.kotobalens.data.Card as FlashCard
import com.kotobalens.data.Entry
import com.kotobalens.data.Store
import com.kotobalens.features.Pipeline
import com.kotobalens.ota.Updater
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private lateinit var settings: Settings

    /** Low on memory: drop the cached list pictures (they're made again when needed). */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            com.kotobalens.ui.Thumbs.trim()
            val rt = Runtime.getRuntime()
            AppState.log("Android asked the app to free memory (level $level); using ${(rt.totalMemory() - rt.freeMemory()) / 1048576} " +
                "of ${rt.maxMemory() / 1048576} MB")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && AppState.talkStep.value != "recording") AppState.talkClear()   // a new session
        AppLog.init(this)
        settings = Settings.get(this)
        setContent {
            val ver by settings.changes.collectAsState()
            ver.hashCode()
            KotobaTheme(settings.theme) {
                // Status and navigation bar icons: light on the dark theme, dark on the light one
                val dark = K.dark
                LaunchedEffect(dark) {
                    val bar = if (dark) androidx.activity.SystemBarStyle.dark(K.AppBg.toArgb())
                    else androidx.activity.SystemBarStyle.light(K.AppBg.toArgb(), K.AppBg.toArgb())
                    enableEdgeToEdge(statusBarStyle = bar, navigationBarStyle = bar)
                }
                App()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        applyScreenOn()
    }

    fun applyScreenOn() {
        if (settings.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

fun service(): NarratorService? = NarratorService.instance

/** Times in lists (Home and History). Used on the main thread only (SimpleDateFormat isn't thread-safe). */
internal val timeFmt = SimpleDateFormat("HH:mm", Locale.US)

// ====================================================================== the app
@Composable
fun App() {
    val ctx = LocalContext.current
    var tab by Nav.tab
    // Back from any tab returns to Home first (screens inside History and Settings step out one level first)
    androidx.activity.compose.BackHandler(enabled = tab != 0) { tab = 0 }
    val needed = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_CONNECT) }
            else add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    fun granted() = needed.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
    var hasPerms by remember { mutableStateOf(granted()) }
    val askPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasPerms = granted()
        if (hasPerms) NarratorService.start(ctx)
    }
    LaunchedEffect(Unit) {
        if (hasPerms) { if (NarratorService.instance == null) NarratorService.start(ctx) }
        else askPerms.launch(needed.toTypedArray())
    }

    val settings = Settings.get(ctx)
    settings.changes.collectAsState().value
    val assistantMode = settings.mode == "assistant"
    if (assistantMode && tab == 2) tab = 0          // no Learn tab in assistant mode
    Scaffold(containerColor = K.AppBg, bottomBar = { TabBar(tab, assistantMode) { tab = it } }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = K.s16)) {
            if (!hasPerms) {
                Panel(Modifier.padding(top = K.s12)) {
                    Text("Kotoba Lens needs Bluetooth to talk to the clip, and notifications to keep running in your pocket.")
                    Spacer(Modifier.height(K.s12))
                    Button(onClick = { askPerms.launch(needed.toTypedArray()) }) { Text("Allow Bluetooth and notifications") }
                }
            }
            when (tab) {
                0 -> HomeScreen()
                1 -> HistoryScreen()
                2 -> LearnScreen()
                3 -> ClipScreen()
                else -> SettingsScreen()
            }
        }
    }
}

/** The tab bar: quieter than the content. Switching is instant. */
@Composable
fun TabBar(tab: Int, assistantMode: Boolean = false, onTab: (Int) -> Unit) {
    // Learn is all Japanese study, so assistant mode leaves it out (the other tabs keep their numbers)
    val tabs = listOf(KIcons.Home to "Home", KIcons.History to "History", KIcons.Learn to "Learn",
        KIcons.Clip to "Clip", KIcons.Settings to "Settings").withIndex().filter { !assistantMode || it.index != 2 }
    Column(Modifier.fillMaxWidth().background(K.AppBg).navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(K.BorderSubtle))
        Row(Modifier.fillMaxWidth().height(58.dp)) {
            tabs.forEach { (i, t) ->
                val (icon, name) = t
                val on = tab == i
                Column(Modifier.weight(1f).fillMaxHeight()
                    .clickable(role = androidx.compose.ui.semantics.Role.Tab, onClickLabel = name) { onTab(i) },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(icon, null, Modifier.size(22.dp), tint = if (on) K.AccentText else K.Solid)
                    Spacer(Modifier.height(2.dp))
                    Text(name, style = MaterialTheme.typography.labelSmall, color = if (on) K.AccentText else K.TextMuted)
                }
            }
        }
    }
}
