// Kotoba Lens clip firmware: the microphone and the optional speaker.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// ---------------------------------------------------------------------
//  Microphone (built into the camera board): record, then send
// ---------------------------------------------------------------------
bool micBegin() {
  if (!MIC_ENABLED) return false;
  mic.setPinsPdmRx(PIN_MIC_CLK, PIN_MIC_DATA);
  return mic.begin(I2S_MODE_PDM_RX, 16000, I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_MONO);
}

// The microphone is shared by talking, video sound and voice commands: on while anyone needs it. Each owner
// (mic_owners.h) holds it at most once, so releasing twice, or after a failed acquire, does nothing.
static MicOwners micOwners;
bool micAcquire(uint8_t who) {
  if (micOwners.has(who)) return true;
  if (micOwners.needsStart(who) && !micBegin()) return false;
  micOwners.add(who);
  return true;
}
void micRelease(uint8_t who) {
  if (micOwners.remove(who)) mic.end();
}

// ---- Recordings: Talk, a spoken answer, or what follows "Hi ESP" (talk_recorder.h). One reader of the microphone
// at a time feeds it: the voice task while it's listening, otherwise the main loop. Only the main loop finishes
// and sends one. Every change goes through this lock, held only for as long as one block takes to copy.
static TalkRecorder talk;
static StaticSemaphore_t talkLockMem;
static SemaphoreHandle_t talkLock = nullptr;
struct TalkGuard {
  TalkGuard() { xSemaphoreTake(talkLock, portMAX_DELAY); }
  ~TalkGuard() { xSemaphoreGive(talkLock); }
};
MicLevel micLevel;                           // used by whoever reads the microphone (never both)

void talkInit() {
  talkLock = xSemaphoreCreateMutexStatic(&talkLockMem);
  talk.cap = 16000 * 12;                     // 12 s of mu-law audio
  talk.buf[0] = (uint8_t *)ps_malloc(talk.cap);
  talk.buf[1] = (uint8_t *)ps_malloc(talk.cap);   // so "Hi ESP" can record while the last one is being sent
}
bool talking() { return talk.active(); }
bool talkFromLoop() { return talk.active() && talk.source == FROM_LOOP; }
bool talkAutoEnd() { return talk.autoEnd; }

// Voice task, on "Hi ESP": record from the very next sound, so nothing between it and your words is lost ("Hi ESP
// start recording" in one go works). During a video that sound is the video's. Stops when you stop speaking.
bool wakeRecordingBegin() {
  TalkGuard g;
  return micOk && talk.begin(FROM_VOICE, PURPOSE_WAKE, 10500, true, 0, micLevel.room, micLevel.gain, millis());
}

// Voice task: one block while recording, already levelled. [speech]: the neural detector's answer (-1: not in use).
void voiceFeedRecord(const int16_t *s, int n, int speech) {
  TalkGuard g;
  talk.feed(FROM_VOICE, s, n, micLevel.raw, speech);
}
bool talkIsWake() { return talk.active() && talk.purpose == PURPOSE_WAKE; }

// From the button or the app. [untilQuiet]: stops when you stop speaking (a yes or no), otherwise at maxMs.
void startRecording(uint16_t maxMs, uint8_t purpose, bool untilQuiet) {
  if (!micOk || talking()) return;
  if (vidRec) { sendLog("The microphone is recording video sound: stop the video to talk"); beepKind(3); return; }
  bool viaVoice = voiceListening();            // it's reading the microphone already
  if (!viaVoice) {
    if (!micAcquire(MIC_TALK)) { sendLog("Microphone failed to start"); return; }
    int16_t junk[400];                         // the first ~25 ms are noise
    mic.readBytes((char *)junk, sizeof(junk));
    micLevel.restart();
  }
  uint32_t ms = maxMs < 500 ? 500 : (maxMs > 12000 ? 12000 : maxMs);
  bool ok;
  {
    TalkGuard g;
    ok = talk.begin(viaVoice ? FROM_VOICE : FROM_LOOP, purpose, ms, untilQuiet, 300, micLevel.room, micLevel.gain, millis());
  }
  if (ok) led(true); else micRelease(MIC_TALK);
}

