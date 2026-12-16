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

// ---- "Hi ESP" recordings: started by the voice task the moment it hears "Hi ESP" and filled from the same
// sound it listens to, so nothing between "Hi ESP" and your words is lost ("Hi ESP start recording" in one go
// works). They stop by themselves when you stop speaking. During a video that sound is the video's.
static bool recAuto = false;                 // stops at the end of speech
volatile bool recFromFeed = false;           // the samples come from voiceFeedRecord, not recordStep
volatile bool recFeedDone = false;           // voiceFeedRecord says the speech ended (the main loop sends it)
static float vadNoise = 0, vadPeak = 0;
// The room's background at the boosted level, learned by the voice task while it listens for "Hi ESP". The
// boost (up to 16x) lifts a quiet room's hiss to about 1000, so speech is judged against this, not a fixed level.
volatile float voiceBg = 600;
static uint32_t vadLastLoud = 0;
static int vadLoudBlocks = 0;
static bool vadHeard = false;

// Levels are measured after the voice task's automatic gain, which brings speech to about 2000-6000 whatever
// the microphone's distance; the room's background is learned as it goes, starting from a low guess (so
// speaking straight away still counts as speech).
static bool vadStep(const int16_t *s, int n, float gain) {
  if (n <= 0) return false;
  int64_t sum = 0;
  for (int i = 0; i < n; i++) sum += (int32_t)s[i] * s[i];
  float g = sqrtf((float)sum / n) * gain;
  if (g > vadPeak) vadPeak = g;
  float floorLevel = vadNoise * 2.2f > 600 ? vadNoise * 2.2f : 600;
  bool loud = g > floorLevel;
  // Follows the background down quickly and up slowly, also while "loud", so it can never get stuck below a
  // noisy room and take the room for speech forever (which kept every recording going for the full 10 s)
  vadNoise = g < vadNoise ? (vadNoise * 3 + g) / 4 : vadNoise + (g - vadNoise) / (loud ? 1500 : 64);
  uint32_t now = millis();
  if (loud) { vadLastLoud = now; if (++vadLoudBlocks >= 2) vadHeard = true; }
  uint32_t el = now - recordStart;
  if (el > 10000) return true;                 // 10 s at most
  if (!vadHeard) return el > 5000;             // nothing said within 5 s
  return now - vadLastLoud > 1000;             // 1 s quiet after speaking
}

// Voice task, on "Hi ESP": start recording from the very next sound.
bool wakeRecordingBegin() {
  if (!micOk || !micBuf || recording) return false;
  vadNoise = voiceBg < 100 ? 100 : voiceBg; vadPeak = 0; vadLoudBlocks = 0; vadHeard = false;
  micLen = 0;
  recordStart = millis();
  vadLastLoud = recordStart;
  recordMaxMs = 10500;
  recordPurpose = 2;
  recAuto = true; recFeedDone = false; recFromFeed = true;
  recording = true;
  return true;
}

// Voice task: the sound after "Hi ESP" (raw, as the microphone gave it), and the voice engine's gain.
void voiceFeedRecord(const int16_t *s, int n, float gain) {
  if (!recording || !recFromFeed || recFeedDone) return;
  // Sent at the same boosted level the voice engine hears (the raw microphone is very quiet), so Gemini gets
  // clear speech
  for (int i = 0; i < n && micLen < MIC_MAX; i++) {
    int32_t v = (int32_t)(s[i] * gain);
    micBuf[micLen++] = muLawEncode((int16_t)(v > 32767 ? 32767 : (v < -32768 ? -32768 : v)));
  }
  if (vadStep(s, n, gain) || micLen >= MIC_MAX) recFeedDone = true;
}

void startRecording(uint16_t maxMs, uint8_t purpose) {
  if (!micOk || !micBuf || recording) return;
  if (vidRec) { sendLog("The microphone is recording video sound: stop the video to talk"); beepKind(3); return; }
  if (!micAcquire(MIC_TALK)) { sendLog("Microphone failed to start"); return; }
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
  micRelease(MIC_TALK);                        // the microphone is off unless someone needs it ("Hi ESP"
                                               // recordings never took it: a no-op for them)
  if (recAuto && !vadHeard) {
    char m[96];
    if (vadPeak < 600) {                       // silence after "Hi ESP": send next to nothing
      if (micLen > 100) micLen = 100;          // (the app calls it too short, without asking Gemini)
      snprintf(m, sizeof m, "Hi ESP: nothing heard after it (loudest %d)", (int)vadPeak);
    } else snprintf(m, sizeof m, "Hi ESP: speech end not clear (loudest %d); sending 5 s", (int)vadPeak);
    sendLog(m);
  } else if (recAuto) {                        // levels, to tune the end-of-speech check if needed
    char m[96];
    snprintf(m, sizeof m, "Hi ESP: recorded %.1f s (background %d, loudest %d)", micLen / 16000.0f, (int)vadNoise, (int)vadPeak);
    sendLog(m);
  }
  recAuto = false; recFromFeed = false; recFeedDone = false;
  sendEvent(EV_TALK_END, recordPurpose);
  uint8_t extra[4];
  put16(extra, 16000); extra[2] = CODEC_MULAW; extra[3] = recordPurpose;
  micId++;
  sendBlob(MSG_MIC_BEGIN, MSG_MIC_CHUNK, MSG_MIC_END, micId, micBuf, micLen, extra, 4);
}

// The phone went away while you were talking (or after "Hi ESP"): there's nothing to send the recording to, so
// drop it and give the microphone back. Called from the main loop (never from the Bluetooth callback).
void abortRecording() {
  if (!recording) return;
  recording = false;
  micRelease(MIC_TALK);
  recAuto = false; recFromFeed = false; recFeedDone = false;
  micLen = 0;
  led(false);
}

void recordStep() {
  static int16_t buf[512];
  if (recFromFeed) { if (recFeedDone || millis() - recordStart >= recordMaxMs + 1000) stopRecording(); return; }
  size_t got = mic.readBytes((char *)buf, sizeof(buf)) / 2;
  for (size_t i = 0; i < got && micLen < MIC_MAX; i++) micBuf[micLen++] = muLawEncode(buf[i]);
  if (micLen >= MIC_MAX || millis() - recordStart >= recordMaxMs) stopRecording();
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
