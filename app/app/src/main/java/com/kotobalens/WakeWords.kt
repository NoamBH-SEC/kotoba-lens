package com.kotobalens

/**
 * The wake words the clip can listen for, in the clip's order (WAKE_WORDS in firmware/KotobaLens/Voice.ino): the
 * position is what the setting and the clip's status use. Their models are packed together (build.yml), so
 * changing the word needs no new install.
 */
object WakeWords {
    val names = listOf("Hi ESP", "Alexa", "Jarvis", "Computer", "Hey Willow", "Mycroft", "Sophia")
    fun name(i: Int) = names.getOrElse(i) { names[0] }
}
