// Kotoba Lens clip firmware: commands and settings from the phone.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// ---------------------------------------------------------------------
//  Commands from the phone
// ---------------------------------------------------------------------
// Returns true if a hardware setting changed (the clip then restarts to use it). The whole settings text is
// checked first (config_parse.h): if anything is wrong nothing is applied, and the app's log says why.
bool applyConfig(const uint8_t *d, size_t n) {
  static CfgDoc doc;                           // (static: about 1.5 KB, kept off the main loop's stack)
  char err[120];
  if (!cfgReadSettings(d, n, CONFIG_JSON_MAX - 1, &doc, err, sizeof err)) {
    char m[160];
    snprintf(m, sizeof m, "Settings from the phone rejected, nothing changed: %s", err);
    sendLog(m);
    return false;
  }
  const uint16_t oldLook[] = {cfg.checkSec, cfg.minGapSec, cfg.maxQuietSec, cfg.threshold, cfg.autoMode,
                              cfg.restMin, cfg.restCheckMin};
  cfg.checkSec = cfgU16(doc, "checkSec", cfg.checkSec);
  cfg.minGapSec = cfgU16(doc, "minGapSec", cfg.minGapSec);
  cfg.maxQuietSec = cfgU16(doc, "maxQuietSec", cfg.maxQuietSec);
  cfg.threshold = cfgU8(doc, "threshold", cfg.threshold);
  cfg.autoMode = cfgB(doc, "auto", cfg.autoMode);
  cfg.restMin = cfgU16(doc, "restMin", cfg.restMin);
  cfg.restCheckMin = cfgU16(doc, "restCheckMin", cfg.restCheckMin);
  if (!cfg.restMin && resting) { resting = false; sendStatus(); }
  cfg.camSleep = cfgB(doc, "camSleep", cfg.camSleep);
  cfg.volume = cfgF(doc, "volume", cfg.volume);
  bool oldFlip = cfgB(doc, "flip", camVflip && camHmirror);         // older apps: one switch for both
  bool vf = cfgB(doc, "vflip", doc.has("flip") ? oldFlip : camVflip);
  bool hm = cfgB(doc, "hmirror", doc.has("flip") ? oldFlip : camHmirror);
  if (vf != camVflip || hm != camHmirror) {    // turn the picture round (photos and video)
    camVflip = vf; camHmirror = hm;
    prefs.putBool("vflip", vf); prefs.putBool("hmirror", hm);
    if (camOn && !vidRun) cameraStop();        // the next photo starts the camera the new way round
    videoCameraChanged();
  }
  videoApplyConfig(doc);
  voiceApplyConfig(doc);
  phoneAcks = cfgB(doc, "ack", false);         // (an older app doesn't send it)
  bool burst = cfgB(doc, "burst", cfg.burst), sdq = cfgB(doc, "sdQueue", cfg.sdQueue);
  uint16_t away = cfgU16(doc, "awayMin", cfg.awayMin);
  if (burst != cfg.burst || sdq != cfg.sdQueue || away != cfg.awayMin) {   // kept for the next start
    cfg.burst = burst; cfg.sdQueue = sdq; cfg.awayMin = away;
    prefs.putBool("burst", burst); prefs.putBool("sdq", sdq); prefs.putUShort("away", away);
  }
  uint32_t epoch = cfgU32(doc, "epoch", 0);     // the phone's clock, for the time stamps on saved photos
  if (epoch > 1700000000) {
    struct timeval tv = {(time_t)epoch, 0};
    settimeofday(&tv, nullptr);
  }
  const uint16_t newLook[] = {cfg.checkSec, cfg.minGapSec, cfg.maxQuietSec, cfg.threshold, cfg.autoMode,
                              cfg.restMin, cfg.restCheckMin};
  if (memcmp(oldLook, newLook, sizeof newLook)) {   // kept for a restart without the phone (only when changed)
    prefs.putUShort("chk", cfg.checkSec); prefs.putUShort("gap", cfg.minGapSec);
    prefs.putUShort("quiet", cfg.maxQuietSec); prefs.putUChar("thr", cfg.threshold);
    prefs.putBool("auto", cfg.autoMode); prefs.putUShort("rest", cfg.restMin);
    prefs.putUShort("restchk", cfg.restCheckMin);
  }
  if (!cfg.camSleep && !paused) cameraStart();
  bool spk = cfgB(doc, "speaker", speakerFitted), div = cfgB(doc, "divider", dividerFitted);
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
        restartClip();
      }
      sendStatus();
      break;
    case CMD_CAPTURE: captureNow(REASON_REQUEST); break;
    case CMD_PAUSE:
      phoneListens = true;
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
      if (n >= 4) startRecording(get16(d + 1), d[3], n >= 5 && (d[4] & RECORD_UNTIL_QUIET));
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
    case CMD_SPK_STOP: free(spkBuf); spkBuf = nullptr; spkLen = 0; speechStop(); break;
    case CMD_BEEP: beepKind(n > 1 ? d[1] : 0); break;
    case CMD_OTA_BEGIN:
      if (n >= 37) {
        otaReset();
        otaSize = get32(d + 1);
        memcpy(otaSha, d + 5, 32);
        const esp_partition_t *next = esp_ota_get_next_update_partition(nullptr);
        if (otaSize == 0 || !next || otaSize > next->size) { sendOtaAck(0, OTA_TOO_BIG); break; }
        speechStop();
        videoStopAll();                          // frees the video and voice memory for the update
        voiceStopAll();
        otaBuf = (uint8_t *)ps_malloc(otaSize);
        if (!otaBuf) { sendOtaAck(0, OTA_TOO_BIG); break; }
        otaActive = true;
        otaLastRxAt = millis();
        cameraStop();
        sendOtaAck(0, OTA_RECEIVING);
      }
      break;
    case CMD_OTA_CHUNK: otaChunk(d + 1, n - 1); break;
    case CMD_OTA_END: if (otaActive) otaFinish(); break;
    case CMD_OTA_ABORT: otaReset(); break;
    case CMD_GET_STATUS: readBattery(); sendStatus(); break;
    case CMD_SLEEP: confirmFirmware(); goToSleep(); break;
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
        else if (d[1] == VIDEO_WIFI_ONLY) wifiOnlyAsk();
        sendStatus();
      }
      break;
    default: break;
  }
}

void processRx() {
  static uint32_t toldAt = 0;
  if (rxLost && millis() - toldAt > 5000) {        // (it goes to the app's log)
    toldAt = millis();
    char m[110];
    snprintf(m, sizeof m, "Warning: %lu messages from the phone were lost (the clip was busy); try that again", (unsigned long)rxLost.exchange(0));
    sendLog(m);
  }
  RxMsg m;
  int handled = 0;
  while (handled < 32 && xQueueReceive(rxQueue, &m, 0) == pdTRUE) {
    if (m.len > 0) handleCommand(m.data, m.len);
    free(m.data);
    handled++;
  }
}
