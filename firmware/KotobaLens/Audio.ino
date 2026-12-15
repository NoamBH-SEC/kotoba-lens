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

// The microphone is shared by talking, video sound and voice commands: on while anyone needs it.
static int micUsers = 0;
bool micAcquire() {
  if (micUsers == 0 && !micBegin()) return false;
  micUsers++;
  return true;
}
void micRelease() {
  if (micUsers > 0 && --micUsers == 0) mic.end();
}

// ---- "Hi ESP" recordings: they stop by themselves when you stop speaking (no button). During a video the
// microphone belongs to the video, so the question is taken from the video's sound (via the voice task).
static bool recAuto = false;                 // stops at the end of speech
volatile bool recFromFeed = false;           // the samples come from voiceFeedRecord (video running), not recordStep
volatile bool recFeedDone = false;           // voiceFeedRecord says the speech ended (the main loop sends it)
static uint32_t vadNoise = 0, vadLastLoud = 0;
static int vadLoudBlocks = 0;
static bool vadHeard = false;

static void vadReset() { vadNoise = 0; vadLastLoud = millis(); vadLoudBlocks = 0; vadHeard = false; }

// True when an automatic recording should end: about 1.2 s quiet after speech, nothing said within 5 s,
// or 10 s in all. "Loud" is measured against the room's own background level, learned as it goes.
static bool vadStep(const int16_t *s, int n) {
  if (n <= 0) return false;
  int64_t sum = 0;
  for (int i = 0; i < n; i++) sum += (int32_t)s[i] * s[i];
  uint32_t rms = (uint32_t)sqrtf((float)sum / n);
  if (vadNoise == 0) vadNoise = rms < 20 ? 20 : rms;
  bool loud = rms > vadNoise * 3 && rms > 120;
  if (!loud) vadNoise = rms < vadNoise ? (vadNoise * 7 + rms) / 8 : vadNoise + 1;   // follows quiet down fast, up slowly
  uint32_t now = millis();
  if (loud) { vadLastLoud = now; if (++vadLoudBlocks >= 3) vadHeard = true; }
  uint32_t el = now - recordStart;
  if (el > 10000) return true;
  if (!vadHeard) return el > 5000;
  return now - vadLastLoud > 1200;
}

// Called by the voice task with the video's sound while an automatic recording runs during a video.
void voiceFeedRecord(const int16_t *s, int n) {
  if (!recording || !recFromFeed || recFeedDone) return;
  for (int i = 0; i < n && micLen < MIC_MAX; i++) micBuf[micLen++] = muLawEncode(s[i]);
  if (vadStep(s, n) || micLen >= MIC_MAX) recFeedDone = true;
}

// "Hi ESP": record the question that follows, ending when you stop speaking.
void startWakeRecording() {
  if (!micOk || !micBuf || recording) return;
  vadReset();
  if (vidRec) {                                // the video owns the microphone: take its sound instead
    micLen = 0;
    recordStart = millis();
    recordMaxMs = 10500;
    recordPurpose = 2;
    recAuto = true; recFromFeed = true; recFeedDone = false;
    recording = true;
    led(true);
    return;
  }
  recAuto = true;
  startRecording(10500, 2);
  if (!recording) recAuto = false;
}

void startRecording(uint16_t maxMs, uint8_t purpose) {
  if (!micOk || !micBuf || recording) return;
  if (vidRec) { sendLog("The microphone is recording video sound: stop the video to talk"); beepKind(3); return; }
  if (!micAcquire()) { sendLog("Microphone failed to start"); return; }
  int16_t junk[400];                           // the first ~25 ms are noise
  mic.readBytes((char *)junk, sizeof(junk));
  micLen = 0;
  recordStart = millis();
  recordMaxMs = maxMs < 500 ? 500 : (maxMs > 12000 ? 12000 : maxMs);
  recordPurpose = purpose;
  recording = true;
  led(true);
}

void stopRecording() {
  if (!recording) return;
  recording = false;
  led(false);
  if (!recFromFeed) micRelease();              // the microphone is off unless someone needs it
  if (recAuto && !vadHeard) {                  // nothing was said after "Hi ESP": send next to nothing
    if (micLen > 100) micLen = 100;            // (the app calls it too short, without asking Gemini)
    sendLog("Hi ESP: no question heard after it");
  }
  recAuto = false; recFromFeed = false; recFeedDone = false;
  sendEvent(EV_TALK_END, recordPurpose);
  uint8_t extra[4];
  put16(extra, 16000); extra[2] = CODEC_MULAW; extra[3] = recordPurpose;
  micId++;
  sendBlob(MSG_MIC_BEGIN, MSG_MIC_CHUNK, MSG_MIC_END, micId, micBuf, micLen, extra, 4);
}

void recordStep() {
  static int16_t buf[512];
  if (recFromFeed) { if (recFeedDone || millis() - recordStart >= recordMaxMs + 1000) stopRecording(); return; }
  size_t got = mic.readBytes((char *)buf, sizeof(buf)) / 2;
  for (size_t i = 0; i < got && micLen < MIC_MAX; i++) micBuf[micLen++] = muLawEncode(buf[i]);
  if (micLen >= MIC_MAX || millis() - recordStart >= recordMaxMs || (recAuto && vadStep(buf, (int)got))) stopRecording();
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

void playBuffer() {
  if (!spkOk || !spkBuf || spkLen == 0) return;
  spkBusy = true;
  setSpkRate(spkRate);
  const int vol = (int)(cfg.volume * 256);
  int16_t out[512];
  size_t samples = spkCodec == CODEC_MULAW ? spkLen : spkLen / 2;
  size_t i = 0;
  while (i < samples) {
    size_t n = 0;
    while (n < 512 && i < samples) {
      int32_t s = spkCodec == CODEC_MULAW ? muLawDecode(spkBuf[i]) : (int16_t)get16(spkBuf + 2 * i);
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
  switch (kind) {
    case 1: beep(660, 90); delay(50); beep(880, 120); break;    // ready / resumed
    case 2: beep(880, 90); delay(50); beep(440, 150); break;    // paused
    case 3: beep(330, 250); break;                              // error
    case 4: beep(990, 80); break;                               // your turn (quiz)
    case 5: beep(660, 70); delay(40); beep(990, 70); delay(40); beep(990, 70); break;   // video started
    case 6: beep(990, 70); delay(40); beep(660, 70); delay(40); beep(440, 120); break;  // video stopped
    case 7: beep(523, 70); delay(30); beep(659, 70); delay(30); beep(784, 70); delay(30); beep(1047, 140); break;   // voice, phone away: photos on
    case 8: beep(1047, 70); delay(30); beep(784, 70); delay(30); beep(659, 70); delay(30); beep(523, 140); break;   // voice, phone away: photos paused
    case 9: beep(880, 60); delay(20); beep(1319, 90); break;     // "Hi ESP" heard: listening for your question
    default: beep(880, 60); break;
  }
}
