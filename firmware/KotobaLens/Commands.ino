// Kotoba Lens clip firmware: commands and settings from the phone.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// ---------------------------------------------------------------------
//  Commands from the phone
// ---------------------------------------------------------------------
// Returns true if a hardware setting changed (the clip then restarts to use it).
bool applyConfig(const uint8_t *d, size_t n) {
  char js[CONFIG_JSON_MAX];
  if (n >= sizeof(js)) {                       // cut off: the last settings would be lost without a word
    char m[96];
    snprintf(m, sizeof m, "Warning: settings text too long (%u bytes, room for %u); raise CONFIG_JSON_MAX",
             (unsigned)n, (unsigned)sizeof(js) - 1);
    sendLog(m);
    n = sizeof(js) - 1;
  }
  memcpy(js, d, n);
  js[n] = 0;
  const uint16_t oldLook[] = {cfg.checkSec, cfg.minGapSec, cfg.maxQuietSec, cfg.threshold, cfg.autoMode,
                              cfg.restMin, cfg.restCheckMin};
  cfg.checkSec = (uint16_t)jsonNum(js, "checkSec", cfg.checkSec);
  cfg.minGapSec = (uint16_t)jsonNum(js, "minGapSec", cfg.minGapSec);
  cfg.maxQuietSec = (uint16_t)jsonNum(js, "maxQuietSec", cfg.maxQuietSec);
  cfg.threshold = (uint8_t)jsonNum(js, "threshold", cfg.threshold);
  cfg.autoMode = jsonBool(js, "auto", cfg.autoMode);
  cfg.restMin = (uint16_t)jsonNum(js, "restMin", cfg.restMin);
  cfg.restCheckMin = (uint16_t)jsonNum(js, "restCheckMin", cfg.restCheckMin);
  if (cfg.restCheckMin < 1) cfg.restCheckMin = 1;
  if (!cfg.restMin && resting) { resting = false; sendStatus(); }
  cfg.camSleep = jsonBool(js, "camSleep", cfg.camSleep);
  cfg.volume = jsonNum(js, "volume", cfg.volume);
  bool oldFlip = jsonBool(js, "flip", camVflip && camHmirror);       // older apps: one switch for both
  bool vf = jsonBool(js, "vflip", strstr(js, "\"flip\"") ? oldFlip : camVflip);
  bool hm = jsonBool(js, "hmirror", strstr(js, "\"flip\"") ? oldFlip : camHmirror);
  if (vf != camVflip || hm != camHmirror) {    // turn the picture round (photos and video)
    camVflip = vf; camHmirror = hm;
    prefs.putBool("vflip", vf); prefs.putBool("hmirror", hm);
    if (camOn && !vidRun) cameraStop();        // the next photo starts the camera the new way round
    videoCameraChanged();
  }
  videoApplyConfig(js);
  voiceApplyConfig(js);
  bool burst = jsonBool(js, "burst", cfg.burst), sdq = jsonBool(js, "sdQueue", cfg.sdQueue);
  uint16_t away = (uint16_t)jsonNum(js, "awayMin", cfg.awayMin);
  if (burst != cfg.burst || sdq != cfg.sdQueue || away != cfg.awayMin) {   // kept for the next start
    cfg.burst = burst; cfg.sdQueue = sdq; cfg.awayMin = away;
    prefs.putBool("burst", burst); prefs.putBool("sdq", sdq); prefs.putUShort("away", away);
  }
  uint32_t epoch = jsonU32(js, "epoch", 0);     // the phone's clock, for the time stamps on saved photos
  if (epoch > 1700000000) {
    struct timeval tv = {(time_t)epoch, 0};
    settimeofday(&tv, nullptr);
  }
  if (cfg.checkSec < 1) cfg.checkSec = 1;
  const uint16_t newLook[] = {cfg.checkSec, cfg.minGapSec, cfg.maxQuietSec, cfg.threshold, cfg.autoMode,
                              cfg.restMin, cfg.restCheckMin};
  if (memcmp(oldLook, newLook, sizeof newLook)) {   // kept for a restart without the phone (only when changed)
    prefs.putUShort("chk", cfg.checkSec); prefs.putUShort("gap", cfg.minGapSec);
    prefs.putUShort("quiet", cfg.maxQuietSec); prefs.putUChar("thr", cfg.threshold);
    prefs.putBool("auto", cfg.autoMode); prefs.putUShort("rest", cfg.restMin);
    prefs.putUShort("restchk", cfg.restCheckMin);
  }
  if (cfg.volume < 0) cfg.volume = 0;
  if (cfg.volume > 1) cfg.volume = 1;
  if (!cfg.camSleep) cameraStart();
  bool spk = jsonBool(js, "speaker", speakerFitted), div = jsonBool(js, "divider", dividerFitted);
  if (spk == speakerFitted && div == dividerFitted) return false;
  prefs.putBool("spk", spk);
  prefs.putBool("div", div);
  return true;
}