void stopRecording() {
  TalkResult r;
  {
    TalkGuard g;
    if (!talk.take(&r)) return;
  }
  led(false);
  micRelease(MIC_TALK);                        // (does nothing if the voice task was reading it)
  if (r.purpose == PURPOSE_WAKE) {
    char m[110];
    if (!r.heard && r.peak < 600) {            // silence after "Hi ESP": send next to nothing
      if (r.len > 100) r.len = 100;            // (the app calls it too short, without asking Gemini)
      snprintf(m, sizeof m, "%s: nothing heard after it (loudest %d)", voiceWordName(), (int)r.peak);
    } else if (!r.heard) {
      snprintf(m, sizeof m, "%s: speech end not clear (background %d, loudest %d); sending %.0f s", voiceWordName(),
               (int)r.noise, (int)r.peak, r.len / 16000.0f);
    } else {                                   // levels, to tune the end-of-speech check if needed
      snprintf(m, sizeof m, "%s: recorded %.1f s (background %d, loudest %d%s)", voiceWordName(), r.len / 16000.0f,
               (int)r.noise, (int)r.peak, r.neural ? ", neural detector" : "");
    }
    sendLog(m);
  }
  sendEvent(EV_TALK_END, r.purpose);
  uint8_t extra[4];
  put16(extra, 16000); extra[2] = CODEC_MULAW; extra[3] = r.purpose;
  micId++;
  sendBlob(MSG_MIC_BEGIN, MSG_MIC_CHUNK, MSG_MIC_END, micId, r.data, r.len, extra, 4);
  TalkGuard g;
  talk.sent();
}

// The phone went away while you were talking (or after "Hi ESP"): there's nothing to send the recording to, so
// drop it and give the microphone back. Called from the main loop (never from the Bluetooth callback).
void abortRecording() {
  {
    TalkGuard g;
    if (!talk.drop()) return;
  }
  micRelease(MIC_TALK);
  led(false);
}

void recordStep() {
  if (talkFromLoop()) {
    static int16_t buf[512];
    size_t got = mic.readBytes((char *)buf, sizeof(buf)) / 2;
    micLevel.process(buf, got, true);
    TalkGuard g;
    talk.feed(FROM_LOOP, buf, got, micLevel.raw, -1);
  }
  // A "Hi ESP" recording isn't finished before voiceLoop has told the phone about the wake-up: after a long job
  // (sending a photo) a short command could already be over, and was then followed by a false "microphone is busy"
  if (talk.due(millis()) && !(talk.purpose == PURPOSE_WAKE && voiceWakePending())) stopRecording();
}

// ---------------------------------------------------------------------
//  Optional speaker: plays audio the phone sends, and beeps
// ---------------------------------------------------------------------
void setSpkRate(uint32_t rate) {
  if (rate == i2sRate) return;
  spk.configureTX(rate, I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_STEREO);
  i2sRate = rate;
}

// While the clip's speaker plays (and a moment after), "Hi ESP" isn't listened for, so the clip can't wake itself.
volatile bool spkBusy = false;
volatile uint32_t spkQuietUntil = 0;
static void spkDone() { spkQuietUntil = millis() + 600; spkBusy = false; }

// Speech from the phone plays on its own task, so the clip goes on doing everything else meanwhile, and it can be
// stopped. The main loop starts it and is the only one that beeps; the two never use the speaker at the same time.
struct Speech { uint8_t *buf; uint32_t len; uint16_t rate; uint8_t codec; };
static Speech spkNow = {}, spkNext = {};            // playing (the task's until spkPlaying is false), and waiting
static std::atomic<bool> spkPlaying{false}, spkStopNow{false};
static TaskHandle_t spkTaskH = nullptr;
static uint8_t beepNext = 0;                        // a beep asked for while it played (its kind + 1), for after it

