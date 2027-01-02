# Changelog

What changed in each version, newest first. Version numbers match the releases on GitHub (`v2.0.N`, where N is the build number). To go back to an earlier version, see "Versions, and going back" in `README.md`.

## 2.0.164

The app and the clip changed: update the app first, then the clip.

**New**

- **Low battery warning.** At 15% and again at 5% the app says it out loud and shows a notification. It stays quiet (only the notification) while you're paused or not capturing. Needs the battery wires. The switch is in Settings, Fitted parts.
- **Full backup and restore**, in History, Photos and storage: history, photos, flashcards, memories, saved things, reminders, the diary, summaries and settings in one file, saved where you choose. Restoring only adds what isn't on the phone. Not in it: videos, your Gemini key, Wi-Fi passwords and the GitHub repository. The file isn't encrypted.

**Fixed on the clip**

- **Holding the button for 2 seconds pauses it also when the phone is away.** It only gave the error beep, and with a memory card in, it went on taking photos. Another hold resumes, but only after a pause made that way: if the phone had paused it, the first hold keeps it paused.
- **Photos from the card are deleted only when the app says it has them**, and are sent only once the app is listening. The first one after a reconnect could get lost.
- **A power cut costs only about the last 10 seconds of a video.** The card listed it as empty until the recording was finished, so an empty battery or a crash lost the whole file.
- **If the clip ever hangs, it restarts itself** after 5 minutes and says so in the log.
- If the camera stops giving pictures during a video, it is switched off and on, and the recording goes on in a new file. A new video never replaces an older one with the same name.
- A full memory card isn't mistaken for a missing one, and "Check microSD card now" notices a card that was taken out.
- Changing a speaker or battery setting, or installing the speech model, in the first 3 minutes after an update no longer brings the old version back. A running video is finished properly before such a restart.
- A device that connects over Bluetooth but never pairs is disconnected after a minute; it kept your phone out and the clip awake.
- Less work for the clip's memory while recording, and fewer camera restarts when memory is short. Wi-Fi problems are logged with their real reason.

**Fixed in the app**

- **A photo taken while the phone was away is kept when there is no sentence for it** (no internet, or the free calls are used up).
- The word "null" could be said, shown or saved when the AI left something empty.
- Japanese mode doesn't say much the same sentence again when nothing changed, unless it's time for "Speak at least every".
- A question asked while paused doesn't send the last photo from before the pause.
- Leaving the app pauses a clip video (its sound went on) and stops the live view, unless you're recording it on the phone.
- "Make 720p" keeps the clip's file if you had downloaded it yourself.
- Deleting history also deletes the summaries of those days, and web pictures of deleted flashcards go after a day. The automatic clean-up of old history keeps summaries.

## 2.0.161

Only the clip changed.

- **Much faster video downloads when the connection isn't perfect.** The clip shares one antenna between Wi-Fi and Bluetooth, so some packets get lost on the way. After each lost one it waited a second or more, and then started again slowly. It now notices within a fraction of a second, sends that packet again and keeps going. In tests against a link that loses 5% of the packets, a download went from about 0.1 to 1.6 MB/s. Watching a video straight from the clip uses the same connections.
- It also watches its own memory while sending, and holds back when there is little left or a recording is running.
- After a download the activity log says how fast it was, how many packets were sent again and how good the signal was.

## 2.0.160

The app, the watch app and the clip all changed: update the app first, then the clip. This is the result of a review of all the code.

**Privacy and security**

- **Private places** say so on Home, and in a notification, when they can't work (Location off or not allowed). Their pause survives a restart, and ends when you remove the last place.
- **The log you share leaves out** what you said, memories, reminders, places and network names.
- Text in a photo is never taken as an instruction to the AI. Wi-Fi passwords use the password keyboard. Blur faces says that it doesn't cover videos.

**The clip**

- The card can be pulled out during a recording, a download or a list without hanging the clip.
- Speech on the clip's speaker can be stopped, and the clip keeps working while it talks.
- Stopping a recording or the wake word no longer holds up everything else for up to 20 seconds.
- Photos waiting on the card aren't forgotten when the card can't be read for a moment.
- A speech model install gives up when the phone is gone, and says if the old model was already erased.

**Updates**

- Every way to update the clip waits for a recording or download to finish, also "Earlier versions". An update stops at once when the clip reports an error.
- An app update goes straight to storage instead of through memory.

**The app**

- **The diary saves as you type**, "Write again" asks before it replaces what you wrote, and after a check you still see your own version.
- Summaries, the diary, the recap and sending cards to Anki go on when you leave the screen.
- The assistant answers in a voice for the language you spoke, if the phone has one.
- Rest and away times are kept as you type them (they were cut to 120 or 240 minutes without a word).
- Bluetooth switched off and on again reconnects at once. Without the Bluetooth permission the app says what's missing instead of crashing.
- The widget, the earbuds and the watch say when the clip isn't connected.
- Adding a video from the phone never replaces one with the same name. A video that couldn't be made says so.
- Recording from the live view says when the storage is full, and ends before 2 GB. A stuck time-lapse gives up.
- "Whole day" includes its last minute. ZIP files and the Gallery keep both of two photos from the same second.
- Clip Wi-Fi says whether Location isn't allowed, is off, or the clip isn't connected, with a button for each.
- Gemini's voice keeps to the "most AI calls a day" limit, and "Reset these" asks first.
- Errors in background jobs are logged instead of closing the app.

**Faster**

- Learn and the search only read the days that changed. Long lists and the log only draw what's in view.
- The watch's screen stays on only while it listens or talks.

## 2.0.159

Only the app changed.

- **New app icon**, on the phone and the watch: a camera lens drawn from sound bars, on black. The themed (one-colour) icon matches it.
- **New notification icon.** The small icon in the status bar is a simpler version of the same drawing, so it stays clear at that size.

## 2.0.158

Only the app changed.

- **Updates on Home.** The app looks for a new version when you open it. If there is one, Home shows a card with an Update button: first for the app, then for the clip. It goes away when both have it.
- After a clip update the card asks you to leave the clip on for about 3 minutes, until it has kept the new version. If it was switched off too soon and went back to the old one, the card says so.

## 2.0.157

Only the app changed.

- **Downloads finish.** With a video open (even paused), a download could stop near the end for good, at "0.0 MB/s". The parts that were put aside for the video were never fetched. A paused video no longer slows a download down either.
- **Downloaded videos are in your Gallery.** "Download" now also makes a 720p video in Movies/Kotoba Lens. Before, it only kept the clip's own file inside the app, where no other app can see it. That file is still kept.
- A download that is stopped, or loses the clip, goes on from where it was, not from up to 8 MB earlier. It keeps trying for a minute without any answer (it used to give up sooner) and says "waiting for the clip" meanwhile.
- A video that finishes downloading while you watch it goes on from the phone's copy.
- "Started recording video" is only said once the clip is recording. If it can't, the app says so.
- Deleting a video from the phone asks first.

## 2.0.156

