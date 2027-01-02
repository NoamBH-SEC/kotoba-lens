// Kotoba Lens clip firmware: taking photos: on request, and automatically when the scene changes.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// The main loop does nothing else while a photo is taken and offered: says so in the log when that was long.
static void photoTook(uint32_t since) {
  static uint32_t told = 0;
  uint32_t ms = millis() - since;
  if (ms < 1500 || (told && millis() - told < 60000)) return;
  told = millis();
  char m[70];
  snprintf(m, sizeof m, "Taking a photo held the clip up for %.1f s", ms / 1000.0f);
  sendLog(m);
}

void captureNow(uint8_t reason) {
  if (vidRun) {                                // video is running: send its newest frame
    uint8_t *buf; size_t len;
    if (!videoLatestPhoto(&buf, &len)) { sendLog("No video frame yet"); return; }
    camera_fb_t f = {};
    f.buf = buf; f.len = len; f.format = PIXFORMAT_JPEG;
    sendPhoto(&f, reason, 255);
    free(buf);
    return;
  }
  uint32_t t0 = millis();
  if (!cameraStart()) { sendLog("Camera failed to start"); return; }
  camera_fb_t *fb = esp_camera_fb_get();       // drop one frame so the photo is fresh
  if (fb) esp_camera_fb_return(fb);
  fb = grabPhoto();
  if (fb) {
    static uint8_t thumb[THUMB_W * THUMB_H];
    if (makeThumb(fb, thumb)) { memcpy(prevThumb, thumb, sizeof(thumb)); havePrevThumb = true; }
    if (camHi) {                               // Wi-Fi mode: take the full-size photo
      esp_camera_fb_return(fb);
      cameraFull(true);
      fb = grabPhoto();
    }
    if (fb) {
      sendPhoto(fb, reason, 255);
      esp_camera_fb_return(fb);
    }
    cameraFull(false);
  }
  photoTook(t0);
  if (cfg.camSleep && !voiceOn()) cameraStop();   // with voice commands on, a stopped camera may not get its memory back
}

void autoCheck() {
  // Without the phone, keep looking only if photos can wait on a microSD card.
  bool away = !secured;
  if (away && !(cfg.sdQueue && sdReady() && !cardCounting())) return;
  if (paused || !cfg.autoMode || otaActive || talking() || vidRun) return;
  // A change must show on two checks in a row before it counts (one odd frame, like the camera adjusting its
  // exposure or a flicker, doesn't). While resting, a first sighting is checked again soon rather than in minutes.
  static bool changeSeen = false;
  uint32_t every = (resting && !changeSeen) ? cfg.restCheckMin * 60000UL : cfg.checkSec * 1000UL;
  if (millis() - lastCheckMs < every) return;
  lastCheckMs = millis();
  if (!lastChangeMs) lastChangeMs = millis();
  if (!cameraStart()) return;
  camera_fb_t *fb = esp_camera_fb_get();
  if (fb) {
    static uint8_t thumb[THUMB_W * THUMB_H];
    bool ok = makeThumb(fb, thumb);
    uint32_t diff = (ok && havePrevThumb) ? meanAbsDiffLevel(thumb, prevThumb, sizeof(thumb)) : 255;
    uint32_t since = (millis() - lastSentMs) / 1000;
    bool over = diff >= cfg.threshold;
    bool changed = over && (changeSeen || !havePrevThumb);
    changeSeen = over && !changed;
    if (changed) {
      lastChangeMs = millis();
      if (resting) { resting = false; sendLog("Something changed: looking as usual again"); if (secured) sendStatus(); }
    } else if (!resting && cfg.restMin && millis() - lastChangeMs > cfg.restMin * 60000UL) {
      resting = true;                          // lying on a table, or in a bag: no more "nothing new" photos
      char m[120];
      snprintf(m, sizeof m, "Nothing has changed for %u minutes: resting, looking once every %u minutes",
               cfg.restMin, cfg.restCheckMin);
      sendLog(m);
      if (secured) sendStatus();
    }
    bool go = !haveSent || (changed && since >= cfg.minGapSec) || (!resting && cfg.maxQuietSec && since >= cfg.maxQuietSec);
    if (go) {
      if (ok) { memcpy(prevThumb, thumb, sizeof(thumb)); havePrevThumb = true; }
      bool full = camHi && !away && !(readyBuf && wifiPhotos());
      if (full) { esp_camera_fb_return(fb); cameraFull(true); fb = grabPhoto(); }
      else if (cfg.burst) { esp_camera_fb_return(fb); fb = grabPhoto(); }
      if (fb) {
        if (away) sdSave(fb);
        else sendPhoto(fb, REASON_AUTO, diff > 255 ? 255 : diff);
      }
      if (full) { if (fb) esp_camera_fb_return(fb); fb = nullptr; cameraFull(false); }
      photoTook(lastCheckMs);
    }
    if (fb) esp_camera_fb_return(fb);
  }
  if (cfg.camSleep && !voiceOn()) cameraStop();   // with voice commands on, a stopped camera may not get its memory back
}
