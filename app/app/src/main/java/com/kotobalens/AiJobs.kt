package com.kotobalens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import com.kotobalens.features.Pipeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Longer work a screen asks for: the summary, the diary, the recap, sending cards to Anki. It runs in the service, so
 * leaving the screen doesn't stop it (and waste the AI call); the screen finds it here again when it comes back.
 */
internal object AiJobs {
    /** [text]: what it's doing, or what came of it ("" if there is nothing to say). */
    data class Job(val text: String, val running: Boolean)

    val all = MutableStateFlow<Map<String, Job>>(emptyMap())
    /** The last recap made, for Learn. */
    val recap = mutableStateOf<Pipeline.Recap?>(null)

    /** Starts [block], unless the job called [key] is already running. It returns what to say at the end. */
    fun run(scope: CoroutineScope, key: String, doing: String, block: suspend () -> String) {
        synchronized(this) {
            if (all.value[key]?.running == true) return
            all.update { it + (key to Job(doing, true)) }
        }
        scope.launch {
            var said = "That didn't finish. Try again."
            try { said = trying { block() }.getOrElse { "That didn't work: ${it.message ?: it}" } }
            finally { all.update { it + (key to Job(said, false)) } }
        }
    }

    /** The screen that showed how it went has closed. */
    fun seen(key: String) { all.update { if (it[key]?.running == false) it - key else it } }
}

/** The job called [key], while the screen is open and until its result has been seen. */
@Composable
internal fun jobState(key: String): AiJobs.Job? {
    DisposableEffect(key) { onDispose { AiJobs.seen(key) } }
    return AiJobs.all.collectAsState().value[key]
}
