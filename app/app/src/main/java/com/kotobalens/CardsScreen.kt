package com.kotobalens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kotobalens.anki.Jisho
import com.kotobalens.audio.Say
import com.kotobalens.data.Card
import com.kotobalens.data.Store
import com.kotobalens.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Learn → Flashcards: the cards waiting for Anki and the ones already sent, kept apart.
 * Pick which to send, edit any card first (with a Jisho check), delete with Undo.
 */
@Composable
fun CardsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { NarratorService.instance?.store ?: Store(ctx) }
    // The card list is read and written off the main thread (it is one file that grows with every card)
    var cards by remember { mutableStateOf(emptyList<Card>()) }
    var tab by remember { mutableStateOf("waiting") }        // waiting | sent
    var query by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf("new") }           // new | old | az
    var chosen by remember { mutableStateOf(setOf<Long>()) }
    var editing by remember { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf("") }
    var undo by remember { mutableStateOf<List<Card>>(emptyList()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val busy by AppState.busy.collectAsState()
    val scope = rememberCoroutineScope()
    suspend fun load() {
        cards = withContext(Dispatchers.IO) { store.cards() }
        chosen = chosen.filter { id -> cards.any { it.id == id } }.toSet()
    }
    fun reload() { scope.launch { load() } }
    /** Runs a change to the stored cards in the background, then shows the result. */
    fun change(block: () -> Unit) { scope.launch { withContext(Dispatchers.IO) { block() }; load() } }
    LaunchedEffect(Unit) { load() }

    val edit = editing?.let { id -> cards.firstOrNull { it.id == id } }
    if (edit != null) {
        BackHandler { editing = null }
        CardEditor(edit, store, onDone = { editing = null; reload() })
        return
    }
    BackHandler { onBack() }

    val waiting = cards.filter { !it.exported }
    val sent = cards.filter { it.exported }
    val sentWords = sent.map { it.word }.toSet()
    val shown = (if (tab == "waiting") waiting else sent)
        .filter { c -> query.isBlank() || listOf(c.word, c.wordReading, c.wordMeaning, c.sentence)
            .any { it.contains(query.trim(), ignoreCase = true) } }
        .let { l -> when (sort) { "old" -> l.sortedBy { it.id }; "az" -> l.sortedBy { it.wordReading.ifBlank { it.word } }; else -> l.sortedByDescending { it.id } } }
    val dupes = waiting.groupBy { it.word }.filter { it.value.size > 1 }.keys
    val picked = shown.filter { it.id in chosen }
    // With nothing ticked, the buttons act on every card in view
    val target = picked.ifEmpty { shown }

    LazyColumn(Modifier.fillMaxSize(), state = Nav.cardsList) {
        item {
            TextButton(onClick = onBack, icon = KIcons.Back, modifier = Modifier.padding(top = K.s8)) { Text("Learn") }
            Text("Flashcards", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = K.s8))
            Choice("", listOf("waiting" to "To send (${waiting.size})", "sent" to "Sent to Anki (${sent.size})"), tab) {
                tab = it; chosen = emptySet(); message = ""
            }
            OutlinedTextField(query, { query = it }, singleLine = true, colors = fieldColors(),
                placeholder = { Text("Search words, readings, meanings") },
                leadingIcon = { Icon(KIcons.Search, null, Modifier.size(18.dp), tint = K.Solid) },
                trailingIcon = { if (query.isNotEmpty()) IconAction(KIcons.Close, "Clear", { query = "" }) },
                modifier = Modifier.fillMaxWidth().padding(top = K.s8))
            Choice("Order", listOf("new" to "Newest first", "old" to "Oldest first", "az" to "By reading"), sort) { sort = it }

            // Actions for the ticked cards (or all shown, when none are ticked)
            val what = if (picked.isEmpty()) "all ${shown.size}" else "${picked.size}"
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (picked.isEmpty()) "Tap the boxes to choose cards" else "${picked.size} chosen",
                    style = MaterialTheme.typography.bodySmall, color = K.TextMuted, modifier = Modifier.weight(1f))
                TextButton(onClick = { chosen = shown.map { it.id }.toSet() }, enabled = shown.isNotEmpty()) { Text("Choose all") }
                if (chosen.isNotEmpty()) TextButton(onClick = { chosen = emptySet() }) { Text("Clear") }
            }
            if (tab == "waiting") {
                Row(horizontalArrangement = Arrangement.spacedBy(K.s8)) {
                    Button(onClick = {
                        val svc = service() ?: run { message = "Start the app on the Home tab first."; return@Button }
                        val list = target
                        message = "Sending to AnkiDroid…"
                        scope.launch { message = svc.anki.export(list); chosen = emptySet(); load() }
                    }, enabled = target.isNotEmpty() && busy.isEmpty(), loading = message == "Sending to AnkiDroid…") {
                        Text("Send $what to Anki")
                    }
                    OutlinedButton(onClick = {
                        val svc = service() ?: return@OutlinedButton
                        val list = target
                        scope.launch {
                            val f = withContext(Dispatchers.IO) { svc.anki.exportTsv(list) }
                            ctx.startActivity(Intent.createChooser(svc.anki.shareIntent(f), "Save cards"))
                        }
                    }, enabled = target.isNotEmpty()) { Text("Save as file") }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(K.s8)) {
                    OutlinedButton(onClick = {
                        val ids = target.map { it.id }.toSet()
                        message = "Moved ${ids.size} back to To send. Edit them, then send again " +
                            "(Anki skips words already in your deck)."
                        chosen = emptySet()
                        change { store.setExported(ids, false) }
                    }, enabled = target.isNotEmpty()) { Text("Move $what back to To send") }
                }
                Hint("These are already in AnkiDroid. Removing them here doesn't touch Anki.", Modifier.padding(top = K.s4))
            }
            OutlinedButton(onClick = { confirmDelete = true }, danger = true, enabled = target.isNotEmpty(),
                modifier = Modifier.padding(top = K.s4)) {
                Text(if (tab == "waiting") "Delete $what" else "Remove $what from this list")
            }
            if (busy.isNotEmpty()) BusyLine(busy)
            if (message.isNotEmpty() && message != "Sending to AnkiDroid…") Hint(message, Modifier.padding(top = K.s8))
            if (undo.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = K.s4)) {
                Text("Deleted ${undo.size} card${if (undo.size == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = { val back = undo; undo = emptyList(); change { store.restoreCards(back) } }) { Text("Undo") }
            }
            HorizontalDivider(Modifier.padding(top = K.s12), color = K.BorderSubtle)
            if (shown.isEmpty()) EmptyState(
                when { query.isNotBlank() -> "No card matches \"$query\""; tab == "waiting" -> "Nothing waiting"; else -> "Nothing sent yet" },
                if (tab == "waiting") "Cards are added as the clip teaches you words, and by the daily recap." else
                    "Cards you send to AnkiDroid move here.")
        }
        items(shown, key = { it.id }) { c ->
            CardItem(c, c.id in chosen, duplicate = c.word in dupes, alreadySent = tab == "waiting" && c.word in sentWords, store,
                onToggle = { chosen = if (c.id in chosen) chosen - c.id else chosen + c.id },
                onOpen = { editing = c.id })
        }
        item { Spacer(Modifier.height(K.s32)) }
    }

    if (confirmDelete) {
        val list = target
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (tab == "waiting") "Delete ${list.size} cards?" else "Remove ${list.size} cards from this list?") },
            text = { Text(if (tab == "waiting") "They won't be sent to Anki. You can undo this right after."
                else "They stay in AnkiDroid; only this list forgets them. You can undo this right after.") },
            confirmButton = {
                OutlinedButton(onClick = {
                    confirmDelete = false
                    undo = list
                    chosen = emptySet()
                    change { store.deleteCards(list.map { it.id }.toSet()) }
                }, danger = true) { Text(if (tab == "waiting") "Delete" else "Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CardItem(c: Card, chosen: Boolean, duplicate: Boolean, alreadySent: Boolean, store: Store,
                     onToggle: () -> Unit, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = K.s8), verticalAlignment = Alignment.CenterVertically) {
        // Tick box
        Box(Modifier.size(44.dp).clickable(role = Role.Checkbox, onClickLabel = "Choose") { onToggle() },
            contentAlignment = Alignment.Center) {
            Box(Modifier.size(20.dp).clip(K.control).background(if (chosen) K.Accent else K.Panel)
                .border(1.5.dp, if (chosen) K.Accent else K.Border, K.control), contentAlignment = Alignment.Center) {
                if (chosen) Icon(KIcons.Check, null, Modifier.size(14.dp), tint = K.OnAccent)
            }
        }
        Column(Modifier.weight(1f).clickable(onClickLabel = "Edit") { onOpen() }.padding(start = K.s4)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(c.word, fontSize = 18.sp)
                Text(c.wordReading, style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
                if (duplicate) Badge("Twice")
                if (alreadySent) Badge("Sent before")
            }
            Text(c.wordMeaning, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (c.sentence.isNotBlank()) Text(c.sentence, style = MaterialTheme.typography.bodySmall, color = K.TextMuted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        CardThumb(store, c, 56.dp)
        Icon(KIcons.ChevronRight, "Edit", Modifier.size(16.dp).padding(start = 2.dp), tint = K.Solid)
    }
    HorizontalDivider(color = K.BorderSubtle)
}

@Composable
private fun Badge(text: String) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = K.Amber,
        modifier = Modifier.clip(K.control).border(1.dp, K.Amber, K.control).padding(horizontal = 5.dp, vertical = 1.dp))
}

@Composable
private fun Thumb(store: Store, photo: String, size: androidx.compose.ui.unit.Dp) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val bmp by produceState<ImageBitmap?>(null, photo) {
        value = withContext(Dispatchers.IO) { store.photoFile(photo)?.let { com.kotobalens.ui.Thumbs.load(ctx.applicationContext, it) } }
    }
    bmp?.let { Image(it, null, contentScale = ContentScale.Crop,
        modifier = Modifier.size(size).clip(K.control).border(1.dp, K.BorderSubtle, K.control)) }
}

