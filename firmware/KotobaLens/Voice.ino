// =====================================================================
//  Voice commands, on the clip itself (no phone, no internet)
//
//  Say "Kotoba start recording" and "Kotoba stop recording" (video), and
//  "Kotoba start capturing Japanese" / "Kotoba stop capturing Japanese":
//  with the phone, resume (or start) capturing in Japanese mode, and pause it;
//  without it, resume and pause the clip's own photos on the microSD card,
//  with their own sound, and the app follows when it's back. Only
//  these phrases: the name in front keeps everyday talk from setting it off. Uses Espressif's MultiNet 7 English command recogniser,
//  which runs on the ESP32-S3 and needs its model in the flash "model"
//  partition. That partition comes with the one-time USB install of
//  firmware-full.bin (guide: Voice commands); without it the clip says so
//  and everything else works as before.
//
//  Listens only while you switch "Voice commands" on in the app. The
//  setting is kept on the clip, so it keeps listening without the phone.
//  While on, the clip doesn't go to deep sleep and runs at full speed, so
//  the battery lasts noticeably less.
// =====================================================================

volatile bool voiceRun = false;           // the recogniser is loaded and listening
static bool voiceWanted = false;          // switched on in the app (kept on the clip)
static uint8_t voiceState = 0;            // 0 off, 1 listening, 2 needs the USB install, 3 not enough memory,
                                          // 4 held back: the clip restarted while voice commands were starting
// Set just before voice commands start and cleared once they've run for 15 s. Kept through a crash
// restart (not a power cut), so a clip that crashes while starting them doesn't start them again and
// crash over and over; the switch in the app (off, then on) tries again.
#define VOICE_GUARD_MAGIC 0x564F4943u
RTC_NOINIT_ATTR static uint32_t voiceGuard;
static bool voiceHeld = false;
// Where voice commands were when the clip last restarted (kept through a crash, like voiceGuard)
RTC_NOINIT_ATTR static uint32_t voiceStep, voiceChunks, voiceFreeInt, voiceFreePs;
static uint32_t lastStep = 0, lastChunks = 0, lastFreeInt = 0, lastFreePs = 0;
static inline void vstep(uint32_t s) { voiceStep = s; }
static uint32_t voiceStartedAt = 0;
static volatile bool voiceQuit = false, voiceDone = true;
static volatile int voiceHeard = 0;       // command id for the loop (1 start recording, 2 stop recording,
                                          // 5 start capturing Japanese, 6 stop capturing Japanese;
                                          // 3 and 4 were "privacy on/off", removed)
static volatile float voiceHeardProb = 0;
static volatile int voiceWeakId = 0;           // a match too weak to act on (logged, to tune recognition)
static volatile float voiceWeakProb = 0;
static StreamBufferHandle_t voiceStream = nullptr;
static const char *voiceName = nullptr;
static TaskHandle_t voiceTaskH = nullptr;
static bool voiceTaskCaps = false;
static volatile bool voiceCreated = false, voiceFailed = false, voiceMicOn = false;
static volatile bool voiceOrphan = false;      // voiceStop stopped waiting; the task frees the engine itself
#ifdef CONFIG_SPIRAM_MALLOC_ALWAYSINTERNAL
#define MALLOC_INTERNAL_BELOW CONFIG_SPIRAM_MALLOC_ALWAYSINTERNAL
#else
#define MALLOC_INTERNAL_BELOW 4096
#endif
static void voiceFinish();   // sound from the video recording, while it has the microphone
static srmodel_list_t *srModels = nullptr;
static esp_mn_iface_t *mnIface = nullptr;
static model_iface_data_t *mnData = nullptr;
static uint32_t voiceCooldownUntil = 0;
static float voiceGain = 4.0f;

