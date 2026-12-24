// =====================================================================
//  "Hi ESP": hands-free questions and commands
//
//  The clip listens for Espressif's free "Hi ESP" wake word with WakeNet 9
//  (model wn9_hiesp, trained on real recordings; about 0.3 MB, and about a
//  quarter of the work of the old MultiNet command engine). After it, a
//  short rising beep, then the clip records what you say and stops by itself
//  when you stop speaking. The phone works out whether it was a command
//  (start/stop recording, pause/resume, look now, repeat) or a question,
//  and answers through the chosen output. During a video, the question is
//  taken from the video's sound. Without the phone it gives the error beep:
//  understanding the words happens on the phone. The model sits in the
//  flash "model" partition and the app installs it over Wi-Fi. The same file
//  carries an optional neural end-of-speech detector (VADNet), a switch in
//  the app; off, "you stopped speaking" is judged by loudness.
//
//  While the clip's own speaker plays (and 0.6 s after), it doesn't listen,
//  so it can't wake itself. Listens only while "Hi ESP" is switched on in the
//  app; the setting is kept on the clip. While on, the clip doesn't go to
//  deep sleep and runs at full speed, so the battery lasts less. While the
//  phone is away it only pauses (nothing could understand the words): the
//  microphone is off and the processor slow until the phone is back.
//
//  Other wake words can be chosen in the app (WAKE_WORDS below).
//  Its life is one state (voice_life.h); the microphone's sound is levelled
//  in mic_level.h.
// =====================================================================

static VoiceLife voice;
bool voiceOn() { return voice.on(); }
bool voiceWorking() { return voice.working(); }
bool voiceListening() { return voice.now() == VOICE_LISTENING; }
static bool voiceWanted = false;          // switched on in the app (kept on the clip)
// What the app shows (its numbers are part of the protocol). VC_CRASHED also holds listening back.
enum VoiceCode : uint8_t { VC_OFF = 0, VC_LISTENING = 1, VC_NEEDS_MODEL = 2, VC_NO_MEMORY = 3, VC_CRASHED = 4 };
static uint8_t voiceCode = VC_OFF;

// The wake words in the speech model file (build.yml packs the same ones; the app has the same order in
// WakeWords.kt). "Hi ESP" and "Alexa" were trained on real voices, the others on computer-made ones.
struct WakeWord { const char *model, *name; };
static const WakeWord WAKE_WORDS[] = {
  {"wn9_hiesp", "Hi ESP"}, {"wn9_alexa", "Alexa"}, {"wn9_jarvis_tts", "Jarvis"}, {"wn9_computer_tts", "Computer"},
  {"wn9_heywillow_tts", "Hey Willow"}, {"wn9_mycroft_tts", "Mycroft"},
};
static uint8_t wordWanted = 0;            // chosen in the app (kept on the clip)
static uint8_t wordTried = 0;             // the choice it was started with
static uint8_t wordUsed = 0;              // the one it listens for: "Hi ESP" if the chosen one isn't installed
const char *voiceWordName() { return WAKE_WORDS[wordUsed].name; }

// Set just before voice commands start and cleared once they've run for 15 s. Kept through a crash
// restart (not a power cut), so a clip that crashes while starting them doesn't start them again and
// crash over and over; the switch in the app (off, then on) tries again.
#define VOICE_GUARD_MAGIC 0x564F4943u
RTC_NOINIT_ATTR static uint32_t voiceGuard;
// Where voice commands were when the clip last restarted (kept through a crash, like voiceGuard)
RTC_NOINIT_ATTR static uint32_t voiceStep, voiceChunks, voiceFreeInt, voiceFreePs;
static uint32_t lastStep = 0, lastChunks = 0, lastFreeInt = 0, lastFreePs = 0;
static inline void vstep(uint32_t s) { voiceStep = s; }
static uint32_t voiceStartedAt = 0;
static volatile bool voiceWakeTold = false;   // ...and the phone has been told already
static volatile bool voiceWake = false;   // the wake word was heard: a note for the main loop
static volatile float voiceThreshold = 0; // the model's own detection threshold (logged once)
static StreamBufferHandle_t voiceStream = nullptr;
static const char *voiceName = nullptr;
static TaskHandle_t voiceTaskH = nullptr;
static bool voiceTaskCaps = false;
#ifdef CONFIG_SPIRAM_MALLOC_ALWAYSINTERNAL
#define MALLOC_INTERNAL_BELOW CONFIG_SPIRAM_MALLOC_ALWAYSINTERNAL
#else
#define MALLOC_INTERNAL_BELOW 4096
#endif
static srmodel_list_t *srModels = nullptr;
static const esp_wn_iface_t *wnIface = nullptr;
static model_iface_data_t *wnData = nullptr;
static volatile uint32_t voiceCooldownUntil = 0;

