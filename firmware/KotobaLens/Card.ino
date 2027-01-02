// Kotoba Lens clip firmware: the microSD card: photos kept while the phone is away.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// ---------------------------------------------------------------------
//  microSD card: keeps photos while the phone is away, sends them later.
//  The card is optional. The clip looks for one when the phone connects,
//  every 3 hours, and when you press "Check microSD card now" in the app,
//  so a card can be added or removed at any time.
// ---------------------------------------------------------------------
void sdUnmount() {
  // Nothing may still be using it: that crashes the clip
  while (cardCounting()) { delay(20); loopAliveAt = millis(); }   // (always ends: at the latest when a read fails)
  cardLetGo = true;
  for (int i = 0; i < 2000 && webCardUsers > 0; i++) delay(10);
  fastFilesRelease();
  if (sdIsMmc) SD_MMC.end(); else SD.end();
  sdIsMmc = false;
  sdMounted = false;
  cardLetGo = false;
  fastFilesResume();
  pinMode(PIN_LED, OUTPUT);
  digitalWrite(PIN_LED, HIGH);       // LED off
}

bool sdReady() {
  if (sdMounted) {
    if (cardType() != CARD_NONE) return true;
    if (recFileBusy()) return false; // a write error during a recording is handled there
    sdUnmount();                     // card was taken out
  }
  if ((int32_t)(millis() - sdRetryAt) < 0) return false;
  sdRetryAt = millis() + SD_RETRY_MS;
  // Fast 1-bit SD_MMC mode first (about twice SPI's speed, needed for video). The card's
  // DAT3 line is the LED pin, which must stay high (LED off) for the card to choose this mode.
  pinMode(PIN_LED, OUTPUT);
  digitalWrite(PIN_LED, HIGH);
  bool ok = false;
  SD_MMC.setPins(PIN_SD_SCK, PIN_SD_MOSI, PIN_SD_MISO);    // CLK, CMD, D0
  for (int freq : {SDMMC_FREQ_HIGHSPEED, SDMMC_FREQ_DEFAULT}) {
    if (SD_MMC.begin("/sdcard", true, false, freq, 10) && SD_MMC.cardType() != CARD_NONE) { ok = true; sdIsMmc = true; break; }
    SD_MMC.end();
  }
  if (!ok) {                         // some cards only work in SPI mode
    SPI.begin(PIN_SD_SCK, PIN_SD_MISO, PIN_SD_MOSI, PIN_SD_CS);
    ok = SD.begin(PIN_SD_CS, SPI, 20000000, "/sd", 10) && SD.cardType() != CARD_NONE;
    if (!ok) { SD.end(); ok = SD.begin(PIN_SD_CS, SPI, 10000000, "/sd", 10) && SD.cardType() != CARD_NONE; }
    sdIsMmc = false;
  }
  if (ok) {
    sdMounted = true;
    if (!card().exists("/kotoba")) card().mkdir("/kotoba");
    if (!card().exists("/video")) card().mkdir("/video");
    sdQueued = 0;                    // count photos left from before
    File dir = card().open("/kotoba");
    if (dir) {
      for (File f = dir.openNextFile(); f; f = dir.openNextFile()) { if (!f.isDirectory()) sdQueued++; f.close(); }
      dir.close();
    }
    cardFreeRefresh();               // free space, counted in the background: last, because it holds the card (slow on a big one)
    Serial.printf("microSD card found (%s mode)\n", sdIsMmc ? "SD_MMC 1-bit" : "SPI");
    return true;
  }
  sdUnmount();
  return false;
}

void sdSave(camera_fb_t *fb) {
  if (!sdReady() || sdQueued >= SD_QUEUE_MAX) return;
  char path[48];
  snprintf(path, sizeof path, "/kotoba/%010lu_%08lu.jpg", (unsigned long)nowEpoch(), (unsigned long)millis());
  File f = card().open(path, FILE_WRITE);
  if (!f) { if (!sdAnswers()) sdUnmount(); return; }      // (a full card stays)
  size_t w = f.write(fb->buf, fb->len);
  f.close();
  if (w != fb->len) { card().remove(path); if (!sdAnswers()) sdUnmount(); return; }
  sdQueued++;
  lastSentMs = millis();
  haveSent = true;
}