/** One card, every field editable, with a Jisho check and listening. */
@Composable
private fun CardEditor(card: Card, store: Store, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var c by remember { mutableStateOf(card) }
    var version by remember { mutableStateOf(0) }       // re-creates the fields after "Use this"
    var jisho by remember { mutableStateOf<List<Jisho.Entry>?>(null) }
    var jishoMsg by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    fun say(text: String) { service()?.let { svc -> svc.scope.launch { svc.speech.speak(listOf(Say(text, false)), played = true) } } }
    fun lookUp() {
        jishoMsg = "Looking up…"; jisho = null
        scope.launch {
            Jisho.search(c.word).onSuccess { jisho = it; jishoMsg = if (it.isEmpty()) "Jisho has no entry for ${c.word}." else "" }
                .onFailure { jishoMsg = "Couldn't reach Jisho: ${it.message}" }
        }
    }

    Column(Modifier.verticalScroll(rememberScrollState())) {
        TextButton(onClick = onDone, icon = KIcons.Back, modifier = Modifier.padding(top = K.s8)) { Text("Flashcards") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(c.word, fontSize = 32.sp, lineHeight = 40.sp)
                Text(c.wordReading, style = MaterialTheme.typography.bodyMedium, color = K.TextMuted)
            }
            IconAction(KIcons.Play, "Hear the word", { say(c.word) })
        }
        if (card.exported) Hint("Already in AnkiDroid. Changes here only matter if you send it again.", Modifier.padding(top = K.s4))

        // Quick tools
        Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s12)) {
            OutlinedButton(onClick = { lookUp() }, loading = jishoMsg == "Looking up…", icon = KIcons.Search) { Text("Check on Jisho") }
            TextButton(onClick = {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Jisho.pageUrl(c.word)))) }
            }) { Text("Open jisho.org") }
        }
        if (jishoMsg.isNotEmpty() && jishoMsg != "Looking up…") Hint(jishoMsg, Modifier.padding(top = K.s4))
        jisho?.let { list ->
            for (e in list.take(3)) Panel(Modifier.padding(top = K.s8)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(e.word, fontSize = 18.sp)
                    Text(e.reading, style = MaterialTheme.typography.bodySmall, color = K.TextMuted)
                    if (e.jlpt.isNotEmpty()) Text(e.jlpt, style = MaterialTheme.typography.labelSmall, color = K.AccentText)
                    if (e.common) Text("common", style = MaterialTheme.typography.labelSmall, color = K.Green)
                }
                if (e.partOfSpeech.isNotEmpty()) Hint(e.partOfSpeech)
                e.meanings.forEachIndexed { i, m ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}. $m", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { c = c.copy(wordMeaning = m); version++ }) { Text("Use") }
                    }
                }
                if (e.reading.isNotEmpty() && e.reading != c.wordReading) TextButton(onClick = {
                    c = c.copy(wordReading = e.reading, wordFurigana = furigana(c.word, e.reading)); version++
                }) { Text("Use the reading ${e.reading}") }
            }
        }

        // Fields
        androidx.compose.runtime.key(version) {
            Text("Word", style = MaterialTheme.typography.labelMedium, color = K.TextMuted, modifier = Modifier.padding(top = K.s24))
            TextSetting("Word", c.word) { c = c.copy(word = it) }
            TextSetting("Reading (kana)", c.wordReading) { c = c.copy(wordReading = it) }
            TextSetting("Word furigana", c.wordFurigana, "Anki's style: 漢字[かんじ]") { c = c.copy(wordFurigana = it) }
            TextButton(onClick = { c = c.copy(wordFurigana = furigana(c.word, c.wordReading)); version++ },
                enabled = c.wordReading.isNotBlank()) { Text("Make furigana from the reading") }
            TextSetting("Meaning", c.wordMeaning) { c = c.copy(wordMeaning = it) }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = K.s24)) {
                Text("Example sentence", style = MaterialTheme.typography.labelMedium, color = K.TextMuted, modifier = Modifier.weight(1f))
                if (c.sentence.isNotBlank()) IconAction(KIcons.Play, "Hear the sentence", { say(c.sentence) })
            }
            TextSetting("Sentence", c.sentence) { c = c.copy(sentence = it) }
            TextSetting("Sentence furigana", c.sentenceFurigana, "漢字[かんじ] style; a space before each kanji word.") {
                c = c.copy(sentenceFurigana = it)
            }
            TextSetting("Sentence meaning", c.sentenceMeaning) { c = c.copy(sentenceMeaning = it) }
        }

        PicturePicker(c, store) { c = it }

        Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s24)) {
            Button(onClick = { val saved = c; scope.launch { withContext(Dispatchers.IO) { store.updateCard(saved) }; onDone() } },
                enabled = c.word.isNotBlank()) { Text("Save changes") }
            OutlinedButton(onClick = {
                val cm = ctx.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("word", c.word))
            }) { Text("Copy word") }
            TextButton(onClick = onDone) { Text("Cancel") }
        }
        OutlinedButton(onClick = { confirmDelete = true }, danger = true, modifier = Modifier.padding(top = K.s12)) {
            Text("Delete this card")
        }
        Spacer(Modifier.height(K.s32))
    }

    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete ${card.word}?") },
        text = { Text(if (card.exported) "It stays in AnkiDroid; only this list forgets it." else "It won't be sent to Anki.") },
        confirmButton = { OutlinedButton(onClick = {
            confirmDelete = false
            scope.launch { withContext(Dispatchers.IO) { store.deleteCard(card.id) }; onDone() }
        }, danger = true) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

/** 食べる + たべる → 食[た]べる: kana shared at the end stay outside the brackets. Kana-only words stay as they are. */
fun furigana(word: String, reading: String): String {
    if (word.isBlank() || reading.isBlank() || word == reading || word.none { it.code in 0x4E00..0x9FFF || it == '々' }) return word
    var w = word.length; var r = reading.length
    while (w > 0 && r > 0 && word[w - 1] == reading[r - 1] && !(word[w - 1].code in 0x4E00..0x9FFF)) { w--; r-- }
    var s = 0
    while (s < w && s < r && word[s] == reading[s] && !(word[s].code in 0x4E00..0x9FFF)) s++
    if (w <= s || r <= s) return word
    return word.substring(0, s) + (if (s > 0) " " else "") + word.substring(s, w) + "[" + reading.substring(s, r) + "]" + word.substring(w)
}


/** The picture a card will send to Anki (its own choice, or Settings → Anki's), small. */
@Composable
private fun CardThumb(store: Store, c: Card, size: androidx.compose.ui.unit.Dp) {
    val ctx = LocalContext.current
    val def = com.kotobalens.Settings.get(ctx).ankiPicture
    val bmp by produceState<ImageBitmap?>(null, c.pic, c.webPic, c.photo, def) {
        value = withContext(Dispatchers.IO) { store.cardPicture(c, def)?.let { com.kotobalens.ui.Thumbs.load(ctx.applicationContext, it) } }
    }
    bmp?.let { Image(it, null, contentScale = ContentScale.Crop,
        modifier = Modifier.size(size).clip(K.control).border(1.dp, K.BorderSubtle, K.control)) }
}

/** A downloaded web picture's preview. */
@Composable
private fun UrlThumb(url: String, chosen: Boolean, onClick: () -> Unit) {
    val bmp by produceState<ImageBitmap?>(null, url) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val c = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 10_000; readTimeout = 15_000
                    setRequestProperty("User-Agent", "KotobaLens/2 (personal Japanese study app)")
                }
                c.inputStream.use { BitmapFactory.decodeStream(it) }?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(Modifier.size(76.dp).clip(K.control).border(if (chosen) 3.dp else 1.dp, if (chosen) K.Accent else K.BorderSubtle, K.control)
        .clickable(onClickLabel = "Use this picture") { onClick() }, contentAlignment = Alignment.Center) {
        bmp?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.size(76.dp)) }
            ?: androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = K.AccentText)
    }
}

