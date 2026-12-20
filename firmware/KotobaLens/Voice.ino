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
//  flash "model" partition and the app installs it over Wi-Fi.
//
//  While the clip's own speaker plays (and 0.6 s after), it doesn't listen,
//  so it can't wake itself. Listens only while "Hi ESP" is switched on in the
//  app; the setting is kept on the clip. While on, the clip doesn't go to
//  deep sleep and runs at full speed, so the battery lasts less.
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
static volatile bool voiceWake = false;   // "Hi ESP" heard, for the loop
static volatile float voiceThreshold = 0; // the model's own detection threshold (logged once)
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
static const esp_wn_iface_t *wnIface = nullptr;
static model_iface_data_t *wnData = nullptr;
static uint32_t voiceCooldownUntil = 0;
static float voiceGain = 4.0f;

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
  // DET_MODE_95 is the mode Espressif's own WakeNet 9 detection test uses. (DET_MODE_90 is meant for
  // WakeNet 10, and with it the clip crashed inside WakeNet when it reset after a wake-up.) Mode 95 wakes a
  // little more readily, so the threshold is raised back to mode 90's 0.63, measured on this clip.
  wnData = wnIface->create(voiceName, DET_MODE_95);
  heap_caps_malloc_extmem_enable(MALLOC_INTERNAL_BELOW);
  if (!wnData) { voiceFailed = true; voiceFinish(); return; }
  vstep(40);
  float th = wnIface->get_det_threshold(wnData, 1);
  if (th < 0.63f) { wnIface->set_det_threshold(wnData, 0.63f, 1); th = wnIface->get_det_threshold(wnData, 1); }
  voiceThreshold = th;
  vstep(50);
  voiceCreated = true;
  while (!voiceMicOn && !voiceQuit) vTaskDelay(pdMS_TO_TICKS(20));   // voiceLoop starts the microphone
  vstep(60);
  int chunk = wnIface->get_samp_chunksize(wnData);   // samples per detect() call (32 ms)
  int16_t *buf = (int16_t *)heap_caps_malloc(chunk * 2, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
  if (!buf && !voiceQuit) voiceFailed = true;      // reported by voiceLoop (it would otherwise look like it listens)
  int have = 0;
  while (buf && !voiceQuit) {
    // You're talking to the phone. After it, wake-ups are ignored for 2 s while WakeNet's window fills with new
    // sound (it still holds what came before, "Hi ESP" included; resetting it with clean() crashed WakeNet 9)
    if (recording && !recFromFeed) { have = 0; voiceCooldownUntil = millis() + 2000; vTaskDelay(pdMS_TO_TICKS(30)); continue; }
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
    if (recording && recFromFeed) { voiceFeedRecord(buf, chunk, voiceGain); continue; }   // what follows "Hi ESP"
    // The clip's own speaker is playing (or just stopped): don't listen, so it can't wake itself
    if (spkBusy || (int32_t)(millis() - spkQuietUntil) < 0) { voiceCooldownUntil = millis() + 2000; continue; }
    voiceLevel(buf, chunk);
    {                                               // the room's background (boosted level), for wakeRecordingBegin
      int64_t sum = 0;
      for (int i = 0; i < chunk; i++) sum += (int32_t)buf[i] * buf[i];
      float g = sqrtf((float)sum / chunk);
      voiceBg = g < voiceBg ? voiceBg * 0.8f + g * 0.2f : voiceBg + (g - voiceBg) / 300;   // down fast, up over ~10 s
    }
    vstep(72);
    int st = wnIface->detect(wnData, buf);
    vstep(73);
    voiceChunks++;
    if ((voiceChunks & 31) == 0) {
      voiceFreeInt = heap_caps_get_free_size(MALLOC_CAP_INTERNAL);
      voiceFreePs = heap_caps_get_free_size(MALLOC_CAP_SPIRAM);
    }
    if (st > 0) {                                   // WAKENET_DETECTED: "Hi ESP"
      if ((int32_t)(millis() - voiceCooldownUntil) >= 0 && !recording) {
        if (secured) wakeRecordingBegin();         // record from the very next sound, no gap
        voiceWake = true;
        voiceCooldownUntil = millis() + 2500;      // one at a time
      }
    }
  }
  free(buf);
  voiceFinish();
}