// Sends one waiting photo from the card (called from the loop while connected).
void sdSendOne() {
  static uint32_t lastTry = 0;
  if (!secured || !phoneHeard || cardCounting() || paused || otaActive || talking() || vidRec || (int32_t)(millis() - lastTry) < 300) return;   // paused: they wait
  lastTry = millis();
  if (!phoneListens && millis() - securedAt < 15000) return;   // (the app is still setting the connection up)
  if (sentSdPath.length()) {                    // the phone hasn't said yet that it has the last one
    if (millis() - sentSdAt < cardAckWaitMs(sentSdTries)) return;
    sentSdPath = "";                            // send it again
    if (sentSdTries < 255) sentSdTries++;
  }
  if (sdQueued == 0) return;                    // (photos from before are counted whenever a card is mounted)
  if (wifiPhotos() && readyBuf) return;         // one at a time over Wi-Fi
  if (!sdReady()) return;
  File dir = card().open("/kotoba");
  if (!dir) { lastTry = millis() + 10000; return; }   // (the photos are still there: look again in 10 s)
  File f = dir.openNextFile();
  while (f && f.isDirectory()) { f.close(); f = dir.openNextFile(); }
  if (!f) { dir.close(); sdQueued = 0; return; }
  String name = String("/kotoba/") + f.name();
  size_t len = f.size();
  uint8_t *buf = (len > 0 && len < SD_PHOTO_MAX) ? (uint8_t *)ps_malloc(len) : nullptr;
  if (!buf && len > 0 && len < SD_PHOTO_MAX) {   // no memory for it now: try again in 10 s, not three times a second
    f.close(); dir.close();
    lastTry = millis() + 10000;
    return;
  }
  bool ok = buf && f.read(buf, len) == len;
  bool unreadable = buf && !ok;
  f.close();
  dir.close();
  // A damaged photo would be tried again for ever and keep every later one waiting: after 10 tries it's moved out
  // of the way, to the card's main folder (not deleted).
  static uint8_t readFails = 0;
  readFails = unreadable ? readFails + 1 : 0;
  if (readFails >= 10) {
    readFails = 0;
    free(buf);
    String aside = String("/damaged_") + name.substring(8);
    if (card().rename(name, aside)) {
      if (sdQueued) sdQueued--;
      sendLog("A photo on the microSD card couldn't be read; moved out of the queue");
    }
    return;
  }
  uint32_t taken = (uint32_t)strtoul(name.c_str() + 8, nullptr, 10);
  if (ok && wifiPhotos()) {                     // the card's copy is deleted once the phone confirms
    offerPhoto(buf, len, REASON_QUEUED, 0, taken, name);
    free(buf);
    return;
  }
  if (ok) {
    uint8_t extra[6] = {REASON_QUEUED, 0};
    put32(extra + 2, taken);
    photoId++;
    ok = sendBlob(MSG_PHOTO_BEGIN, MSG_PHOTO_CHUNK, MSG_PHOTO_END, photoId, buf, len, extra, 6);
  }
  free(buf);
  if (ok && phoneAcks) {                        // deleted once the phone confirms (photoDone)
    sentSdPath = name; sentSdId = photoId; sentSdAt = millis();
    return;
  }
  if (ok || len == 0 || len >= SD_PHOTO_MAX) {
    card().remove(name);
    if (sdQueued) sdQueued--;
  }
}


// Is the card really still there? Reads one block from the card itself: cardType() and FAT can answer from memory
// long after it was taken out.
bool sdAnswers() {
  static uint8_t block[512] __attribute__((aligned(4)));   // (what is in it doesn't matter)
  for (int i = 0; sdMounted && i < 2; i++) {               // (twice: one bad read isn't a missing card)
    if (sdIsMmc ? SD_MMC.readRAW(block, 0) : SD.readRAW(block, 0)) return true;
    delay(20);
  }
  return false;
}

// "Check microSD card now" in the app.
void sdCheckNow() {
  sdRetryAt = millis();
  if (sdMounted && !recFileBusy() && !cardCounting() && !sdAnswers()) sdUnmount();
  bool ok = sdReady();
  char msg[80];
  if (ok) snprintf(msg, sizeof msg, "microSD card found, %u photos waiting", (unsigned)sdQueued);
  else snprintf(msg, sizeof msg, "No microSD card found (next automatic check in 3 hours)");
  sendLog(msg);
  sendStatus();
}