/**
 * The card's picture for Anki: the moment it was made (the clip's photo), one from the web (Wikimedia Commons,
 * searched by the meaning; tap one of up to 4), or none. "As in Settings" follows Settings → Anki.
 */
@Composable
private fun PicturePicker(c: Card, store: Store, onChange: (Card) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val def = com.kotobalens.Settings.get(ctx).ankiPicture
    val names = mapOf("moment" to "The moment", "web" to "From the web", "none" to "No picture")
    var term by remember(c.id) { mutableStateOf(com.kotobalens.anki.WebPictures.searchTerm(c.wordMeaning)) }
    var found by remember(c.id) { mutableStateOf<List<com.kotobalens.anki.WebPictures.Found>?>(null) }
    var msg by remember(c.id) { mutableStateOf("") }
    var picked by remember(c.id) { mutableStateOf("") }
    fun find() {
        if (term.isBlank()) { msg = "Type what to search for (in English)."; return }
        msg = "Searching…"; found = null
        scope.launch {
            com.kotobalens.anki.WebPictures.search(term.trim()).onSuccess {
                found = it; msg = if (it.isEmpty()) "No pictures for \"$term\". Try a simpler word, or keep the moment." else ""
            }.onFailure { msg = "Couldn't reach Wikimedia: ${it.message}" }
        }
    }
    val mode = c.pic.ifBlank { def }
    Text("Picture for Anki", style = MaterialTheme.typography.labelMedium, color = K.TextMuted,
        modifier = Modifier.padding(top = K.s24))
    Choice("", listOf("" to "As in Settings (${names[def]})", "moment" to "The moment", "web" to "From the web",
        "none" to "No picture"), c.pic) { v ->
        onChange(c.copy(pic = v))
        if ((v.ifBlank { def }) == "web" && found == null) find()
    }
    when (mode) {
        "moment" -> if (store.photoFile(c.photo) != null) Thumb(store, c.photo, 120.dp)
            else Hint("This card has no photo from the moment.")
        "web" -> {
            store.webPicFile(c.webPic)?.let { Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(K.s12)) { CardThumb(store, c.copy(pic = "web"), 120.dp); Hint("Chosen") } }
                ?: Hint("None chosen yet: the first match is used when the card is sent.")
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = K.s8)) {
                OutlinedTextField(term, { term = it }, singleLine = true, colors = fieldColors(),
                    label = { Text("Search (English)") }, modifier = Modifier.weight(1f))
                TextButton(onClick = { find() }) { Text("Find") }
            }
            if (msg.isNotEmpty()) Hint(msg, Modifier.padding(top = K.s4))
            found?.let { list ->
                Row(horizontalArrangement = Arrangement.spacedBy(K.s8), modifier = Modifier.padding(top = K.s8)) {
                    for (f in list) UrlThumb(f.thumbUrl, picked == f.thumbUrl) {
                        picked = f.thumbUrl
                        msg = "Saving…"
                        scope.launch {
                            val name = "web_${c.id}_${System.currentTimeMillis() % 100000}." +
                                (if (f.thumbUrl.lowercase().contains(".png")) "png" else "jpg")
                            com.kotobalens.anki.WebPictures.download(f.thumbUrl, java.io.File(store.webPics, name))
                                .onSuccess {
                                    store.webPicFile(c.webPic)?.delete()
                                    onChange(c.copy(pic = "web", webPic = name)); msg = ""
                                }
                                .onFailure { msg = "Couldn't download it: ${it.message}" }
                        }
                    }
                }
                if (list.isNotEmpty()) Hint("From Wikimedia Commons: free to reuse. Tap one to use it.", Modifier.padding(top = K.s4))
            }
        }
        else -> Hint("This card is sent without a picture.")
    }
}