void handleCommand(const uint8_t *d, size_t n) {
  switch (d[0]) {
    case CMD_SET_CONFIG:
      if (applyConfig(d + 1, n - 1)) {
        sendLog("Speaker/battery setting changed: restarting the clip");
        delay(500);
        ESP.restart();
      }
      sendStatus();
      break;
    case CMD_CAPTURE: captureNow(REASON_REQUEST); break;
    case CMD_PAUSE:
      if (pauseAway) {
        // The phone is back after a pause or resume made on the clip (voice or button) while it was away. The
        // clip's choice wins: it keeps its state and tells the app, which follows it, instead of the other way round.
        uint8_t k = pauseAway;
        setPauseAway(0);
        if (k == 3) sendEvent(EV_CAPTURE, 1);       // start capturing, in Japanese mode
        else sendEvent(EV_PAUSE, k == 1 ? 1 : 0);
        sendStatus();
        break;
      }
      paused = n > 1 && d[1];
      prefs.putBool("paused", paused);         // kept through a restart (privacy: never wake up unpaused)
      if (paused) cameraStop();
      sendStatus();
      break;
    case CMD_RECORD:
      if (n >= 4) startRecording(get16(d + 1), d[3]);
      break;
    case CMD_STOP_RECORD: stopRecording(); break;
    case CMD_SPK_BEGIN:
      if (n >= 8 && spkOk) {
        spkExpected = get32(d + 1);
        spkRate = get16(d + 5);
        spkCodec = d[7];
        if (spkExpected > 16000 * 2 * 30) spkExpected = 16000 * 2 * 30;
        free(spkBuf);
        spkBuf = (uint8_t *)ps_malloc(spkExpected);
        spkLen = 0;
      }
      break;
    case CMD_SPK_CHUNK:
      if (n > 5 && spkBuf) {
        uint32_t off = get32(d + 1);
        size_t len = n - 5;
        if (off <= spkExpected && len <= spkExpected - off) {
          memcpy(spkBuf + off, d + 5, len);
          if (off + len > spkLen) spkLen = off + len;
        }
      }
      break;
    case CMD_SPK_END:
      playBuffer();
      free(spkBuf);
      spkBuf = nullptr;
      spkLen = 0;
      break;
    case CMD_BEEP: beepKind(n > 1 ? d[1] : 0); break;
    case CMD_OTA_BEGIN:
      if (n >= 37) {
        otaReset();
        otaSize = get32(d + 1);
        memcpy(otaSha, d + 5, 32);
        const esp_partition_t *next = esp_ota_get_next_update_partition(nullptr);
        if (otaSize == 0 || !next || otaSize > next->size) { sendOtaAck(0, OTA_TOO_BIG); break; }
        videoStopAll();                          // frees the video and voice memory for the update
        voiceStopAll();
        otaBuf = (uint8_t *)ps_malloc(otaSize);
        if (!otaBuf) { sendOtaAck(0, OTA_TOO_BIG); break; }
        otaActive = true;
        cameraStop();
        sendOtaAck(0, OTA_RECEIVING);
      }
      break;
    case CMD_OTA_CHUNK: otaChunk(d + 1, n - 1); break;
    case CMD_OTA_END: if (otaActive) otaFinish(); break;
    case CMD_OTA_ABORT: otaReset(); break;
    case CMD_GET_STATUS: readBattery(); sendStatus(); break;
    case CMD_SLEEP: goToSleep(); break;
    case CMD_SD_CHECK: sdCheckNow(); break;
    case CMD_WIFI_SET:
      if (n >= 3) {
        size_t sl = d[1];
        if (2 + sl < n) {
          size_t pl = d[2 + sl];
          if (3 + sl + pl <= n && sl <= 32 && pl <= 64) {
            String ns = String((const char *)(d + 2), sl), np = String((const char *)(d + 3 + sl), pl);
            if (ns == wifiSsid && np == wifiPass) { sendStatus(); break; }   // the same network: stay connected
            wifiSsid = ns; wifiPass = np;
            prefs.putString("wssid", wifiSsid);
            prefs.putString("wpass", wifiPass);
            if (wifiState != WS_OFF) wifiOff(WS_OFF);   // a different network: join it instead
            if (wifiWanted) wifiOn();
            sendStatus();
          }
        }
      }
      break;
    case CMD_WIFI:
      wifiWanted = n > 1 && d[1];
      if (wifiWanted) { if (wifiState == WS_FAILED) wifiState = WS_OFF; wifiOn(); }
      else if (wifiState != WS_OFF) { wifiOff(WS_OFF); sendStatus(); }
      break;
    case CMD_PHOTO_DONE: if (n > 1) photoDone(d[1]); break;
    case CMD_VIDEO:
      if (n > 1) {
        if (d[1] == VIDEO_START) videoStartRecording(false);
        else if (d[1] == VIDEO_STOP) videoStopRecording("stopped from the app");
        else if (d[1] == VIDEO_NEW_KEY) videoNewPageKey();
        sendStatus();
      }
      break;
    default: break;
  }
}

void processRx() {
  RxMsg m;
  int handled = 0;
  while (handled < 32 && xQueueReceive(rxQueue, &m, 0) == pdTRUE) {
    if (m.len > 0) handleCommand(m.data, m.len);
    free(m.data);
    handled++;
  }
}
