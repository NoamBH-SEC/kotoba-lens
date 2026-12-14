package com.kotobalens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf

/**
 * Where you are in the app: the tab, and the screen open inside History and Settings. Kept here (not
 * inside each screen) so one screen can open another, like Settings → History and photos → Photos and storage,
 * and so Back can step out one level at a time.
 */
object Nav {
    val tab = mutableStateOf(0)                 // 0 Home, 1 History, 2 Learn, 3 Clip, 4 Settings
    val historyView = mutableStateOf("days")    // "days" or "photos"
    val settingsPage = mutableStateOf("")       // "" = the overview
    val learnView = mutableStateOf("main")      // "main" or "cards" (the flashcard manager)
    val clipView = mutableStateOf("main")       // "main" or "video"
    val tipsStep = mutableIntStateOf(0)         // where you are in Settings > Tips

    // Scroll positions, kept here so opening a screen and coming Back lands where you were
    val settingsScroll = ScrollState(0)
    val historyScroll = ScrollState(0)
    val learnScroll = ScrollState(0)
    val cardsList = LazyListState()
    val historyList = LazyListState()

    /** Opens a place in the app (used by Tips → Show me). */
    fun go(tabIndex: Int, settings: String = "", learn: String = "main", history: String = "days") {
        settingsPage.value = settings
        learnView.value = learn
        historyView.value = history
        tab.value = tabIndex
    }
}
