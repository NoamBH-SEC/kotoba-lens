// Kotoba Lens clip firmware: messages to the phone (notifications, photos and clips in pieces, log, status).
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// Sends one notification, waiting briefly if Bluetooth buffers are full.
bool sendRaw(const uint8_t *d, size_t n) {
  if (!secured || !txChar) return false;
  for (int tries = 0; tries < NOTIFY_RETRIES; tries++) {
    if (!secured) return false;
    if (txChar->notify(d, n, connHandle)) { loopAliveAt = millis(); return true; }
    delay(NOTIFY_RETRY_MS);
  }
  return false;
}

// Sends a photo or voice clip as BEGIN, CHUNKs and END messages.
bool sendBlob(uint8_t tBegin, uint8_t tChunk, uint8_t tEnd, uint8_t id,
              const uint8_t *data, size_t len, const uint8_t *extra, size_t extraLen) {
  uint8_t hdr[16];
  hdr[0] = tBegin; hdr[1] = id; put32(hdr + 2, len);
  if (extraLen > 10) extraLen = 10;
  memcpy(hdr + 6, extra, extraLen);
  if (!sendRaw(hdr, 6 + extraLen)) return false;
  size_t room = maxPayload() - 6;
  static uint8_t pkt[512];
  for (size_t off = 0; off < len; off += room) {
    size_t n = len - off < room ? len - off : room;
    pkt[0] = tChunk; pkt[1] = id; put32(pkt + 2, off);
    memcpy(pkt + 6, data + off, n);
    if (!sendRaw(pkt, n + 6)) return false;
  }
  uint8_t end[6];
  end[0] = tEnd; end[1] = id; put32(end + 2, crc32Update(0, data, len));
  return sendRaw(end, 6);
}

void sendEvent(uint8_t ev, uint8_t arg) {
  uint8_t m[3] = {MSG_EVENT, ev, arg};
  sendRaw(m, 3);
}

// Messages while the phone isn't connected are kept (the last 30, with how long ago) and sent when it
// connects again, so the activity log also shows what happened while you were away.
static char logKeep[LOG_KEEP][LOG_KEEP_LEN];
static uint32_t logKeepAt[LOG_KEEP];
static uint8_t logKeepHead = 0, logKeepCount = 0;
static portMUX_TYPE logMux = portMUX_INITIALIZER_UNLOCKED;
void sendLogNow(const char *text);

void sendLog(const char *text) {
  if (secured) { sendLogNow(text); return; }
  Serial.println(text);
  taskENTER_CRITICAL(&logMux);
  strncpy(logKeep[logKeepHead], text, sizeof logKeep[0] - 1);
  logKeep[logKeepHead][sizeof logKeep[0] - 1] = 0;
  logKeepAt[logKeepHead] = millis();
  logKeepHead = (logKeepHead + 1) % LOG_KEEP;
  if (logKeepCount < LOG_KEEP) logKeepCount++;
  taskEXIT_CRITICAL(&logMux);
}

void sendKeptLogs() {
  int n = logKeepCount;
  if (!n) return;
  char line[170];
  snprintf(line, sizeof line, "While the phone was away (%d messages):", n);
  sendLogNow(line);
  int start = (logKeepHead + LOG_KEEP - n) % LOG_KEEP;
  for (int i = 0; i < n; i++) {
    int k = (start + i) % LOG_KEEP;
    uint32_t ago = (millis() - logKeepAt[k]) / 1000;
    if (ago < 120) snprintf(line, sizeof line, "  %lus ago: %s", (unsigned long)ago, logKeep[k]);
    else snprintf(line, sizeof line, "  %lu min ago: %s", (unsigned long)(ago / 60), logKeep[k]);
    sendLogNow(line);
    delay(5);
  }
  logKeepCount = 0;
}

void sendLogNow(const char *text) {
  uint8_t buf[LOG_LINE_MAX + 1];
  size_t n = strlen(text);
  if (n > LOG_LINE_MAX) n = LOG_LINE_MAX;
  buf[0] = MSG_LOG;
  memcpy(buf + 1, text, n);
  sendRaw(buf, n + 1);
  Serial.println(text);
}

void sendStatus() {
  char js[STATUS_JSON_MAX];
  String ip = wifiReady() ? WiFi.localIP().toString() : String("");
  snprintf(js, sizeof js,
           "{\"proto\":%d,\"fw\":\"%s\",\"bat\":%d,\"mv\":%lu,\"paused\":%s,\"speaker\":%s,\"mic\":%s,"
           "\"divider\":%s,\"ota\":%s,\"auto\":%s,\"sd\":%s,\"queued\":%u,"
           "\"wifi\":\"%s\",\"ip\":\"%s\",\"tok\":\"%s\",\"rest\":%s}",
           PROTOCOL_VERSION, FW_VERSION, dividerFitted ? (int)batteryPct : -1, (unsigned long)batteryMv,
           paused ? "true" : "false", spkOk ? "true" : "false", micOk ? "true" : "false",
           dividerFitted ? "true" : "false", otaActive ? "true" : "false",
           cfg.autoMode ? "true" : "false", sdMounted ? "true" : "false", (unsigned)sdQueued,
           wifiStateText(), ip.c_str(), wifiReady() ? wifiToken : "", resting ? "true" : "false");
  size_t used = strlen(js) - 1;                // drop the closing brace and add the video fields
  js[used] = 0;
  videoStatusJson(js + used, sizeof(js) - used);
  used = strlen(js) - 1;
  js[used] = 0;
  voiceStatusJson(js + used, sizeof(js) - used);
  uint8_t buf[STATUS_JSON_MAX + 1];
  size_t n = strlen(js);
  static bool toldBig = false;
  if (!toldBig && phoneHeard && n + 1 > maxPayload()) {      // a notification can't be longer than one packet
    toldBig = true;
    char m[90];
    snprintf(m, sizeof m, "Warning: status text is %u bytes, more than one Bluetooth packet (%u)", (unsigned)n + 1, maxPayload());
    sendLogNow(m);
  }
  buf[0] = MSG_STATUS;
  memcpy(buf + 1, js, n);
  sendRaw(buf, n + 1);
}

void sendOtaAck(uint32_t offset, uint8_t state) {
  uint8_t m[6];
  m[0] = MSG_OTA_ACK; put32(m + 1, offset); m[5] = state;
  sendRaw(m, 6);
}