// Phonemes in Espressif's alphabet (tool/multinet_g2p.py), from the CMU dictionary. "Kotoba" isn't in
// it, so it's spelled out both ways people say it: ko-TO-buh (K OW0 T OW1 B AH0) and ko-TO-bah (.. AA1).
// Each command is the same phrase with either ending of "Kotoba", so both count as one command.
struct VoiceCommand { int id; const char *words; const char *phonemes; };
static const VoiceCommand VOICE_COMMANDS[] = {
  {1, "kotoba start recording", "KbTbBc STnRT RcKeRDgl"},
  {1, "kotoba start recording", "KbTbBn STnRT RcKeRDgl"},
  // "recording" is also said ri-CORD-ing (R IH0 K AO1 R D IH0 NG)
  {1, "kotoba start recording", "KbTbBc STnRT RgKeRDgl"},
  {1, "kotoba start recording", "KbTbBn STnRT RgKeRDgl"},
  {2, "kotoba stop recording", "KbTbBc STnP RgKeRDgl"},
  {2, "kotoba stop recording", "KbTbBn STnP RgKeRDgl"},
  {2, "kotoba stop recording", "KbTbBc STnP RcKeRDgl"},
  {2, "kotoba stop recording", "KbTbBn STnP RcKeRDgl"},
  // "capturing" K AE1 P CH ER0 IH0 NG, "Japanese" JH AE2 P AH0 N IY1 Z
  {5, "kotoba start capturing japanese", "KbTbBc STnRT KaPpkgl qaPcNmZ"},
  {5, "kotoba start capturing japanese", "KbTbBn STnRT KaPpkgl qaPcNmZ"},
  {6, "kotoba stop capturing japanese", "KbTbBc STnP KaPpkgl qaPcNmZ"},
  {6, "kotoba stop capturing japanese", "KbTbBn STnP KaPpkgl qaPcNmZ"},
};
static const float VOICE_MIN_PROB = 0.15f;   // MultiNet's own threshold applies first; this filters weak matches

// The video sound task hands its samples here while it owns the microphone.
void voiceFeed(const int16_t *pcm, size_t samples) {
  if (voiceRun && voiceStream) xStreamBufferSend(voiceStream, pcm, samples * 2, 0);
}

// Keeps speech at a steady level for the recogniser (the PDM microphone is quiet). Slow, so a
// loud moment doesn't make the following quiet words vanish.
static void voiceLevel(int16_t *s, int n) {
  int64_t sum = 0;
  for (int i = 0; i < n; i++) sum += (int32_t)s[i] * s[i];
  float rms = sqrtf((float)sum / n);
  float loud = rms * voiceGain;
  if (rms > 60) {                                   // only learn from sound, not silence
    if (loud > 6000) voiceGain *= 0.9f;
    else if (loud < 2000) voiceGain *= 1.02f;
    if (voiceGain < 1) voiceGain = 1;
    if (voiceGain > 16) voiceGain = 16;
  }
  for (int i = 0; i < n; i++) {
    int32_t v = (int32_t)(s[i] * voiceGain);
    s[i] = v > 32767 ? 32767 : (v < -32768 ? -32768 : v);
  }
}