Only the app changed. If the clip is older than 2.0.154, update it too: that version makes videos start again.

- **Stop recording on Home.** While the clip records a video, Home says so at the top, with a button to stop it. It goes away when the clip has stopped, and doesn't show if the recording never started.
- **Newest first on Home.** In the box under Ask, the latest thing you said or did is now at the top.

## 2.0.155

Only the app changed.

- **Delete from the clip after downloading** is now also a switch at the top of the clip's files, and works for photos and other files as well as videos. A file is deleted only once all of it is on the phone. If the clip is still busy with it, the app tries a few more times and tells you if it couldn't.
- A video that was already on the phone is deleted from the clip too when you download it again with the switch on.

## 2.0.154

**Update the clip.** Fixes a fault that came with 2.0.152.

- **Recording a video starts again.** On 2.0.152 and 2.0.153 it could fail with "couldn't start the card writer (memory)": the new file server kept 16 KB of the clip's small fast memory all the time. It now holds it only while a file is being sent, and gives most of it back when a recording starts.
- Recording itself needs about 8 KB less of that memory, which also leaves more for Bluetooth and Wi-Fi during a video.
- When a video can't start, the app no longer guesses that the card is missing.

## 2.0.153

**Update both the app and the clip.** These are new camera settings and can be tried one by one: nothing about the recording on the card changes that can't be set back.

**On the phone,** when it makes a 720p video (Clip → Video → Better video, all on to begin with):

- **Steady picture:** takes the shake out of walking, and straightens the wobble that a fast turn gives. It cuts off a little of the edges; Strong cuts off more. Real turns of the head are followed.
- **Less grain:** each picture is blended with what the ones before it showed of the same things. Things that move aren't smeared.
- **Better colours:** contrast, brightness and white balance, changing slowly. Brightness that jumps from picture to picture is evened out.
- **Clearer speech:** less rumble and background noise, and quiet voices are brought up.
- Finer sharpening, and a higher bitrate, so the files are up to about a third bigger. If a phone can't do any of this, the video is made the old way.

**On the clip** (OV3660 camera):

- **No more dark bands under lamps.** The camera now exposes for whole flashes of the lamps. 50 or 60 Hz is set by the country you're in, or choose it under Lamp flicker.
- **Light:** Normal, Indoor (brighter and less grainy, 25 to 30 pictures a second) or Fast movement (less blur, darker indoors).
- **Two faster 1280×720 sizes:** 25 pictures a second with a slightly closer view, and 30 for a wide lens. The full-view 1280×720 went from about 17 to 20.
- The camera does less noise removal and sharpening of its own while "Less grain" is on, so more fine texture reaches the phone.
- Normal and Best quality are a little better than before. If the card falls behind, the clip lowers the quality for a moment instead of skipping pictures.

## 2.0.152

**Update both the app and the clip.** With an older clip, downloads and watching work the old, slow way.

- **Watching a clip video starts in a few seconds.** It used to wait for the whole file. Now the phone fetches only the part you are at, so you can jump anywhere without waiting for what's before it. If the Wi-Fi is slower than the video, the preview leaves out some pictures instead of stopping; the sound is complete.
- **Faster downloads.** The clip has a new file server that sends a file over several connections at once, and the phone keeps its own Wi-Fi awake meanwhile. A download that stops goes on with only the parts that are missing.
- **A download queue.** Files on the clip and Clip → Video show everything that is downloading, waiting or being made: how far, how fast, the time left, and "2 of 5". Each has its own stop button, a failed one can be tried again, and the notification shows the same.
- **Select** in the clip's files picks several to download or delete together.
- Files download while a 720p video is being made, instead of waiting for it. The clip stays on Wi-Fi until the queue is through, also when you leave the screen.
- The clip's files can be looked through during a download.

## 2.0.151

**Update both the app and the clip** (with an older clip, only its videos are shown).

