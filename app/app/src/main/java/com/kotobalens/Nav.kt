package com.kotobalens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf

/**
 * Where you are in the app: the tab, and the screen open inside it. Kept here (not inside each screen) so one screen
 * can open another, and so Back can step out one level at a time.
 */
object Nav {
    const val HOME = 0; const val HISTORY = 1; const val LEARN = 2; const val CLIP = 3; const val SETTINGS = 4; const val AGENDA = 5

    val tab = mutableStateOf(HOME)
    /** The tab Settings was opened from: Back goes there. */
    private var before = HOME
    val historyView = mutableStateOf("days")    // "days", "photos" or "files" (the clip's card)
    val historyPart = mutableStateOf("said")    // said, journal, summary, saved
    val settingsPage = mutableStateOf("")       // "" = the overview
    val learnView = mutableStateOf("main")      // "main" or "cards" (the flashcard manager)
    val clipView = mutableStateOf("main")       // "main", "video" or "files" (the card, from Video)
    val tipsStep = mutableIntStateOf(0)         // where you are in Settings → How it works

    // Scroll positions, kept here so opening a screen and coming Back lands where you were
    val homeScroll = ScrollState(0)
    val agendaScroll = ScrollState(0)
    val clipScroll = ScrollState(0)
    val settingsScroll = ScrollState(0)
    val learnScroll = ScrollState(0)
    val cardsList = LazyListState()
    val historyList = LazyListState()

    fun openSettings(page: String = "") {
        if (tab.value != SETTINGS) before = tab.value
        settingsPage.value = page
        tab.value = SETTINGS
    }

    /** Back from the first screen of a tab: Settings goes to where it was opened from, the others to Home. */
    fun back() { tab.value = if (tab.value == SETTINGS) before else HOME }

    /** Opens a place in the app. */
    fun go(tabIndex: Int, settings: String = "", learn: String = "main", history: String = "days", part: String = "said") {
        if (tabIndex == SETTINGS) { openSettings(settings); return }
        learnView.value = learn
        historyView.value = history
        historyPart.value = part
        tab.value = tabIndex
    }
}
