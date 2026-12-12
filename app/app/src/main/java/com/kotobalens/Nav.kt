package com.kotobalens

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
}