static void playSpeech() {                           // (spkNow)
  const Speech &p = spkNow;
  setSpkRate(p.rate);
  const int vol = (int)(cfg.volume * 256);
  int16_t out[512];
  size_t samples = p.codec == CODEC_MULAW ? p.len : p.len / 2;
  size_t i = 0;
  while (i < samples && !spkStopNow) {
    size_t n = 0;
    while (n < 512 && i < samples) {
      int32_t s = p.codec == CODEC_MULAW ? muLawDecode(p.buf[i]) : (int16_t)get16(p.buf + 2 * i);
      int16_t v = (int16_t)((s * vol) >> 8);
      out[n++] = v; out[n++] = v;
      i++;
    }
    spk.write((const uint8_t *)out, n * 2);
  }
  memset(out, 0, sizeof(out));
  for (int k = 0; k < 4; k++) spk.write((const uint8_t *)out, sizeof(out));
  spkDone();
}

static void spkFinish() {
  playSpeech();
  free(spkNow.buf);
  spkNow = {};
  spkPlaying = false;                               // last: the main loop may use the speaker from here on
}
static void spkTask(void *) {
  while (true) { ulTaskNotifyTake(pdTRUE, portMAX_DELAY); spkFinish(); }
}

// All of it has arrived (CMD_SPK_END): play it, after what is playing now.
void playBuffer() {
  if (!spkOk || !spkBuf || spkLen == 0) return;
  free(spkNext.buf);
  spkNext = {spkBuf, spkLen, spkRate, spkCodec};
  spkBuf = nullptr;                                 // (it's freed when it has played)
  speechStep();
}

// Main loop: starts what is waiting once the speaker is free.
void speechStep() {
  if (spkPlaying) return;
  if (beepNext) { uint8_t k = beepNext - 1; beepNext = 0; beepKind(k); }
  if (!spkNext.buf) return;
  spkNow = spkNext; spkNext = {};
  spkStopNow = false;
  spkBusy = true;
  spkPlaying = true;
  // (its stack in PSRAM: ordinary memory is scarce. Made at the first speech and kept)
  if (!spkTaskH && xTaskCreatePinnedToCoreWithCaps(spkTask, "speech", 4096, nullptr, 3, &spkTaskH, 1,
                                                   MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT) != pdPASS) spkTaskH = nullptr;
  if (spkTaskH) xTaskNotifyGive(spkTaskH);
  else spkFinish();                                 // no memory for the task: play it here, as before
}

// Stops it within a tenth of a second, and forgets what was waiting.
void speechStop() {
  free(spkNext.buf); spkNext = {};
  if (spkPlaying) spkStopNow = true;
}

void beep(int hz, int ms) {
  if (!spkOk) return;
  spkBusy = true;
  setSpkRate(16000);
  const int vol = (int)(cfg.volume * 6000);
  int16_t out[320];
  int total = 16 * ms, done = 0;
  while (done < total) {
    int n = 0;
    while (n < 320 && done < total) {
      float env = done < 160 ? done / 160.0f : (total - done < 160 ? (total - done) / 160.0f : 1.0f);
      int16_t v = (int16_t)(sinf(2 * PI * hz * done / 16000.0f) * vol * env);
      out[n++] = v; out[n++] = v; done++;
    }
    spk.write((const uint8_t *)out, n * 2);
  }
  spkDone();
}

void beepKind(uint8_t kind) {
  if (spkPlaying) { beepNext = kind + 1; return; }   // after the speech
  switch (kind) {
    case 1: beep(660, 90); delay(50); beep(880, 120); break;    // ready / resumed
    case 2: beep(880, 90); delay(50); beep(440, 150); break;    // paused
    case 3: beep(330, 250); break;                              // error
    case 4: beep(990, 80); break;                               // your turn (quiz)
    case 5: beep(660, 70); delay(40); beep(990, 70); delay(40); beep(990, 70); break;   // video started
    case 6: beep(990, 70); delay(40); beep(660, 70); delay(40); beep(440, 120); break;  // video stopped
    case 9: beep(880, 60); delay(20); beep(1319, 90); break;     // "Hi ESP" heard: listening for your question
    default: beep(880, 60); break;
  }
}