// The end of the voice task: a task with its stack in PSRAM is deleted by the main loop (it can't delete
// itself), so it just waits; an ordinary one deletes itself.
static void voiceFinish() {
  bool caps = voiceTaskCaps;
  if (voiceOrphan && wnData) {                 // voiceStop gave up waiting for us: clean up here instead
    wnIface->destroy(wnData); wnData = nullptr;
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
    vstep(10);
    srModels = esp_srmodel_init("model");
    vstep(0);
  }
  if (!srModels) {
    voiceState = 2;
    sendLog("Voice commands need a one-time install over USB (guide: Voice commands)");
    return false;
  }
  // The "Hi ESP" model. A clip that still has the old voice command model (MultiNet) needs the new one.
  char *name = esp_srmodel_filter(srModels, ESP_WN_PREFIX, "hiesp");
  if (!name) {
    voiceState = 2;
    esp_srmodel_deinit(srModels); srModels = nullptr;   // read the partition again after an install
    sendLog("\"Hi ESP\" needs its speech model: install it from the Video screen (over Wi-Fi)");
    return false;
  }
  if (heap_caps_get_free_size(MALLOC_CAP_SPIRAM) < 800000) {
    voiceState = 3;
    sendLog("Not enough memory for voice commands right now (stop the video and try again)");
    return false;
  }
  // The speech engine also needs ordinary (internal) memory, which Wi-Fi and Bluetooth use a lot of
  if (heap_caps_get_free_size(MALLOC_CAP_INTERNAL) < 40000 || heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL) < 16000) {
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
  wnIface = esp_wn_handle_from_name(name);
  if (!wnIface) { voiceState = 2; sendLog("\"Hi ESP\": this speech model can't be used; install it again"); return false; }
  // In PSRAM: ordinary memory is scarce with Wi-Fi, Bluetooth, the camera and the speech engine all running.
  // Kept for the next start once made (the video's sound task may hand samples to it at any time).
  if (!voiceStream) voiceStream = xStreamBufferCreateWithCaps(16384, 1024, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
  if (!voiceStream) voiceStream = xStreamBufferCreate(16384, 1024);
  if (!voiceStream) {                          // nothing else has been taken yet; voiceLoop tries again in 30 s
    voiceState = 3;
    sendLog("Not enough memory for voice commands right now (sound buffer); trying again in 30 s");
    return false;
  }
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
    if (wnData) { wnIface->destroy(wnData); wnData = nullptr; }
  }
  voiceRun = false;
  if (voiceMicOn) { micRelease(MIC_VOICE); voiceMicOn = false; }
  voiceState = 0;
  voiceStep = 0; voiceGuard = 0;
  cpuUpdate();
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

void voiceApplyConfig(const CfgDoc &doc) {
  bool v = cfgB(doc, "voice", voiceWanted);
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
    sendLog("The clip restarted while listening for \"Hi ESP\", so it's off for now. Switch Listen for \"Hi ESP\" off and on to try again.");
  }
  if (voiceRun && voiceFailed && voiceDone) {    // the engine couldn't be set up (or had no sound buffer)
    voiceReap();
    if (wnData) { wnIface->destroy(wnData); wnData = nullptr; }   // the task has finished: safe to free here
    if (voiceMicOn) { micRelease(MIC_VOICE); voiceMicOn = false; }        // exactly once: voiceMicOn says we hold it
    voiceRun = false; voiceGuard = 0; voiceStep = 0; voiceState = 3;
    cpuUpdate();
    sendLog("Voice commands couldn't start (memory); trying again in 30 s");
    if (secured) sendStatus();
  }
  if (voiceRun && voiceCreated && !voiceMicOn && !voiceQuit) {   // engine ready: microphone on, listening
    if (!micAcquire(MIC_VOICE)) {                        // never claim to listen without the microphone
      voiceStop();                              // (stops the task, frees the engine; voiceMicOn stays false)
      voiceState = 3;
      sendLog("Voice commands: the microphone failed to start; trying again in 30 s");
      if (secured) sendStatus();
      return;
    }
    voiceMicOn = true;
    voiceState = 1;
    char m[96];
    snprintf(m, sizeof m, "Listening for \"Hi ESP\" (WakeNet, threshold %.2f)", voiceThreshold);
    sendLog(m);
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
  if (!voiceWake) return;
  voiceWake = false;
  if (!(recording && recFromFeed && recordPurpose == 2)) {   // the voice task couldn't start the recording
    sendLog(secured ? "Heard \"Hi ESP\", but the microphone is busy" : "Heard \"Hi ESP\", but the phone isn't connected");
    beepKind(3);
    return;
  }
  sendLog("Heard \"Hi ESP\": listening");
  led(true);
  sendEvent(EV_TALK_START, 2);
  beepKind(9);                                      // (if a speaker is fitted; recorded too, which is harmless)
}

void voiceStopAll() { voiceStop(); }