- **Files on the clip:** a file explorer for the clip's memory card, in History → Photos and storage, Settings → History and photos, and Clip → Video. It opens on the videos, with a small picture of each; the other folders are a tap away.
- **Watch clip videos in the app,** with sound. They start playing while they come over Wi-Fi, and stay on the phone for the next time.
- Save any file to the phone, or delete it from the card. (Photos waiting to be sent can't be deleted there: the clip sends them by itself.)
- **"Listening" shows at once** after the wake word. It could come seconds late, after you had finished speaking, when the clip was busy taking a photo.
- **A Gemini request that hangs is given up sooner:** 15 to 30 seconds instead of 60, and a spoken one is asked once more. Everything you said after it used to wait behind it.
- Without a card it says so. The clip now also notices when the card was taken out while in use, instead of showing an empty list.

## 2.0.150

- Removed the wake word Sophia. If you had chosen it, the clip goes back to Hi ESP. The speech model doesn't need installing again.
- The clip hears its wake word right after the phone reconnects, without the 2 second wait that came with 2.0.149.

## 2.0.149

**Update both the app and the clip.**

- **Heard from further away.** The microphone's gain now rises in a quiet room, ready for a voice across the table; before, it could stay low until something loud enough was heard. A near voice is turned down by itself, so it isn't distorted. The microphone's constant offset is taken out first.
- Talk and spoken answers are recorded at the same level as "Hi ESP". They were very quiet.
- **Yes or no answers stop when you stop speaking**, instead of always recording 5 seconds.
- **Choose the wake word**: Settings → Asking and wake word. Hi ESP, Alexa, Jarvis, Computer, Hey Willow, Mycroft or Sophia. Other words than Hi ESP need the new speech model once: tap Install the speech model there, with the clip on Wi-Fi.
- While the phone is away, the clip stops listening for its wake word until the phone is back, which saves battery.
- Fixed: saying the wake word while the last recording was still being sent could damage that recording.
- Inside: listening has one state instead of many flags, and one place controls recordings.

## 2.0.148

**Update both the app and the clip.**

- **Smarter end of speech (test, off by default):** Settings → Listening. Espressif's neural detector decides when you've stopped talking after "Hi ESP", instead of loudness. To use it, switch it on, then tap Install the speech model below it (needs the clip on Wi-Fi). Switch it off to go back.
- The phone buzzes when the clip hears "Hi ESP" (switch in the same place).
- Fixed: a short command said while the clip was busy could end with a false "microphone is busy" beep.
- Fixed: an interrupted speech model transfer could leave a half-written model that crashed voice.
- The log notes once, after about a minute of listening, how long the wake word takes to process. Nothing else changes.

## 2.0.147

- Connecting no longer starts capturing: you start it. A Bluetooth drop of under a minute carries on as before.
- The notification shows Pause and Start/Stop capturing only while the clip is connected.
- App only: the clip's firmware is the same as 2.0.146.

## 2.0.146

**Security update: install it on the clip.**

- Tighter Bluetooth pairing: only your paired phone, or a new one while you hold the pairing button, can use the clip. If your phone ever forgets the clip, hold the clip's button about 6 s to pair again.
- A new video key every time the clip joins Wi-Fi.

## 2.0.144
- **"Hi ESP" stops recording when you stop speaking, and doesn't cut you off at 5 seconds.** With the room's sound boosted, ordinary speech often didn't count as speech, so every recording ran a fixed 5 s: short questions waited, long ones lost their last words. Needs the clip's firmware update.
- **Choose how fast Japanese is spoken**: Settings → Voice and sound → Speed, with a button to hear it. English has its own speed. It works for the phone's voice and Gemini's, and "say it slowly" is now slower in the phone's voice too.
- The log now shows when a timer's alarm is set, when it arrives, and if its notification can't be shown.

## 2.0.142
- **Timers and reminders by voice.** "Set a timer for 10 minutes", "Remind me tomorrow at 9 to buy milk", "every weekday at 8", "add 5 minutes to the timer", "what reminders do I have?", "cancel the pasta timer". They go off with the app closed, are said out loud up to 4 times until you answer (press the clip twice, or say "Hi ESP, done"), and one you miss stays as a notification.
- **You always hear whether it worked.** Everything it adds is saved first, read back from the phone and then said: "Reminder set for today at 6 PM: call Dana." If anything goes wrong you hear that nothing was added. If you can't be reached by voice (a call, the volume off), the same words come as a notification.
- **"Remember where I put this"** takes a photo and saves the place. Ask "where are my keys?" later.
- **Ask your history.** "What was that restaurant sign yesterday?" searches everything the clip has seen and shows the photo. History has a search box too.
- **Calendar.** "What's on tomorrow?" reads it out; "add dentist on Thursday at 3" asks for a yes first (said, or tapped), says if you already have something then, and says when it's in. What's in your calendar is never sent to the AI. Allow it on the new Agenda tab.
- **"Cancel that"** undoes the last thing it added.
- **A new look.** Every screen is redesigned: one clear action at a time, settings in plain groups with a search box, much less text, and new light and dark colours. New Agenda tab; Settings moved to the gear at the top.
- A voice question after a slow answer says "Still working on it", and a recording that never arrives from the clip is said out loud instead of only shown.
- Fixed: the phone's own voice could stay silent after Android updated or restarted it. Gemini taking too long was shown as "No internet connection".
- The clip's firmware is the same as 2.0.141.

## 2.0.141
- **Pause, Talk and "Hi ESP" now silence a sentence that's still being made.** They only stopped speech that was already playing, so a sentence could start a few seconds after you paused, or over your question. Automatic sentences also stay quiet while you're talking.
- **Privacy: nothing is saved while paused.** With "Keep every photo" on, a photo that arrived while paused (one already on its way, or a press of the clip's button) was still saved. A press while paused now gives the paused beep.
- **Private places work as described.** The automatic pause could resume inside a private place on an old location, undo your own Resume in the app after 2 minutes, or lift a pause you had made yourself when you left. Your own choice now wins, from the app, notification, watch or earbuds as well as the clip.
- **The assistant knows the date and time**, and follows on from what you asked in the last 10 minutes even if automatic sentences came in between.
- **Memories are no longer forgotten.** Only the latest 40 were used, and older ones were silently left out. Questions now use up to 200, each with the day it was saved. The typed Ask box uses them too (it had none).
- **The recap, journal and day summary have room for the whole answer.** A long day could be cut off, and showed "The answer couldn't be read".
- **Google Search being refused no longer uses up the model.** Search has its own free allowance, and some models have none; when it's refused the question is answered without it, instead of the model being marked as used up for the day.
- **Usage counts are right.** Tries without internet and requests Google turned away were counted as used, which slowed automatic sentences for the rest of the day.
- **Notification:** its Pause/Resume button and battery follow every change (a pause on the clip, or while the clip isn't connected, left it wrong).
- **While the app runs for days:** old history is deleted every day and your Anki words are re-read every 6 hours. Both only happened when the app started.
- Fixed: the Talk box could stay on "Understanding what you said…" when no recording arrived.
- Fixed: a crash in History and Last hour when two lines had the same time. A card photo the clip sends twice is only added once.
- Fixed: cards already sent to Anki weren't marked as sent if AnkiDroid stopped part way.
- **Watch:** shows when the phone app has disconnected (it kept saying "Connected"), and says so if a button press can't reach the phone.
- **Clip:** after 25 days without a restart the pairing window could open again by itself; it can't now. A damaged photo on the microSD card no longer blocks the ones behind it: it's moved to the card's main folder. Needs the new clip firmware.

## 2.0.137
- Build only: "Publish as a test release" on the Actions page puts test firmware under Show earlier versions. The app and firmware are the same as 2.0.136.

## 2.0.136
- **History: day summaries are shown formatted**, and new photos and sentences appear in History and Photos and storage straight away.

## 2.0.133
- Fixes from a full code audit (Bluetooth, video recording, updates, saved files and secrets), and the first release signed with the new key.

## 2.0.129
- **Asking always works like the assistant, in both modes.** "Hi ESP", Talk, the Ask box and 3 presses give a command or one plain answer. In Japanese mode the answer is in English, and any Japanese in it (a translation, "how do I say…") is said after it in a Japanese voice, with its reading in the Talk box and History. A spoken question no longer makes a flashcard by itself; cards come from sentences.
- **Practice only when you start it: Learn → Practice.** "Start a conversation" or "Check my pronunciation" (it says the last sentence; say it back for a score and a tip). While practice is open, Talk and 3 presses go to it, and Home says so with an End button. "Hi ESP" still asks as usual. Practice ends with End, or after 10 minutes without talking. The "Talk in conversations", "Pronunciation practice" and "How do I say…?" switches are gone; the buttons replace them. An open quiz question still takes Talk and 3 presses as its answer.
- **Home puts immersion first.** The last sentence now has its words under it (tap to hear one, then add it to flashcards or send it to Anki) and a ▶ button. Talk, the Talk box and the Ask box moved into one Ask card further down.
- **Settings regrouped:** Learning (level, Anki), Talking (new Listening page, and Speaking), The clip (camera, away, Wi-Fi, hardware, earbuds and watch), AI and privacy, App (look, battery, history, updates, advanced, tips). Listening has the "Hi ESP" switch and speech model install (moved from the Video screen, which now links to it), what you can say, Search and ask, and Summaries and memories (moved from AI).
- Fixed: Settings → Offline AI → Keep screen on only took effect after reopening the app.
- Fixed: in conversation practice, the suggested better phrasing was labelled "You".
- Fixed: a conversation whose first reply failed left Learn showing "Starting…"; deleting all talk history left practice open.
- Fixed: "Allow access to AnkiDroid first (button above)" in History, where there's no such button; it now says where the button is.

## 2.0.127
- **Fixed: the clip stopped joining Wi-Fi when the app couldn't see the phone's Wi-Fi name.** Android only tells apps which Wi-Fi the phone is on while Location is allowed, and an "Only this time" permission runs out when the app closes. Without the name the app sent the clip nothing. Now, when the phone is on Wi-Fi but the name is hidden, the clip tries the network it was last sent, or your only saved one. The Clip tab says Location isn't allowed, with an **Allow Location** button.
- **Connect, Retry and "Try again now" show what happened.** They used to try quietly. Now they show a spinner, then a plain result after a few seconds: connected (and to which network), still joining, wrong password, the phone can't reach the clip, the phone's network not saved, or Location not allowed.
- **The usage bars show the real limits of Gemini's voice models: about 10 a day, not 500.** Google's free tier for its speech models allows about 10 requests a day each. The app assumed 500, so the bars looked nearly empty when the models were already used up.
- **The app learns each model's real limit from Google.** When Google says a model is used up for today after N calls, the app keeps N as that model's daily limit (when lower), so Settings → AI shows how close you really are, even after Google changes its limits. The log says when it does this.
- **Gemini's voice is kept for what you play yourself.** A new choice under Settings → Voice: "Use Gemini's voice for: What I play myself / Everything". The default, "What I play myself", uses it for ▶ in History and Home's Last hour, repeat slowly and the card editor. Automatic sentences use the phone's voice, so the 10 a day last for when you're listening closely. A sentence played once in Gemini's voice is kept, so playing it again costs nothing.

## 2.0.123
- **Fixed: the clip's video list stayed on "Loading…", then "The clip didn't answer in time".** After the clip starts, it counts its card's free space once. On a big card that can take a minute or more, and the count holds the card the whole time. The 2.0.94 fix moved the count to the background, but the list still waited behind it, past the app's 40 s limit. The app also sent a new list request every time the clip's status changed, so requests queued up and all timed out. Now:
  - While the count runs, the clip answers at once with "checking the card". The app shows that and asks again every 5 seconds, and the list appears by itself.
  - The app sends one list request at a time.
  - The count runs once per start. Deleting a video or recording one keeps the free space up to date instead of counting again, and starting a video no longer waits for a count.
  - The log says how long the count took ("Card: … MB free, counted in … s").
  Needs the new clip firmware.

## 2.0.121
- **History: "Add to flashcards" and "Send to Anki now".** The old "Add as a flashcard" only added the word to the app's own list (Learn → flashcards), but it read as if it went to Anki. Now "Add to flashcards" says where the card went, and "Send to Anki now" puts it straight into AnkiDroid and says whether it worked.
- **Fixed: the video Picture size buttons didn't show the size you picked.** The setting changed, but the choice didn't redraw.
- **The update progress (downloading 45%…) shows right under the Install buttons**, not after the list of changes.
- **The Activity log no longer fills with "Clip disconnected (status 147)".** That status means the clip didn't answer: it's off, in deep sleep or out of range, and the app keeps trying. It's now logged once, and when the clip answers again the log says after how many tries. Real disconnects still show, with a plain reason.

## 2.0.119
- **Choose each flashcard's picture: the moment, from the web, or none.** Open a card in Learn → Review and send cards to choose. "From the web" searches Wikimedia Commons by the word's meaning; the pictures are free to reuse and the search uses no Gemini allowance. Tap one of up to 4 pictures, or change the search word. Settings → Anki sets the default for new cards, which is the moment. With "From the web" and no picture picked, the first match is used when sending. The card list shows the picture each card will send.
- **Fixed: word cards from a sentence's breakdown had the wrong reading.** The card uses the dictionary form (飾る) but took the reading from the sentence's form (かざって). New sentences now include the dictionary form's reading. For older sentences the reading is left empty for you to fill in with "Check on Jisho", rather than being wrong.
- **Word cards now have furigana on the example sentence** (壁[かべ]に 絵[え]が 飾[かざ]って…), built from the sentence's word breakdown at no extra cost. Before, the plain sentence was used.
- **Card audio uses the phone's own voice**, so sending cards uses none of the Gemini voice allowance.
- **Sentences practise the words you struggle with in Anki.** Reading your deck now also finds weak words, using Anki's own search: answered Again in the last 7 or 14 days, forgotten 3 or more times, low ease, or (with FSRS) less than 85% likely to be remembered now. Up to 30 are kept, most recently failed first. Each automatic sentence offers the AI 3 of them, the ones used least today first, to use if one fits what's in view. A sentence that used one shows "practice: 飾る" in History. Learn → Options lists them with how often each came up today. Anki itself is only read, never changed.

## 2.0.117
- **Settings → AI and free allowance: usage today.** A section shows the day's AI calls against your safety limit, with a bar for each model. Each line shows calls today against its free allowance, calls in the last minute, and whether it's ready, busy for this minute (with how many seconds until it's free) or used up for today. Bars turn amber at 70% and red at 90%. Gemini's voice models are listed too when that voice is on. The section also shows when the allowance starts again in your own time, and refreshes every few seconds while open.

## 2.0.115
- **Fixed: "Hi ESP" always recorded the full 10 seconds.** The clip boosts the quiet microphone up to 16x, and that lifts a quiet room's hiss above the level it took for speech. So the room counted as speech, and the end of your question was never found. The clip now learns the room's background while it waits for "Hi ESP", and treats speech as clearly louder than that. A recording ends about 1 second after you stop talking. Needs the new clip firmware.
- **Fixed: spoken commands and questions weren't understood when Gemini was busy.** Two problems:
  - The free Gemini models answered "too many requests". The app then tried the Gemma models, which can't take speech at all, and retried each one 6 times. Speech now only goes to models that can hear it.
  - If those models are only busy for the current minute, the app waits for them (up to 35 s, shown in the Talk box) instead of giving up.
  The app also now reads Google's details to tell a per-minute limit from a used-up day. The message was identical for both, so a used-up day was being retried every minute.

## 2.0.113
- **Fixed: "Hi ESP" always said "Recording too short".** After "Hi ESP", the clip judged whether you were speaking against the microphone's raw level, which is too quiet on this clip. It also took its first moment of sound as "background", so speaking straight away never counted. It now measures speech at the same boosted level the wake word engine hears. Recording also starts the instant "Hi ESP" is heard, from the same sound, so "Hi ESP start recording" in one breath works and the start of your words isn't cut off. If it can't tell when you stopped, it sends 5 seconds rather than nothing. Only real silence is dropped. The log shows the loudest level when that happens. Your words are also sent to Gemini at that boosted level, not the very quiet raw one, and each recording logs its length and levels. Needs the new clip firmware.
- **Clip tab: the clip's Wi-Fi at a glance, with Connect and Retry.** A small Wi-Fi icon next to "Connected" shows the clip's Wi-Fi: green on, amber joining, red a problem, grey off. Under the Clip Wi-Fi switch, a line says which network it's on (or what's wrong), with these buttons:
  - **Connect to Wi-Fi** joins now and stays on for 10 minutes. If it can't, it says why: no saved network, the phone not on a saved network, or a wrong password.
  - **Disconnect** ends that early.
  - **Retry** appears when joining failed or the phone can't reach the clip.
  The network list in Settings is unchanged.

## 2.0.109
- **Fixed: the clip crashed and restarted when it heard "Hi ESP".** The crash came from resetting WakeNet after a wake-up, in a mode meant for WakeNet 10. The clip now uses the mode Espressif tests WakeNet 9 with, at the same strictness (threshold 0.63), and never resets it. After a recording or the clip's speaker, wake-ups are ignored for 2 seconds so it can't wake twice. Needs the new clip firmware.
- **Fixed: a successful speech model install said "Sending failed: Read timed out".** The app no longer waits for the rest of the clip's answer, since the clip restarts straight after answering.

## 2.0.107
- **"Hi ESP" replaces the "Kotoba …" voice commands.** The clip now listens only for Espressif's free "Hi ESP" wake word, using WakeNet. That model was trained on real recordings, has fewer false wake-ups, and needs about a quarter of the old engine's work and about 0.3 MB instead of 2.9 MB of memory. After "Hi ESP" and a short rising beep, say a command or a question. The clip stops recording when you stop speaking, and the phone works out what you meant. The commands are start/stop recording, pause/resume, look now and say that again. Anything else is answered through Where it plays and shown in the Talk box. It works during a video too, taking your words from the video's sound. It doesn't listen while the clip's own speaker plays, so it can't wake itself. Without the phone, "Hi ESP" gives the error beep, and the button does pause/resume and video. Install the new model from the Video screen (over Wi‑Fi, about 0.3 MB): it replaces the old one. Needs the new clip firmware and app.

## 2.0.105
- **Fixed: the clip kept making sentences in a room where nothing was happening, and never rested.** In dim light the camera keeps adjusting its exposure and colour, so each check looked different from the last. Each of those counted as a change, which also restarted the rest timer, so "Rest after nothing changes" never started. The clip now evens out the brightness of the two pictures before comparing them, and a change has to show on two checks in a row to count. Something moving or a new view is still noticed, about one check (4 s) later. Needs the new clip firmware.
- **Talk shows what it's doing, and what you said.** Tapping Talk now opens a small box under the sentence. It shows that the clip is recording (the button turns into Stop), then what it heard you say, so you can check it understood you, and the answer under it. If something goes wrong, it says what instead of doing nothing: no microphone, the clip not answering, no recording arriving, no internet or a Gemini error. The box is only for this session: it's gone when you open the app again, or 30 minutes after you last talked.
- **Tapping a word under a sentence says it aloud** (Home's Last hour and History), in the phone's own voice only, so it uses none of the Gemini allowance. Tapping it again while it's still being said does nothing, so quick taps never overlap or repeat; tapping another word switches to that one. Tapping the shown word again no longer hides its meaning.
- **Location is only used when the clip needs Wi-Fi, and only once per network.** The app looked up the phone's Wi-Fi name every 10 seconds, and Android counts each look as using your location, so Samsung's location indicator stayed on. The name is now looked up once when the phone joins a network and remembered while it stays there. It isn't looked up at all while nothing needs the clip on Wi-Fi (Send photos over Wi-Fi off and the Video screen not in use, or Clip Wi-Fi off).

## 2.0.100
- **Voice commands pause and resume capturing, with or without the phone.** With the phone connected, "Kotoba stop capturing Japanese" now pauses capturing (it used to stop it), and "Kotoba start capturing Japanese" resumes or starts it in Japanese mode. Without the phone, they pause and resume the clip's own photos, which wait on the microSD card. The clip's speaker plays four notes going up (photos on) or down (paused) so you know it heard you. The error beep means there's no microSD card to keep photos on. When the phone is back, the app follows what you chose on the clip instead of overriding it. The same goes for a button hold (2 s) made while the phone was away.
- **The clip keeps your "when to look" and "rest" settings through a restart.** They used to come back only once the phone reconnected, so after waking from deep sleep without the phone the clip used its defaults (resting after 5 minutes instead of your setting).

## 2.0.98
- **Voice commands: "Kotoba stop capturing Japanese" added, "Kotoba privacy on / off" removed.** "Kotoba start capturing Japanese" and "Kotoba stop capturing Japanese" now do what Home → Start capturing (in Japanese mode) and Stop capturing do. Both need the phone connected; without it the clip gives the error beep. Holding the button for 2 seconds still pauses and resumes. Needs the new clip firmware and the new app.
- **Fixed: Check for updates sometimes stopped working until the app was restarted.** Leaving the screen while a check was running left the button spinning and unusable, and after Disconnect the button (and the app's Install button) did nothing at all. Checks now finish whatever screen you're on and work without the clip connected. "Up to date" also shows when the last check ran, so a check that finds nothing new is visible.

## 2.0.96
- **Clip Wi-Fi: one setting.** The clip now joins the Wi-Fi your phone is on. The first time the phone is on a network the clip doesn't know, type its password once (Settings → The clip → Wi-Fi, or on the Video screen); after that the clip follows the phone on its own. When the phone is on mobile data it uses the phone's hotspot, if you've added it. The separate home Wi-Fi, hotspot and "the clip joins, for video" settings are gone; what you had entered is moved into the new list.
- **Fixed: the clip's Wi-Fi dropped for a moment when switching screens.** Opening or leaving the Video screen could move the clip between your hotspot and home Wi-Fi, or switch its Wi-Fi off and on. The network no longer depends on the screen, and after leaving the Video screen the clip stays on Wi-Fi for 10 minutes. A moment where Android doesn't say the network's name no longer turns the clip's Wi-Fi off.

## 2.0.94

- **The clip's video list no longer times out.** Working out the card's free space can take many seconds on a big card after the clip stopped uncleanly (a crash or a flat battery), and the list waited for it, so the app gave up with "Read timed out". The clip now counts free space in the background (when the card is found, and after a delete), and the list answers straight away. The app also waits longer, explains a timeout, and logs it; the clip logs a list that took more than 3 seconds.

## 2.0.92

- **Code reorganised, no change in behaviour.** The clip's firmware is now one file per job (Bluetooth, commands, button, camera, capture, card, Wi-Fi, audio, updates, power, diagnostics, video, voice) instead of one 1,600-line file, and the app's main file is split into one file per screen. Checked line by line: the same code, only moved.
- The clip's limits (settings text, status text, log lines, timeouts) now have names in config.h, and the clip logs a warning if the settings text is ever cut off or the status no longer fits one Bluetooth packet.

## 2.0.89

From the pre-release review, plus the voice commands log of 15 December.

- **Voice commands no longer run the clip out of memory.** The log showed the clip's ordinary memory falling to 8 KB once the speech engine was set up, until opening a file on the card failed and the clip restarted (and Wi-Fi dropped). The engine's many small allocations now go to the large memory chip while it's set up, and its sound buffer lives there too.
- **"Install the speech model" only appears when the model is missing or incomplete.** After a voice restart the message no longer sends you to reinstall it. The install keeps going if you leave the screen.
- **Privacy pause survives a restart:** the clip remembers it was paused, photos kept on its card wait while paused, and the app (not the clip) decides whether it's paused. Card photos that arrive while paused or not capturing are dropped.
- **Updates fail safe:** every download is size-checked, and the firmware and speech model need their published checksum to match, or nothing is installed.
- **New firmware is kept only after 3 minutes** connected to the phone; a firmware that crashes sooner goes back to the previous one by itself.
- Gemini key and GitHub token are stored encrypted (Android Keystore).
- Sturdier: damaged video indexes, Android 15's limit on long background video work, History loading off the main thread, speaker data bounds, the card mounted from one place only, safer stopping of voice commands.
- Behind the scenes: build versions pinned, tests for the protocol and parsers, and lint run before every release.

## 2.0.83

- **Photos while voice commands are on:** the camera now gets its memory before the speech engine takes its share, and stays set up while voice commands run. Before, with voice commands on, the camera often couldn't start, so capturing showed as on but no photos or sentences came.
- **Voice recognition:** acts on less certain matches (15% instead of 25%), adds the ri-CORD-ing way of saying "recording", and logs near-misses ("Maybe heard … too unsure, ignored"), so the log shows what it almost understood.

## 2.0.81

- **Wi-Fi no longer goes off and on when you open the Video screen.** Opening it (or "Try again") sent the clip its Wi-Fi name and password again, and the clip treated that as a new network: it disconnected and joined again. The clip now stays connected when the network is the same.
- **Camera after voice commands:** if the full-size camera doesn't fit in memory, the clip falls back to the normal size instead of failing, and a camera failure now logs how much memory was free and whether voice commands were on.

## 2.0.79

- **Switching voice commands on no longer drops the clip off Wi-Fi.** Voice commands now start fine (your log shows "Voice commands on"), but starting them raised the processor speed, and changing the speed while Wi-Fi is connected knocked Wi-Fi off for about 20 seconds. The clip now runs at full speed the whole time Wi-Fi is on and only changes speed while Wi-Fi is off.

## 2.0.77

- **Voice commands crash found and fixed.** The crash call chain showed Espressif's speech library looking for its "fst" part (the word list and phrase builder MultiNet 7 uses) and, not finding it, building a file path from nothing, which crashed. Our speech model package only had the MultiNet 7 part; Espressif's own tool adds "fst" too. The release's speech model now includes it.
- **Install the speech model over Wi-Fi:** Video → Voice commands shows **Install the speech model** when the clip needs it (missing, incomplete, or after a voice crash). The app downloads it from the release, sends it to the clip over Wi-Fi (about 2.8 MB), the clip writes it, reads it back and checks it, then restarts. No USB install needed any more.
- The clip now checks the speech model is complete before starting voice commands, and says so instead of crashing.

## 2.0.74

- **Crash reports include the call chain** (the addresses of the functions that led to the crash), and each release now carries firmware.elf, so a crash can be traced to the exact function. For the voice commands crash: it happens inside Espressif's speech library while creating the engine (in a text-length function, strlen), so the chain is needed to see why.

## 2.0.72

- **A much more useful activity log** (Settings → Advanced):
  - Kept in a file on the phone (two files of up to 1 MB), so it survives restarts and crashes; **Share log** sends it, **Clear** empties it. Shows the last 250 lines with dates; crashes and warnings in amber.
  - App: version, phone and Android version at each start; why Android last closed the app (crash, not responding, low memory, force stop…), with how much memory it used; app crashes with where they happened; Android asking the app to free memory.
  - Clip: an info line when it connects after a start (firmware, what started it, uptime, memory free and the lowest it's been, camera, card mode, battery, temperature, Wi-Fi) and a health line every 15 minutes; messages from while the phone was away (the last 30, with how long ago); why Bluetooth last dropped; Wi-Fi joins with signal strength and channel, and failures with the reason; camera start errors; low-memory warnings.
  - AI calls that fail (with Gemini's reason) or are slow; which voice was used and how long it took; Wi-Fi network choices; clip settings sent (what changed); clip updates (start, result, time); video downloads (size and speed) and where a video job failed.
- **Photo viewer:** no more rotating; pinch to zoom, drag and double-tap stay.

## 2.0.70

- **Same voice every time:** each Japanese sentence's Gemini voice is now kept on the phone (up to 60 MB, the least recently played dropped first), so playing it again from Home or History sounds exactly the same and uses no free voice calls. Before, every replay asked Gemini again, and when its free limit ran out the phone's own voice stood in, which sounds higher and quicker. The activity log now says when the phone's voice is used.

## 2.0.68

- **Clip updates start more reliably:** the app waits for the clip to reconnect if Bluetooth dropped during the download, turns the clip's Wi-Fi off for the update (Wi-Fi joining a network leaves Bluetooth little radio time) and back on after, and tries to start up to 4 times. The message says what went wrong if it still can't.

## 2.0.66

- **Voice commands text tidied:** a short description when off, and only the phrases and what they do while listening.

## 2.0.64

- **Voice commands crash fixed (we hope):** the clip's own report showed it crashed while creating the speech engine, before it had heard any sound. The engine is now set up inside the voice task, with a 32 KB stack in PSRAM, instead of on the main loop's 8 KB stack, which it most likely overflowed. If it still crashes, the report now includes the crash details (task and reason).

## 2.0.62

- **Resting when it's put down:** if the picture hasn't changed for 5 minutes (the clip is lying on a table or in a bag), the clip stops sending "nothing new" photos and looks only once every 10 minutes. As soon as the picture changes, or you press its button, it goes back to normal. Home and the notification show "resting". Both times are in Settings → Camera (0 turns resting off).
- **Long history no longer crashes the app:** the History tab is now a lazy list (only the rows on screen exist), and list photos are small copies decoded in the background, held in a fixed-size memory cache and saved as small files in the app's cache folder (at most 40 MB), the way image libraries like Glide and Coil do it. Before, every row decoded a large copy of its photo at once on the main thread, which ran out of memory on long ranges.
- "Speak at least every 0 seconds" now really means never (it sent a photo at every check).
- **Finding the voice commands crash:** the clip now notes how far voice commands got (loading the model, starting the engine, adding phrases, the microphone, recognising speech) and how much memory was free, and reports it with the restart reason a few seconds after the phone connects (before, the message was sent too early and lost). Voice commands are also held back after a crash at any point while listening, not only while starting.
- The voice listener runs at the main loop's priority with a bigger stack, so it can't hold up Bluetooth and Wi-Fi.

## 2.0.58

- **Voice commands restart loop fixed:** if the clip restarts while voice commands are starting, it no longer starts them again (and restarts again) on every boot. They stay held back until you turn the switch off and on, and the activity log says why the clip restarted (crash, freeze or low battery, with the crash details when the clip has them). Before starting, the clip now checks the speech model is really installed and that there's enough memory.
- **Wi-Fi keeps trying:** while the clip's Wi-Fi is wanted, the clip tries to join every 10 seconds when it isn't connected (straight away after a dropped connection), instead of giving up for 2 to 30 minutes. If the phone can't reach it, photos go over Bluetooth but Wi-Fi stays on for video, and the phone checks again every 10 seconds.
- **Videos on the card show up on Wi-Fi:** the clip's list looks for the card when it wasn't found earlier, instead of waiting for the 3-hour check.
- **640×360 and 480×270 show the full view:** they were cut from the middle of the picture; now they're the whole 16:9 view (the same as 1920×1080), just smaller.

## 2.0.56

- **Notification buttons match the Home screen:** Start capturing when connected but not capturing; Pause (or Resume) and Stop capturing while capturing; Disconnect (was Stop) always.

## 2.0.54

- **Flip vertically and Flip horizontally** replace the single Flip the picture switch (Settings → Camera, Video settings, live view). Both on is a half turn, the same as the old switch.
- **Smaller video sizes:** 640×360 and 480×270 (same wide view and about 35 fps as 960×540, much smaller files, steadier over weak Wi-Fi) and 640×480 (4:3). The list now runs from 1920×1080 down to 480×270.

## 2.0.52

- **Updates in one place:** the Clip tab and Settings → About and updates each show the app and the clip's firmware together, with one Check for updates and an Install button for each. A check in one place shows in the other.

## 2.0.50

- **Flip the picture** (Settings → Camera, the Video screen, and live view): for a camera board that sits the other way up. Turns photos and video round on the clip; kept on the clip.
- **Video picture size** (Video settings and live view): 960×540 at about 35 fps (the default, smoothest), 1024×768 (4:3, taller view) at about 28 fps, 1280×720 at about 17 fps, or 1920×1080 at about 17 fps. Live view switches at once; a recording uses the new size from the next one. Made videos keep their size: 720p for the first and third, 960×720 for 4:3, 1080p for 1080p.

## 2.0.48

- New voice command **"Kotoba start capturing Japanese"**: the same as Home → Start capturing, and it switches to Japanese mode. It needs the phone connected (the phone makes the sentences); without it the clip gives the error beep.

## 2.0.47

- When the phone can't reach the clip because **a VPN is on** (the key icon), the Video screen and the log now say so and how to fix it. A VPN carries all traffic, including to the clip on your own hotspot or Wi-Fi.

## 2.0.46

- **Connect and capture are separate.** Home has **Connect** (links the clip for updates, video and settings, with no automatic photos or sentences) and **Start capturing**. While capturing: Pause/Resume, **Stop capturing**, and **Disconnect**. A press of the clip's button still gets an answer when only connected, and resuming on the clip (hold 2 s, or "Kotoba privacy off") starts capturing. Opening the app connects and remembers whether you were capturing.
- **Video: "The clip joins, for video": the phone's hotspot (default) or home Wi-Fi.** On the hotspot setting the clip always joins the hotspot, even when the phone is also on a Wi-Fi network. Before, a phone on home Wi-Fi sent the clip there, where some routers keep devices apart.
- **Fixed: switches didn't change until you left the page and came back** (Settings pages, History and others).

## 2.0.44

- **History: the play button now plays and stops.** Press once to play; it shows a spinner while the voice is made, then a pause icon and "Playing…". Press again to stop, and the next press starts from the beginning. Pressing quickly no longer plays the sentence several times. If your media volume is all the way down, it tells you.
- **Home: Last hour.** Under Ask, what it said in the last hour (sentence and photo, newest first) in a box with its own scroll, so the page stays short. History is unchanged.
- **Enlarged photos zoom:** pinch to zoom, twist to rotate, drag to move, double-tap to zoom in or back.

## 2.0.40

- **History: tap a photo to see it big.** Tap anywhere outside the photo, or Back, to close it.

## 2.0.38

- **Fixed: the clip couldn't join the phone's hotspot (or a newly typed Wi-Fi).** The name and password were sent to the clip after every letter typed, so it tried half-typed networks, failed, and then waited 30 minutes. Now they're sent once you stop typing, and a new name or password is tried straight away.
- Clip Wi-Fi shows which network the clip is joining, and says what to check when it fails. **Try again now** retries at once; on the Video screen it also retries by itself after 2 minutes instead of 30.
- An old "the phone can't reach the clip" message no longer stays on screen.

## 2.0.37

- **Assistant mode is now a general smart-glasses assistant**, separate from Japanese practice. It tells you what things are, reads and translates text (every language treated the same), answers questions in the language you speak, and remembers what you tell it, all in plain English. No Japanese sentences, readings, flashcards, quiz or conversation practice, and Japanese only comes up when it's in front of you or you ask. Its prompts were rewritten from scratch (no more "Japanese learner").
- In assistant mode the Learn tab, the Japanese level and Anki settings and the Journal are hidden, and the home screen widget and the watch show the answer itself.
- The two modes are now called **Japanese** and **Assistant**.

## 2.0.34

- **"Which time" is now a scroll wheel** like the clock app's (Photos and storage, and History): spin it and it settles on one choice in the middle band, with a light tick for each step. Tap an option to spin straight to it.

## 2.0.31

- New voice commands: **"Kotoba privacy on"** pauses taking photos and **"Kotoba privacy off"** resumes, like holding the button for 2 seconds. A video that's recording keeps going. Both British and American "privacy" work.
- A pause or resume made on the clip (button or voice) now wins over the location privacy pause: inside a private place, it doesn't undo your choice until you leave.

## 2.0.30

- Voice commands are now only **"Kotoba start recording"** and **"Kotoba stop recording"**. The name in front keeps everyday talk from starting or stopping a video. Both ways of saying Kotoba (ko-TO-buh, ko-TO-bah) work.

## 2.0.29

- **Voice commands on the clip.** Say "start video" or "stop video" ("start recording" and "stop recording" work too) and the clip starts or stops recording. The words are recognised on the clip itself with Espressif's MultiNet 7 English model: no phone, no internet. Switch it on in Video → Voice commands; the clip keeps listening after the phone leaves, stays awake at full speed while it's on, and listens through the video's own microphone during a recording. **Needs a one-time USB install** of firmware-full.bin (new flash layout with a 3 MB model partition; see the guide). Until then everything else works and the app says what's missing. 4 presses of the button still start and stop video.
- **Delete from the clip after downloading** (Video settings): once a video is fully on the phone (its size checked), it's deleted from the clip's card. The phone then keeps the AVI.
- The clip's video list marks each video **Downloaded** or **Not downloaded**, with a count.
- **Smooth 60 fps is no longer a default**: Make 720p asks each time, As filmed or Smooth 60 fps.
- **Live view: Upscale to the screen** switch. Off shows the picture at its own size, pixel for pixel.
- **Clip Wi-Fi** switch (Clip tab and Video screen): off keeps the clip off Wi-Fi entirely.
- Removed the clip's browser page. The app still uses Wi-Fi for the list, downloads and live view.

## 2.0.25

- **Video.** A new Video screen (Clip tab → Open Video):
  - **Record on the clip's microSD card:** 960×540 at about 35 frames a second with sound, as AVI files, a new file every 10 minutes. Start and stop from the app or with **4 presses** of the clip's button (works without the phone too). The OV3660 camera's normal 1280×720 mode reads the whole 1080p area of the sensor and manages only about 17 fps; the clip instead uses the sensor's binned mode, which keeps the full wide view at about twice the frame rate. An OV5640 camera records true 1280×720 at about 25 fps.
  - **Make 720p:** the phone downloads a recording over Wi-Fi and turns it into a 1280×720 H.264 MP4 with AAC sound in Movies/Kotoba Lens, scaled up on the GPU with sharp bicubic scaling and gentle edge-aware sharpening.
  - **Smooth 60 fps (AI frames):** optional frame generation with RIFE 4.6 on the phone's GPU (ncnn, Vulkan). It skips made-up frames across cuts and very fast turns, where they would smear.
  - **Watch live** over Wi-Fi, scaled up to the screen, with **Record on phone**.
  - **The clip's own web page** (port 81) for any browser on the same Wi-Fi: live view, download and delete. The link carries a password; "New link" changes it.
  - Away from home, the clip can join the **phone's hotspot** (set it to 2.4 GHz).
- The clip's microSD card now runs in the faster SD_MMC mode (about twice SPI's speed), falling back to SPI for cards that need it.
- A press while video is running sends the newest video frame as the photo, so describing still works while recording.

## 2.0.21

- **Fixed: the Kotoba Lens notification jumping around.** It now keeps one fixed place in the notification shade, updates silently and only when its text changes, and no longer re-expands itself.
- **Fixed: a stuck "Off" notification after pressing Stop.** Stopping now removes the notification every time, and Stop never briefly starts the service when it isn't running.
- The notification says "Bluetooth is off" instead of "Off" while running with Bluetooth off, and shows the real status after Pause/Resume.

## 2.0.20

- App icon and logo: no corner glow; the glasses and the name are centred as one block.

## 2.0.19

- Matte app icon and logo: the glows are gone and the corner light is much softer.

## 2.0.18

- Simpler app icon and logo: no corner brackets around the glasses, no speech bubble, no lines beside LENS.

## 2.0.17

- **New app icon and logo**, rebuilt from the approved design as vector geometry: the glasses with the camera clip, the pagoda in the right lens, the speech bubble, and KOTOBA LENS in Michroma and Lexend Exa. The blue corner lighting is fitted to the design by least squares (`design/logo/fit_backdrop.py`). The themed (one-colour) icon and the notification icon stay flat.

## 2.0.16

- First geometric logo and app icon.

## 2.0.15

- **Settings > Tips:** a guided tour of every feature, with Show me buttons.
- Settings keeps your place when you come back from a page.

## 2.0.14

- History: time ranges for sentences; a day picker for the journal and summary.

## 2.0.13

- **Flashcards:** To send and Sent to Anki kept apart; choose which to send, edit before sending, check words on Jisho, delete with Undo.
- **Time ranges everywhere:** last 10 minutes to last month, or any date and time range.

## 2.0.12

- **Dark theme, now the default** (Settings > Appearance: Dark, Light, or the phone's setting). Designed for dark, not inverted.
- **Settings reorganised:** a short overview of groups, most-used first, each showing its current value; every group on its own screen; Find a setting opens the right one.
- **Things moved to where they belong:** Home shows only status, the last sentence, the mode and Ask. The Clip tab is a device page (status, microSD check, button guide, firmware, pairing, Forget last with a confirmation). App updates, offline AI and background use moved into Settings. History has Sentences, Journal, Summary and Memories tabs. Learn has its main switch on top and options at the bottom.
- Back steps out one level, then to Home.

## 2.0.11

- **Redesign:** calm theme with a blue accent, Inter type, line icons instead of emoji, one main button per screen, clear empty and loading states; restyled widget and watch app.

## 2.0.10

- **Wi-Fi photos at home** (optional): on your home Wi-Fi the clip sends full-size photos (up to 2048×1536) over Wi-Fi; Bluetooth everywhere else.
- **Photos, time-lapses and storage** (History tab): pick photos, an hour, a day, a week or everything, then save them to the Gallery, save a ZIP backup, make a time-lapse video, or delete photos, talk history and sentences separately.
- **Compress old photos:** photos older than 7 days made smaller, each only once, by button or daily.
- **Keep every photo** setting, for smoother time-lapses.
- **microSD card:** the clip looks for a card when the phone connects and every 3 hours; new "Check microSD card now" button on the Clip tab.
- **Free allowance:** 10% kept spare instead of 20%, so more automatic sentences.

## 2.0.9

- **Home screen widget** (optional): the last sentence with Look, Repeat and Pause buttons.
- **Privacy:** the clip pauses by itself in places you mark, and resumes when you leave. Faces can be blurred on the phone before photos are sent or saved.
- **Journal:** a daily diary in Japanese at your level, which you can rewrite and have checked.
- **Watch app** for Galaxy Watch: the current sentence, its reading and meaning, and buttons like the clip's. Installed separately (KotobaLens-watch.apk).

## 2.0.8

- **Free allowance:** see what's left per model, pace automatic sentences so they last the day, and choose between switching models (most calls) or one model only (same style, slower).
- **Use my Anki progress:** sentences are built from the words you've studied in your Kaishi deck, plus at most one new word.
- **Conversation practice** (with an on/off switch): talking to the clip becomes a chat in Japanese with gentle corrections; replies can also be typed.
- **Word breakdown:** tap a sentence in History to see its words, and add any of them as a flashcard.
- **Progress:** today's numbers, a 7-day chart and a daily goal. Streaks are optional.
- **Earbud controls:** choose what each Galaxy Buds pinch gesture does.

## 2.0.7

- **Sharper photos** (optional): the clip takes 3 photos and sends the sharpest.
- **microSD card** (optional): the clip keeps taking photos while the phone is away and sends them when it's back. It works the same as before without a card, and a card can be added or removed at any time.

## 2.0.6

- Changes to the README or this changelog alone no longer start a new build.

## 2.0.5

- **Narration describes the scene when you're not doing anything in particular.** While walking, waiting or looking around, the sentence is now about one concrete, noticeable thing: a big green tree, how busy the street is, the weather, the light or the season. It's no longer a vague label like 「道です。」. Each level has its own example sentences, so the length and grammar match the level chosen in the app. Full assistant mode follows the same rule for its Japanese sentence.
- **Each release now lists what changed** since the one before, taken from these change descriptions.
- **Older versions in the app.** The Clip tab can list recent releases and put an earlier firmware back on the clip.
- New README and this changelog.

## 2.0.4 — first release

- Clip firmware: Bluetooth link to the phone, change detection, button gestures, microphone, optional speaker and battery level, and safe wireless updates (checked with its own SHA-256 code, because ESP32 core 4.0 no longer includes the mbedtls one).
- Android app: narration and full assistant modes, Gemini models and voices with free-tier fallback, the phone's own voice as a backup, summaries and memories, search and ask, Japanese practice, Kaishi 1.5k flashcards for AnkiDroid, offline mode, and updates from GitHub.
- Builds 1 to 3 failed and were fixed, so they have no release.
