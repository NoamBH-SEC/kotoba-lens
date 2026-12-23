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
static SpeechEnd vad;                        // speech_end.h: when you've finished speaking
static bool recNeural = false;               // the neural detector judged this recording (for the log)
// The room's background at the boosted level, learned by the voice task while it listens for "Hi ESP". The
// boost (up to 16x) lifts a quiet room's hiss to about 1000, so speech is judged against this, not a fixed level.
volatile float voiceBg = 600;

// Voice task, on "Hi ESP": start recording from the very next sound.
bool wakeRecordingBegin() {
  if (!micOk || !micBuf || recording) return false;
  micLen = 0;
  recordStart = millis();
  vad.begin(voiceBg, recordStart);
  recordMaxMs = 10500;
  recordPurpose = 2;
  recAuto = true; recFeedDone = false; recFromFeed = true; recNeural = false;
  recording = true;
  return true;
}

// Voice task: the sound after "Hi ESP" (raw, as the microphone gave it), the voice engine's gain, and the neural
// detector's answer for this block (-1: not in use).
void voiceFeedRecord(const int16_t *s, int n, float gain, int speech) {
  if (!recording || !recFromFeed || recFeedDone) return;
  // Sent at the same boosted level the voice engine hears (the raw microphone is very quiet), so Gemini gets
  // clear speech
  for (int i = 0; i < n && micLen < MIC_MAX; i++) {
    int32_t v = (int32_t)(s[i] * gain);
    micBuf[micLen++] = muLawEncode((int16_t)(v > 32767 ? 32767 : (v < -32768 ? -32768 : v)));
  }
  if (speech >= 0) recNeural = true;
  if (vad.step(soundLevel(s, n) * gain, millis(), speech) || micLen >= MIC_MAX) recFeedDone = true;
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
  if (recAuto && !vad.heard) {
    char m[96];
    if (vad.peak < 600) {                       // silence after "Hi ESP": send next to nothing
      if (micLen > 100) micLen = 100;          // (the app calls it too short, without asking Gemini)
      snprintf(m, sizeof m, "Hi ESP: nothing heard after it (loudest %d)", (int)vad.peak);
    } else snprintf(m, sizeof m, "Hi ESP: speech end not clear (background %d, loudest %d); sending %.0f s", (int)vad.noise, (int)vad.peak, micLen / 16000.0f);
    sendLog(m);
  } else if (recAuto) {                        // levels, to tune the end-of-speech check if needed
    char m[96];
    snprintf(m, sizeof m, "Hi ESP: recorded %.1f s (background %d, loudest %d%s)", micLen / 16000.0f, (int)vad.noise, (int)vad.peak,
             recNeural ? ", neural detector" : "");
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
  if (recFromFeed) {
    // Not before voiceLoop has told the phone about the wake-up: after a long job (sending a photo) a short
    // command could already be over, and was then sent first and followed by a false "microphone is busy"
    if (!voiceWakePending() && (recFeedDone || millis() - recordStart >= recordMaxMs + 1000)) stopRecording();
    return;
  }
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
    case 9: beep(880, 60); delay(20); beep(1319, 90); break;     // "Hi ESP" heard: listening for your question
    default: beep(880, 60); break;
  }
}