static void voiceTask(void *) {
  vstep(30);
  // While the engine is set up, even small allocations go to PSRAM: the speech library makes many small
  // ones, which otherwise used up ordinary memory (down to 8 KB) until opening a file on the card failed
  // and the clip restarted. Big buffers already go to PSRAM; the normal rule is restored afterwards.
  heap_caps_malloc_extmem_enable(32);
  mnData = mnIface->create(voiceName, 6000);
  if (mnData) {
    vstep(40);
    esp_mn_commands_alloc(mnIface, mnData);
    vstep(41);
    for (auto &c : VOICE_COMMANDS) esp_mn_commands_phoneme_add(c.id, c.words, c.phonemes);
    vstep(42);
    esp_mn_commands_update();
  }
  heap_caps_malloc_extmem_enable(MALLOC_INTERNAL_BELOW);
  if (!mnData) { voiceFailed = true; voiceFinish(); return; }
  vstep(50);
  voiceCreated = true;
  while (!voiceMicOn && !voiceQuit) vTaskDelay(pdMS_TO_TICKS(20));   // voiceLoop starts the microphone
  vstep(60);
  int chunk = mnIface->get_samp_chunksize(mnData);   // samples per detect() call (32 ms)
  int16_t *buf = (int16_t *)heap_caps_malloc(chunk * 2, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
  int have = 0;
  while (buf && !voiceQuit) {
    if (recording) { have = 0; vTaskDelay(pdMS_TO_TICKS(30)); continue; }   // you're talking to the phone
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
    voiceLevel(buf, chunk);
    vstep(72);
    esp_mn_state_t st = mnIface->detect(mnData, buf);
    vstep(73);
    voiceChunks++;
    if ((voiceChunks & 31) == 0) {
      voiceFreeInt = heap_caps_get_free_size(MALLOC_CAP_INTERNAL);
      voiceFreePs = heap_caps_get_free_size(MALLOC_CAP_SPIRAM);
    }
    if (st == ESP_MN_STATE_DETECTED) {
      esp_mn_results_t *r = mnIface->get_results(mnData);
      if (r && r->num > 0 && r->prob[0] < VOICE_MIN_PROB) { voiceWeakId = r->command_id[0]; voiceWeakProb = r->prob[0]; }
      if (r && r->num > 0 && r->prob[0] >= VOICE_MIN_PROB && (int32_t)(millis() - voiceCooldownUntil) >= 0) {
        voiceHeardProb = r->prob[0];
        voiceHeard = r->command_id[0];
        voiceCooldownUntil = millis() + 2500;      // one command at a time
      }
      mnIface->clean(mnData);
    } else if (st == ESP_MN_STATE_TIMEOUT) {
      mnIface->clean(mnData);                      // keep listening
    }
  }
  free(buf);
  voiceFinish();
}

// The end of the voice task: a task with its stack in PSRAM is deleted by the main loop (it can't delete
// itself), so it just waits; an ordinary one deletes itself.
static void voiceFinish() {
  bool caps = voiceTaskCaps;
  if (voiceOrphan && mnData) {                 // voiceStop gave up waiting for us: clean up here instead
    esp_mn_commands_free(); mnIface->destroy(mnData); mnData = nullptr;
  }
  voiceDone = true;
  if (caps) vTaskSuspend(nullptr);
  else vTaskDelete(nullptr);
}

static bool voiceStart() {
  if (voiceRun) return true;
  if (voiceTaskH && !voiceDone) return false;   // the last engine is still being set up; it stops when ready
  if (!micOk) { voiceState = 0; sendLog("Voice commands need the microphone, which isn't working"); return false; }
  if (!srModels) {
    // Check the speech model is really there before handing it to esp-sr: an empty or half-written
    // partition (no USB install, or an interrupted one) would otherwise crash the clip.
    const esp_partition_t *p = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_ANY, "model");
    uint32_t count = 0xffffffff;
    if (!p || esp_partition_read(p, 0, &count, 4) != ESP_OK || count == 0 || count > 20) {
      voiceState = 2;
      sendLog("Voice commands need the speech model: install it from the Video screen (over Wi-Fi)");
      return false;
    }
    // MultiNet 7 also needs the "fst" part (its word list and phrase builder). Without it Espressif's
    // library crashes while creating the engine, so check first. (Models from before 2.0.76 lacked it.)
    bool fst = false;
    uint32_t off = 4;
    for (uint32_t i = 0; i < count && off < p->size; i++) {
      char nm[33] = "";
      uint32_t files = 0;
      esp_partition_read(p, off, nm, 32);
      esp_partition_read(p, off + 32, &files, 4);
      if (strncmp(nm, "fst", 32) == 0) fst = true;
      if (files > 64) break;
      off += 36 + files * 40;
    }
    if (!fst) {
      voiceState = 5;
      sendLog("The speech model on the clip is incomplete (no \"fst\" part): install it again from the Video screen");
      return false;
    }
    vstep(10);
    srModels = esp_srmodel_init("model");
    vstep(0);
  }
  if (!srModels) {
    voiceState = 2;
    sendLog("Voice commands need a one-time install over USB (guide: Voice commands)");
    return false;
  }
  char *name = esp_srmodel_filter(srModels, ESP_MN_PREFIX, ESP_MN_ENGLISH);
  if (!name) { voiceState = 2; sendLog("The voice model is missing: do the one-time USB install again"); return false; }
  if (heap_caps_get_free_size(MALLOC_CAP_SPIRAM) < 3300000) {
    voiceState = 3;
    sendLog("Not enough memory for voice commands right now (stop the video and try again)");
    return false;
  }
  // The speech engine also needs ordinary (internal) memory, which Wi-Fi and Bluetooth use a lot of
  if (heap_caps_get_free_size(MALLOC_CAP_INTERNAL) < 60000 || heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL) < 24000) {
    voiceState = 3;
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
  voiceName = name;
  // The camera needs a block of ordinary memory for its transfers; set it up before the speech engine
  // takes its share, and keep it set up while voice commands run (see autoCheck).
  if (!vidRun) cameraStart();
  mnIface = esp_mn_handle_from_name(name);
  // In PSRAM: ordinary memory is scarce with Wi-Fi, Bluetooth, the camera and the speech engine all running
  if (!voiceStream) voiceStream = xStreamBufferCreateWithCaps(16384, 1024, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
  if (!voiceStream) voiceStream = xStreamBufferCreate(16384, 1024);
  xStreamBufferReset(voiceStream);
  voiceGain = 4.0f;
  voiceQuit = false; voiceDone = false; voiceCreated = false; voiceFailed = false; voiceMicOn = false; voiceOrphan = false;
  voiceRun = true;
  cpuUpdate();
  // The speech engine is set up inside its own task with a big stack: setting it up on the main loop's
  // 8 KB stack crashed the clip. The stack goes in PSRAM (plenty of it) so internal memory stays free for
  // Wi-Fi and Bluetooth; priority 1, like the main loop, so it can never starve it.
  voiceTaskH = nullptr; voiceTaskCaps = false;
  if (xTaskCreatePinnedToCoreWithCaps(voiceTask, "voice", 32768, nullptr, 1, &voiceTaskH, 1,
                                      MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT) == pdPASS) voiceTaskCaps = true;
  else if (xTaskCreatePinnedToCore(voiceTask, "voice", 20480, nullptr, 1, &voiceTaskH, 1) != pdPASS) {
    voiceRun = false; voiceDone = true; voiceGuard = 0; voiceState = 3; cpuUpdate();
    sendLog("Voice commands couldn't start (no memory for their task)");
    return false;
  }
  return true;                                 // voiceLoop turns the microphone on once the engine is ready
}

static void voiceStop() {
  if (!voiceRun) { if (voiceState != 2) voiceState = 0; return; }
  voiceQuit = true;
  for (int i = 0; i < 4000 && !voiceDone; i++) delay(5);   // (setting up the engine can take a few seconds)
  if (!voiceDone) {
    voiceOrphan = true;                         // still inside the library: it frees the engine when it's done
    sendLog("Voice commands: still starting; they stop as soon as the speech engine is ready");
  } else {
    voiceReap();
    if (mnData) { esp_mn_commands_free(); mnIface->destroy(mnData); mnData = nullptr; }
  }
  voiceRun = false;
  if (voiceMicOn) { micRelease(); voiceMicOn = false; }
  voiceState = 0;
  voiceStep = 0; voiceGuard = 0;
  cpuUpdate();
}

const char *voiceCrashNote() {
  static char n[180];
  n[0] = 0;
  if (!lastStep) return n;
  const char *where = lastStep == 10 ? "loading the speech model" : lastStep == 30 ? "creating the speech engine" :
    lastStep >= 40 && lastStep <= 42 ? "adding the phrases" : lastStep == 50 ? "starting the microphone" :
    lastStep == 60 ? "starting to listen" : lastStep == 70 ? "reading the microphone" :
    lastStep == 71 ? "reading the video's sound" : lastStep == 72 ? "recognising speech" : "listening";
  snprintf(n, sizeof n, "Voice commands were %s (step %lu, %lu sound chunks in; memory %lu KB + %lu KB PSRAM free)",
           where, (unsigned long)lastStep, (unsigned long)lastChunks, (unsigned long)(lastFreeInt / 1024),
           (unsigned long)(lastFreePs / 1024));
  return n;
}

static void voiceReap() {
  if (voiceDone && voiceTaskH && voiceTaskCaps) vTaskDeleteWithCaps(voiceTaskH);
  if (voiceDone) voiceTaskH = nullptr;
}

void voiceLoadPrefs() {
  voiceWanted = prefs.getBool("voice", false);
  esp_reset_reason_t why = esp_reset_reason();
  bool crashed = why == ESP_RST_PANIC || why == ESP_RST_INT_WDT || why == ESP_RST_TASK_WDT || why == ESP_RST_WDT;
  bool wasRunning = voiceGuard == VOICE_GUARD_MAGIC || (voiceStep >= 10 && voiceStep < 100);
  if (wasRunning && crashed) {
    lastStep = voiceStep; lastChunks = voiceChunks; lastFreeInt = voiceFreeInt; lastFreePs = voiceFreePs;
  }
  voiceStep = 0;
  if (wasRunning && crashed && voiceWanted) { voiceHeld = true; voiceState = 4; }   // crashed while listening
  voiceGuard = 0;
}

void voiceApplyConfig(const char *js) {
  bool v = jsonBool(js, "voice", voiceWanted);
  if (v != voiceWanted) {
    voiceWanted = v; prefs.putBool("voice", v);
    if (voiceHeld) { voiceHeld = false; voiceState = 0; }   // switched off (and on again): try again
  }
}

void voiceStatusJson(char *out, size_t n) {
  snprintf(out, n, ",\"vc\":%u}", voiceState);
}

void voiceLoop() {
  static uint32_t lastTry = 0;
  static bool told = false;
  if (voiceHeld && secured && !told && millis() - securedAt > 5000) {
    told = true;
    sendLog("The clip restarted while voice commands were on, so they're off for now. Turn Voice commands off and on to try again.");
  }
  if (voiceRun && voiceFailed && voiceDone) {    // the engine couldn't be set up
    voiceReap();
    voiceRun = false; voiceGuard = 0; voiceStep = 0; voiceState = 3; mnData = nullptr;
    cpuUpdate();
    sendLog("Voice commands couldn't start (memory); trying again in 30 s");
    if (secured) sendStatus();
  }
  if (voiceRun && voiceCreated && !voiceMicOn && !voiceQuit) {   // engine ready: microphone on, listening
    micAcquire();
    voiceMicOn = true;
    voiceState = 1;
    sendLog("Voice commands on: \"Kotoba start/stop recording\", \"Kotoba start/stop capturing Japanese\"");
    if (secured) sendStatus();
  }
  if (voiceRun && voiceGuard && voiceMicOn && millis() - voiceStartedAt > 20000) voiceGuard = 0;   // it's running fine
  if (voiceTaskH && voiceDone && !voiceRun) voiceReap();   // a task that finished after voiceStop gave up on it
  if (modelBusy && voiceRun) { voiceStop(); if (secured) sendStatus(); }
  if (modelRestartAt && (int32_t)(millis() - modelRestartAt) >= 0) { delay(200); ESP.restart(); }
  if (voiceWanted && !voiceHeld && !voiceRun && voiceState != 2 && voiceState != 5 && !otaActive && !modelBusy &&
      (lastTry == 0 ? millis() > 8000 : millis() - lastTry > 30000)) {
    lastTry = millis();
    voiceStart();
    if (secured) sendStatus();
  }
  if (!voiceWanted && voiceRun) { voiceStop(); if (secured) sendStatus(); }
  if (!voiceWanted && (voiceState == 2 || voiceState == 4 || voiceState == 5)) voiceState = 0;
  if (voiceWeakId) {
    static const char *W[] = {"", "start recording", "stop recording", "", "", "start capturing Japanese", "stop capturing Japanese"};
    char m[90];
    snprintf(m, sizeof m, "Maybe heard \"Kotoba %s\" (%.0f%%): too unsure, ignored", W[voiceWeakId <= 6 ? voiceWeakId : 0],
             voiceWeakProb * 100);
    sendLog(m);
    voiceWeakId = 0;
  }
  int cmd = voiceHeard;
  if (!cmd) return;
  voiceHeard = 0;
  static const char *SAID[] = {"", "start recording", "stop recording", "", "", "start capturing Japanese", "stop capturing Japanese"};
  char msg[60];
  snprintf(msg, sizeof msg, "Heard \"Kotoba %s\" (%.0f%%)", SAID[cmd <= 6 ? cmd : 0], voiceHeardProb * 100);
  sendLog(msg);
  if (cmd == 5 || cmd == 6) {
    bool stop = cmd == 6;
    if (secured) {                                  // the phone does the capturing: it pauses or resumes
      if (stop) setPausedFromClip(true);            // a pause; capturing stays on in the app
      else { sendEvent(EV_CAPTURE, 1); beepKind(1); }   // start or resume capturing, in Japanese mode
      return;
    }
    // The phone is away: pause or resume the clip's own photos (kept on the microSD card). Its own sound (four
    // notes up or down) says it worked; the app follows when the phone is back.
    bool canKeep = cfg.sdQueue && sdReady();
    if (paused != stop) {
      paused = stop;
      prefs.putBool("paused", paused);
      if (paused) cameraStop();
      else { lastChangeMs = millis(); if (resting) resting = false; }   // you're wearing it: look as usual
    }
    setPauseAway(stop ? 1 : 3);
    beepKind(stop ? 8 : (canKeep ? 7 : 3));
    sendLog(stop ? "Voice, phone away: photos paused" : canKeep ? "Voice, phone away: taking photos, kept on the card"
                 : "Voice, phone away: resumed, but there's no microSD card to keep photos on");
    return;
  }
  if (cmd != 1 && cmd != 2) return;
  if (cmd == 1 && !vidRec) videoStartRecording(true);
  else if (cmd == 2 && vidRec) videoStopRecording("stopped by voice");
  else beepKind(cmd == 1 ? 5 : 6);                  // already in that state: just confirm
}

void voiceStopAll() { voiceStop(); }