// ---- Optional neural end-of-speech detector (Espressif's VADNet), a switch in the app. It only decides when a
// "Hi ESP" recording has ended; without it (off, not installed, no memory) speech_end.h judges by loudness.
static volatile bool vadWanted = false;      // switched on in the app
static volatile bool vadBlocked = false;     // the clip crashed inside it: off until switched off and on again
static volatile uint8_t vadState = 0;        // 0 off, 1 in use, 2 needs the newer speech model, 3 no memory, 4 blocked
static volatile uint32_t vadKb = 0;          // internal memory it took, for the log
static const esp_vadn_iface_t *vadIface = nullptr;
static model_iface_data_t *vadData = nullptr;
static int16_t *vadFrame = nullptr;
static int vadChunk = 0, vadFill = 0;
static bool vadSpeech = false;
static volatile uint32_t wakeAvgUs = 0;      // measured once per session: what one wake word step costs

// The three below run on the voice task only, so the model is never freed while it's working.
static void neuralFree() {
  if (vadData) { vadIface->destroy(vadData); vadData = nullptr; }
  free(vadFrame); vadFrame = nullptr;
}

static void neuralSync() {                   // follow the switch
  if (!vadWanted || vadBlocked) { neuralFree(); vadState = vadBlocked && vadWanted ? 4 : 0; return; }
  if (vadState == 1 || vadState == 2 || vadState == 3) return;   // loaded, or it couldn't be (off and on: try again)
  char *name = esp_srmodel_filter(srModels, ESP_VADN_PREFIX, NULL);
  if (!name) { vadState = 2; return; }
  uint32_t before = heap_caps_get_free_size(MALLOC_CAP_INTERNAL);
  if (before < 35000 || heap_caps_get_free_size(MALLOC_CAP_SPIRAM) < 600000) { vadState = 3; return; }
  vstep(80);
  vadIface = esp_vadn_handle_from_name(name);
  if (vadIface) {
    heap_caps_malloc_extmem_enable(32);      // as for the wake word engine
    vadData = vadIface->create(name, VAD_MODE_1, 1, 128, 64);
    heap_caps_malloc_extmem_enable(MALLOC_INTERNAL_BELOW);
  }
  if (vadData) {
    vadChunk = vadIface->get_samp_chunksize(vadData);
    if (vadChunk > 0) vadFrame = (int16_t *)heap_caps_malloc(vadChunk * 2, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
  }
  uint32_t after = heap_caps_get_free_size(MALLOC_CAP_INTERNAL);
  if (!vadFrame || after < 25000) { neuralFree(); vadState = 3; return; }   // Wi-Fi and Bluetooth need the rest
  vadKb = before > after ? (before - after) / 1024 : 0;
  vadFill = 0; vadSpeech = false;
  vadState = 1;
}

// Is there speech in this block? 1 yes, 0 no, -1 the detector isn't in use.
static int neuralSpeech(const int16_t *s, int n) {
  if (!vadData) return -1;
  bool any = false, full = false;
  for (int i = 0; i < n; i++) {
    vadFrame[vadFill++] = s[i];
    if (vadFill < vadChunk) continue;
    vadFill = 0; full = true;
    vstep(81);
    if (vadIface->detect(vadData, vadFrame) == VAD_SPEECH) any = true;
    vstep(70);
  }
  if (full) vadSpeech = any;
  return vadSpeech ? 1 : 0;
}

// The video sound task hands its samples here while it owns the microphone.
void voiceFeed(const int16_t *pcm, size_t samples) {
  if (voiceListening() && voiceStream) xStreamBufferSend(voiceStream, pcm, samples * 2, 0);
}

static void voiceTaskEnd();
static void voiceTask(void *) {
  vstep(30);
  // While the engine is set up, even small allocations go to PSRAM: the speech library makes many small
  // ones, which otherwise used up ordinary memory (down to 8 KB) until opening a file on the card failed
  // and the clip restarted. Big buffers already go to PSRAM; the normal rule is restored afterwards.
  heap_caps_malloc_extmem_enable(32);
  // DET_MODE_95 is the mode Espressif's own WakeNet 9 detection test uses. (DET_MODE_90 is meant for
  // WakeNet 10, and with it the clip crashed inside WakeNet when it reset after a wake-up.) Mode 95 wakes a
  // little more readily, so the threshold is raised back to mode 90's 0.63, measured on this clip.
  wnData = wnIface->create(voiceName, DET_MODE_95);
  heap_caps_malloc_extmem_enable(MALLOC_INTERNAL_BELOW);
  if (!wnData) { voiceTaskEnd(); return; }
  vstep(40);
  float th = wnIface->get_det_threshold(wnData, 1);
  if (wordUsed == 0 && th < 0.63f) {           // (the other words keep their own)
    wnIface->set_det_threshold(wnData, 0.63f, 1); th = wnIface->get_det_threshold(wnData, 1);
  }
  voiceThreshold = th;
  int chunk = wnIface->get_samp_chunksize(wnData);   // samples per detect() call (32 ms)
  int16_t *buf = (int16_t *)heap_caps_malloc(chunk * 2, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
  if (!buf) { voiceTaskEnd(); return; }            // reported by voiceLoop
  vstep(50);
  voice.ready();                                   // voiceLoop starts the microphone
  int have = 0;
  bool wasTalking = false;
  uint64_t wakeUs = 0;
  uint32_t wakeTimed = 0;
  while (voice.on()) {
    if (!voiceListening()) {                       // waiting for the microphone, or the phone is away
      vstep(0);
      have = 0; micLevel.restart();
      voice.parked();                              // from here on the main loop may switch the microphone off
      vTaskDelay(pdMS_TO_TICKS(30));
      continue;
    }
    neuralSync();
    size_t got;
    vstep(vidMicBusy ? 71 : 70);
    if (vidMicBusy) {
      got = xStreamBufferReceive(voiceStream, (uint8_t *)(buf + have), (chunk - have) * 2, pdMS_TO_TICKS(100)) / 2;
    } else {
      got = mic.readBytes((char *)(buf + have), (chunk - have) * 2) / 2;
    }
    have += got;
    if (have < chunk) continue;
    have = 0;
    if (talking()) {                                // what follows the wake word, or Talk
      if (!wasTalking) { wasTalking = true; vadFill = 0; vadSpeech = false; }
      bool wake = talkIsWake();
      micLevel.process(buf, chunk, false);
      voiceFeedRecord(buf, chunk, talkAutoEnd() ? neuralSpeech(buf, chunk) : -1);
      // After Talk, wake-ups are ignored for 2 s while WakeNet's window fills with new sound (it still holds what
      // came before, the wake word included; resetting it with clean() crashed WakeNet 9)
      if (!wake) voiceCooldownUntil = millis() + 2000;
      continue;
    }
    wasTalking = false;
    // The clip's own speaker is playing (or just stopped): don't listen, so it can't wake itself
    if (spkBusy || (int32_t)(millis() - spkQuietUntil) < 0) {
      micLevel.process(buf, chunk, false);
      voiceCooldownUntil = millis() + 2000;
      continue;
    }
    micLevel.process(buf, chunk, true);
    vstep(72);
    int64_t t0 = esp_timer_get_time();
    int st = wnIface->detect(wnData, buf);
    if (wakeTimed < 1875) {                         // the first minute or so of listening
      wakeUs += esp_timer_get_time() - t0;
      if (++wakeTimed == 1875) wakeAvgUs = wakeUs / wakeTimed;
    }
    vstep(73);
    voiceChunks++;
    if ((voiceChunks & 31) == 0) {
      voiceFreeInt = heap_caps_get_free_size(MALLOC_CAP_INTERNAL);
      voiceFreePs = heap_caps_get_free_size(MALLOC_CAP_SPIRAM);
    }
    if (st > 0) {                                   // WAKENET_DETECTED: the wake word
      if ((int32_t)(millis() - voiceCooldownUntil) >= 0 && !talking()) {
        // Record from the very next sound, no gap, and tell the phone right here: the main loop can be busy for
        // seconds with a full-size photo, and "listening" then showed only after you had finished speaking. One
        // try, never a wait (this task has to keep up with the microphone); if it fails, voiceLoop tells it.
        bool told = false;
        if (secured && wakeRecordingBegin()) {
          uint8_t m[3] = {MSG_EVENT, EV_TALK_START, PURPOSE_WAKE};
          told = txChar && txChar->notify(m, sizeof m, connHandle);
          led(true);
        }
        voiceWakeTold = told;
        voiceWake = true;
        voiceCooldownUntil = millis() + 2500;      // one at a time
      }
    }
  }
  free(buf);
  voiceTaskEnd();
}

// The end of the voice task. The main loop frees the engine (voiceCleanUp). A task with its stack in PSRAM can't
// delete itself: it waits for the main loop to; an ordinary one deletes itself.
static void voiceTaskEnd() {
  bool caps = voiceTaskCaps;
  neuralFree(); vadState = 0;
  voice.exited();
  if (caps) vTaskSuspend(nullptr);
  else vTaskDelete(nullptr);
}

static bool voiceStart() {
  if (voice.now() != VOICE_OFF) return voice.on();   // (or the last engine is still being set up; it stops when ready)
  if (!micOk) { voiceCode = VC_OFF; sendLog("Voice commands need the microphone, which isn't working"); return false; }
  if (!srModels) {
    // Check the speech model is really there before handing it to esp-sr: an empty or half-written
    // partition (no USB install, or an interrupted one) would otherwise crash the clip.
    const esp_partition_t *p = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_ANY, "model");
    uint32_t count = 0xffffffff;
    if (!p || esp_partition_read(p, 0, &count, 4) != ESP_OK || count == 0 || count > 20) {
      voiceCode = VC_NEEDS_MODEL;
      sendLog("Voice commands need the speech model: install it from the Video screen (over Wi-Fi)");
      return false;
    }
    vstep(10);
    srModels = esp_srmodel_init("model");
    vstep(0);
  }
  if (!srModels) {
    voiceCode = VC_NEEDS_MODEL;
    sendLog("Voice commands need a one-time install over USB (guide: Voice commands)");
    return false;
  }
  // The chosen wake word's model, or "Hi ESP" when an older speech model without it is installed (the app says so)
  wordTried = wordWanted;
  uint8_t word = wordWanted;
  char *name = esp_srmodel_filter(srModels, WAKE_WORDS[word].model, NULL);
  if (!name && word) { word = 0; name = esp_srmodel_filter(srModels, WAKE_WORDS[0].model, NULL); }
  if (!name) {
    voiceCode = VC_NEEDS_MODEL;
    esp_srmodel_deinit(srModels); srModels = nullptr;   // read the partition again after an install
    sendLog("Listening needs its speech model: install it from the Video screen (over Wi-Fi)");
    return false;
  }
  if (heap_caps_get_free_size(MALLOC_CAP_SPIRAM) < 800000) {
    voiceCode = VC_NO_MEMORY;
    sendLog("Not enough memory for voice commands right now (stop the video and try again)");
    return false;
  }
  // The speech engine also needs ordinary (internal) memory, which Wi-Fi and Bluetooth use a lot of
  if (heap_caps_get_free_size(MALLOC_CAP_INTERNAL) < 40000 || heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL) < 16000) {
    voiceCode = VC_NO_MEMORY;
    char m[96];
    snprintf(m, sizeof m, "Not enough memory for voice commands right now (%u KB free); trying again in 30 s",
             (unsigned)(heap_caps_get_free_size(MALLOC_CAP_INTERNAL) / 1024));
    sendLog(m);
    return false;
  }
  voiceGuard = VOICE_GUARD_MAGIC;              // cleared after 15 s of listening
  voiceStartedAt = millis();
  voiceChunks = 0;
  voiceFreeInt = heap_caps_get_free_size(MALLOC_CAP_INTERNAL);
  voiceFreePs = heap_caps_get_free_size(MALLOC_CAP_SPIRAM);
  voiceName = name; wordUsed = word;
  // The camera needs a block of ordinary memory for its transfers; set it up before the speech engine
  // takes its share, and keep it set up while voice commands run (see autoCheck).
  if (!vidRun) cameraStart();
  wnIface = esp_wn_handle_from_name(name);
  if (!wnIface) { voiceGuard = 0; voiceCode = VC_NEEDS_MODEL; sendLog("This speech model can't be used; install it again"); return false; }
  // In PSRAM: ordinary memory is scarce with Wi-Fi, Bluetooth, the camera and the speech engine all running.
  // Kept for the next start once made (the video's sound task may hand samples to it at any time).
  if (!voiceStream) voiceStream = xStreamBufferCreateWithCaps(16384, 1024, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
  if (!voiceStream) voiceStream = xStreamBufferCreate(16384, 1024);
  if (!voiceStream) {                          // nothing else has been taken yet; voiceLoop tries again in 30 s
    voiceCode = VC_NO_MEMORY;
    sendLog("Not enough memory for voice commands right now (sound buffer); trying again in 30 s");
    return false;
  }
  xStreamBufferReset(voiceStream);
  micLevel.restart();
  wakeAvgUs = 0;
  voice.start();
  cpuUpdate();
  // The speech engine is set up inside its own task with a big stack: setting it up on the main loop's
  // 8 KB stack crashed the clip. The stack goes in PSRAM (plenty of it) so internal memory stays free for
  // Wi-Fi and Bluetooth; priority 1, like the main loop, so it can never starve it.
  voiceTaskH = nullptr; voiceTaskCaps = false;
  if (xTaskCreatePinnedToCoreWithCaps(voiceTask, "voice", 32768, nullptr, 1, &voiceTaskH, 1,
                                      MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT) == pdPASS) voiceTaskCaps = true;
  else if (xTaskCreatePinnedToCore(voiceTask, "voice", 20480, nullptr, 1, &voiceTaskH, 1) != pdPASS) {
    voice.stop(); voice.exited(); voice.clear(); voiceGuard = 0; voiceCode = VC_NO_MEMORY; cpuUpdate();
    sendLog("Voice commands couldn't start (no memory for their task)");
    return false;
  }
  return true;                                 // voiceLoop turns the microphone on once the engine is ready
}

// The task has finished: free everything it used. Main loop only.
static void voiceCleanUp() {
  if (!voice.over()) return;
  bool failed = voice.now() == VOICE_FAILED;
  if (voiceTaskH && voiceTaskCaps) vTaskDeleteWithCaps(voiceTaskH);
  voiceTaskH = nullptr;
  if (wnData) { wnIface->destroy(wnData); wnData = nullptr; }
  micRelease(MIC_VOICE);                        // (does nothing if it wasn't held)
  voiceStep = 0; voiceGuard = 0;
  voice.clear();
  cpuUpdate();
  if (failed) {
    voiceCode = VC_NO_MEMORY;
    sendLog("Voice commands couldn't start (memory); trying again in 30 s");
    if (secured) sendStatus();
  }
}

static void voiceStop() {
  if (voiceCode != VC_NEEDS_MODEL && voiceCode != VC_CRASHED) voiceCode = VC_OFF;
  if (!voice.stop()) return;
  for (int i = 0; i < 4000 && !voice.over(); i++) delay(5);   // (setting up the engine can take a few seconds)
  if (voice.over()) voiceCleanUp();
  else sendLog("Voice commands: still starting; they stop as soon as the speech engine is ready");   // voiceLoop cleans up then
}

const char *voiceCrashNote() {
  static char n[180];
  n[0] = 0;
  if (!lastStep) return n;
  const char *where = lastStep == 10 ? "loading the speech model" : lastStep == 30 ? "creating the speech engine" :
    lastStep >= 40 && lastStep <= 42 ? "reading the wake word settings" : lastStep == 50 ? "starting the microphone" :
    lastStep == 60 ? "starting to listen" : lastStep == 70 ? "reading the microphone" :
    lastStep == 71 ? "reading the video's sound" : lastStep == 72 ? "recognising speech" : "listening";
  snprintf(n, sizeof n, "\"Hi ESP\" listening was %s (step %lu, %lu sound chunks in; memory %lu KB + %lu KB PSRAM free)",
           where, (unsigned long)lastStep, (unsigned long)lastChunks, (unsigned long)(lastFreeInt / 1024),
           (unsigned long)(lastFreePs / 1024));
  return n;
}

void voiceLoadPrefs() {
  voiceWanted = prefs.getBool("voice", false);
  wordWanted = prefs.getUChar("ww", 0);
  if (wordWanted >= sizeof WAKE_WORDS / sizeof WAKE_WORDS[0]) wordWanted = 0;
  wordTried = wordWanted;
  esp_reset_reason_t why = esp_reset_reason();
  bool crashed = why == ESP_RST_PANIC || why == ESP_RST_INT_WDT || why == ESP_RST_TASK_WDT || why == ESP_RST_WDT;
  bool wasRunning = voiceGuard == VOICE_GUARD_MAGIC || (voiceStep >= 10 && voiceStep < 100);
  if (wasRunning && crashed) {
    lastStep = voiceStep; lastChunks = voiceChunks; lastFreeInt = voiceFreeInt; lastFreePs = voiceFreePs;
  }
  voiceStep = 0;
  vadWanted = prefs.getBool("nvad", false);
  vadBlocked = prefs.getBool("nvadx", false);
  if (wasRunning && crashed && (lastStep == 80 || lastStep == 81)) {   // inside the neural detector: only that goes off
    vadBlocked = true; prefs.putBool("nvadx", true);
  } else if (wasRunning && crashed && voiceWanted) voiceCode = VC_CRASHED;   // crashed while listening
  voiceGuard = 0;
}

void voiceApplyConfig(const CfgDoc &doc) {
  bool v = cfgB(doc, "voice", voiceWanted);
  if (v != voiceWanted) {
    voiceWanted = v; prefs.putBool("voice", v);
    if (voiceCode == VC_CRASHED) voiceCode = VC_OFF;   // switched off (and on again): try again
  }
  uint8_t w = cfgU8(doc, "ww", wordWanted);
  if (w != wordWanted && w < sizeof WAKE_WORDS / sizeof WAKE_WORDS[0]) {   // voiceLoop starts again with it
    wordWanted = w; prefs.putUChar("ww", w);
    if (voiceCode == VC_CRASHED) voiceCode = VC_OFF;   // (it may have been the other word's model)
  }
  bool nv = cfgB(doc, "nvad", vadWanted);
  if (nv != vadWanted) { vadWanted = nv; prefs.putBool("nvad", nv); }
  if (!nv && vadBlocked) { vadBlocked = false; prefs.putBool("nvadx", false); }
}

void voiceStatusJson(char *out, size_t n) {
  char more[24] = "";
  size_t k = 0;
  if (vadState) k = snprintf(more, sizeof more, ",\"vv\":%u", vadState);
  if (voice.on() && wordUsed) snprintf(more + k, sizeof more - k, ",\"ww\":%u", wordUsed);   // (missing: "Hi ESP")
  snprintf(out, n, ",\"vc\":%u%s}", voiceCode, more);
}

// While the phone is away nothing could understand the words, so listening pauses: microphone off, processor slow.
// The engine stays loaded, so it's listening again the moment the phone is back.
#define AWAY_PAUSE_MS 20000
static void voiceAwayPause() {
  static uint32_t lastSeen = 0;
  if (secured) lastSeen = millis();
  if (!secured && millis() - lastSeen > AWAY_PAUSE_MS && !talking() && voice.pause())
    sendLog("Listening pauses until the phone is back");
  if (voice.now() == VOICE_PAUSED) {           // the task doesn't touch the microphone any more
    micRelease(MIC_VOICE);                     // (does nothing the second time)
    cpuUpdate();
  }
}

void voiceLoop() {
  static uint32_t lastTry = 0;
  static bool told = false;
  if (voiceCode == VC_CRASHED && secured && !told && millis() - securedAt > 5000) {
    told = true;
    sendLog("The clip restarted while listening for its wake word, so it's off for now. Switch Listen off and on to try again.");
  }
  voiceCleanUp();                                // if its task has finished (or failed) by itself
  voiceAwayPause();
  bool ready = voice.now() == VOICE_READY, back = voice.now() == VOICE_PAUSED && secured;
  if ((ready || back) && !talkFromLoop()) {      // microphone on, listening
    if (!micAcquire(MIC_VOICE)) {                // never claim to listen without the microphone
      voiceStop();
      voiceCode = VC_NO_MEMORY;
      lastTry = millis();
      sendLog("Voice commands: the microphone failed to start; trying again in 30 s");
      if (secured) sendStatus();
      return;
    }
    // (No wait after a pause: WakeNet still holds the moment before it, but a wake word in that was already heard)
    voiceCooldownUntil = millis();
    voice.listen();
    cpuUpdate();
    voiceCode = VC_LISTENING;
    char m[96];
    if (ready) snprintf(m, sizeof m, "Listening for \"%s\" (WakeNet, threshold %.2f)", voiceWordName(), voiceThreshold);
    else snprintf(m, sizeof m, "Listening for \"%s\" again", voiceWordName());
    sendLog(m);
    if (ready && wordUsed != wordWanted) sendLog("The chosen wake word isn't in the clip's speech model: install the model again (Settings, Listening)");
    if (secured) sendStatus();
  }
  if (voiceGuard && (voiceListening() || voice.now() == VOICE_PAUSED) && millis() - voiceStartedAt > 20000) voiceGuard = 0;   // it's running fine
  static uint8_t vadTold = 0;
  if (vadState != vadTold) {
    vadTold = vadState;
    char m[110];
    if (vadTold == 1) { snprintf(m, sizeof m, "Neural speech detector on (%lu KB of memory)", (unsigned long)vadKb); sendLog(m); }
    else if (vadTold == 2) sendLog("Neural speech detector: install the speech model again (Settings, Listening)");
    else if (vadTold == 3) sendLog("Neural speech detector: not enough memory; using loudness");
    else if (vadTold == 4) sendLog("The clip restarted in the neural speech detector, so it's off. Switch it off and on to try again.");
    if (secured) sendStatus();
  }
  if (wakeAvgUs) {                                  // a measurement only, to judge a slower processor speed
    char m[110];
    snprintf(m, sizeof m, "Measured: the wake word takes %.1f ms of every 32 ms at %u MHz", wakeAvgUs / 1000.0f,
             (unsigned)getCpuFrequencyMhz());
    wakeAvgUs = 0;
    sendLog(m);
  }
  if (modelBusy && voice.on()) { voiceStop(); if (secured) sendStatus(); }
  // The model is about to be rewritten: forget the loaded one, which points into that flash
  if (modelBusy && voice.now() == VOICE_OFF && srModels) { esp_srmodel_deinit(srModels); srModels = nullptr; }
  if (modelRestartAt && (int32_t)(millis() - modelRestartAt) >= 0) { delay(200); ESP.restart(); }
  if (voice.on() && wordWanted != wordTried && !talking()) {   // another wake word was chosen
    voiceStop();
    lastTry = 0;
  }
  if (voiceWanted && voiceCode != VC_CRASHED && voiceCode != VC_NEEDS_MODEL && voice.now() == VOICE_OFF && !otaActive && !modelBusy &&
      (lastTry == 0 ? millis() > 8000 : millis() - lastTry > 30000)) {
    lastTry = millis();
    voiceStart();
    if (secured) sendStatus();
  }
  if (!voiceWanted && voice.on()) { voiceStop(); if (secured) sendStatus(); }
  if (!voiceWanted && !voice.on()) voiceCode = VC_OFF;
  if (!voiceWake) return;
  voiceWake = false;
  char m[80];
  if (!talkIsWake()) {                             // the voice task couldn't start the recording
    snprintf(m, sizeof m, "Heard \"%s\", but %s", voiceWordName(), secured ? "the microphone is busy" : "the phone isn't connected");
    sendLog(m);
    beepKind(3);
    return;
  }
  snprintf(m, sizeof m, "Heard \"%s\": listening", voiceWordName());
  sendLog(m);
  led(true);
  if (!voiceWakeTold) sendEvent(EV_TALK_START, PURPOSE_WAKE);
  beepKind(9);                                      // (if a speaker is fitted; recorded too, which is harmless)
}

void voiceStopAll() { voiceStop(); }
bool voiceWakePending() { return voiceWake; }
bool voiceUsingModel() { return voice.now() != VOICE_OFF || srModels != nullptr; }
