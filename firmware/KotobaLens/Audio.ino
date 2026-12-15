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
  micRelease();                                // the microphone is off unless someone needs it
  sendEvent(EV_TALK_END, recordPurpose);
  uint8_t extra[4];
  put16(extra, 16000); extra[2] = CODEC_MULAW; extra[3] = recordPurpose;
  micId++;
  sendBlob(MSG_MIC_BEGIN, MSG_MIC_CHUNK, MSG_MIC_END, micId, micBuf, micLen, extra, 4);
}

void recordStep() {
  static int16_t buf[512];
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

void playBuffer() {
  if (!spkOk || !spkBuf || spkLen == 0) return;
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
}

void beep(int hz, int ms) {
  if (!spkOk) return;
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
    default: beep(880, 60); break;
  }
}
