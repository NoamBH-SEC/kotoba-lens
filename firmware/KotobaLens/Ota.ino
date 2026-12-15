// Kotoba Lens clip firmware: wireless firmware updates.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// ---------------------------------------------------------------------
//  Wireless firmware update (from your bonded phone only)
// ---------------------------------------------------------------------
// Tell the Arduino core we confirm a new firmware ourselves, so a bad update
// can roll back to the previous one (if the bootloader supports it).
extern "C" bool verifyRollbackLater() { return true; }

void otaReset() {
  free(otaBuf);
  otaBuf = nullptr;
  otaActive = false;
  otaSize = otaReceived = otaLastAck = 0;
  otaLastNack = 0xFFFFFFFF;
}

void otaFinish() {
  if (otaReceived != otaSize) { sendOtaAck(otaReceived, OTA_RESEND); return; }
  uint8_t sha[32];
  sha256(otaBuf, otaSize, sha);
  if (memcmp(sha, otaSha, 32) != 0) {
    sendOtaAck(otaReceived, OTA_BAD_CHECKSUM);
    sendLog("Update rejected: checksum does not match");
    otaReset();
    return;
  }
  cameraStop();
  if (!Update.begin(otaSize, U_FLASH) || Update.write(otaBuf, otaSize) != otaSize || !Update.end(true)) {
    sendOtaAck(otaReceived, OTA_FLASH_ERROR);
    sendLog(Update.errorString());
    Update.abort();
    otaReset();
    return;
  }
  sendOtaAck(otaReceived, OTA_VERIFIED);
  sendLog("Update verified, restarting into new firmware");
  delay(800);
  ESP.restart();
}

void otaChunk(const uint8_t *d, size_t n) {
  if (!otaActive || n < 5) return;
  uint32_t off = get32(d);
  const uint8_t *data = d + 4;
  size_t len = n - 4;
  if (off != otaReceived) {                    // a piece went missing: ask once to resend
    if (otaLastNack != otaReceived) { sendOtaAck(otaReceived, OTA_RESEND); otaLastNack = otaReceived; }
    return;
  }
  if (otaReceived + len > otaSize) len = otaSize - otaReceived;
  memcpy(otaBuf + otaReceived, data, len);
  otaReceived += len;
  otaLastNack = 0xFFFFFFFF;
  if (otaReceived - otaLastAck >= OTA_ACK_EVERY || otaReceived == otaSize) {
    sendOtaAck(otaReceived, OTA_RECEIVING);
    otaLastAck = otaReceived;
  }
}
