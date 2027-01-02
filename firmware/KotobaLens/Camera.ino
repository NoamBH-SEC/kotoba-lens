// Kotoba Lens clip firmware: the camera and sending photos.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// ---------------------------------------------------------------------
//  Camera, switched off between checks to save power
// ---------------------------------------------------------------------

// What every camera start has in common: the XIAO ESP32S3 Sense's pins and clock, JPEG pictures, buffers in PSRAM.
static void cameraPins(camera_config_t &c) {
  c.ledc_channel = LEDC_CHANNEL_0;
  c.ledc_timer = LEDC_TIMER_0;
  c.pin_d0 = 15; c.pin_d1 = 17; c.pin_d2 = 18; c.pin_d3 = 16;
  c.pin_d4 = 14; c.pin_d5 = 12; c.pin_d6 = 11; c.pin_d7 = 48;
  c.pin_xclk = 10; c.pin_pclk = 13; c.pin_vsync = 38; c.pin_href = 47;
  c.pin_sccb_sda = 40; c.pin_sccb_scl = 39;
  c.pin_pwdn = -1; c.pin_reset = -1;
  c.xclk_freq_hz = 20000000;           // 20 MHz divides the chip's 80 MHz exactly
  c.pixel_format = PIXFORMAT_JPEG;
  c.fb_location = CAMERA_FB_IN_PSRAM;
}

bool cameraStart() {
  if (vidRun) return false;          // the camera is busy with video
  // Full size didn't fit in memory a moment ago: the normal size for 5 minutes, not a new attempt at every check
  static uint32_t hiFailedAt = 0;
  if (hiFailedAt && millis() - hiFailedAt > 300000) hiFailedAt = 0;
  bool wantHi = wifiPhotos() && !hiFailedAt;
  if (camOn && camHi == wantHi) return true;
  if (camOn) { esp_camera_deinit(); camOn = false; }
  camera_config_t c = {};
  cameraPins(c);
  // In Wi-Fi mode the camera starts at up to 2048x1536 (it picks its own largest size if smaller),
  // checks for changes at 640x480 as usual, and switches up only for the photos it sends.
  c.frame_size = wantHi ? FRAMESIZE_QXGA : FRAMESIZE_VGA;
  c.jpeg_quality = wantHi ? 10 : 12;
  c.fb_count = 2;
  c.grab_mode = CAMERA_GRAB_LATEST;
  esp_err_t camErr = esp_camera_init(&c);
  if (camErr != ESP_OK && wantHi) {             // full size didn't fit: try the normal size before giving up
    c.frame_size = FRAMESIZE_VGA; c.jpeg_quality = 12;
    camErr = esp_camera_init(&c);
    if (camErr == ESP_OK) { wantHi = false; hiFailedAt = millis() | 1; }
  }
  if (camErr != ESP_OK) {
    static uint32_t told = 0;
    if (!told || millis() - told > 600000) {
      told = millis();
      char m[160];
      snprintf(m, sizeof m, "Camera didn't start (error 0x%x; memory %u KB, largest %u KB, PSRAM %u KB free%s)", camErr,
               (unsigned)(heap_caps_get_free_size(MALLOC_CAP_INTERNAL) / 1024),
               (unsigned)(heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_DMA) / 1024),
               (unsigned)(heap_caps_get_free_size(MALLOC_CAP_SPIRAM) / 1024), voiceOn() ? ", voice commands on" : "");
      sendLog(m);
    }
    return false;
  }
  sensor_t *s = esp_camera_sensor_get();
  if (s) { s->set_vflip(s, camVflip); s->set_hmirror(s, camHmirror); camPid = s->id.PID; }
  camMax = s ? (framesize_t)s->status.framesize : FRAMESIZE_VGA;
  if (s && wantHi) s->set_framesize(s, FRAMESIZE_VGA);
  camHi = wantHi;
  camOn = true;
  for (int i = 0; i < 3; i++) {                // let exposure settle
    camera_fb_t *fb = esp_camera_fb_get();
    if (fb) esp_camera_fb_return(fb);
  }
  return true;
}

void cameraStop() {
  if (!camOn || vidRun) return;
  esp_camera_deinit();
  camOn = false;
  camHi = false;
}

// Switches between the 640x480 used for spotting changes and the full size sent over Wi-Fi.
void cameraFull(bool full) {
  if (!camOn || !camHi) return;
  sensor_t *s = esp_camera_sensor_get();
  if (!s) return;
  s->set_framesize(s, full ? camMax : FRAMESIZE_VGA);
  for (int i = 0; i < 2; i++) {              // frames taken before the switch
    camera_fb_t *fb = esp_camera_fb_get();
    if (fb) esp_camera_fb_return(fb);
  }
}

bool makeThumb(camera_fb_t *fb, uint8_t *thumb) {
  if (fb->width != THUMB_W * 8 || fb->height != THUMB_H * 8) return false;
  static uint8_t *rgb = nullptr;
  if (!rgb) rgb = (uint8_t *)ps_malloc(THUMB_W * THUMB_H * 2);
  if (!rgb || !jpg2rgb565(fb->buf, fb->len, rgb, JPG_SCALE_8X)) return false;
  rgb565ToGray(rgb, THUMB_W * THUMB_H, thumb);
  return true;
}

uint32_t nowEpoch() {
  struct timeval tv;
  gettimeofday(&tv, nullptr);
  return tv.tv_sec > 1700000000 ? (uint32_t)tv.tv_sec : 0;   // 0 = the phone hasn't set the time yet
}

// Wi-Fi mode: keeps a copy of the photo and tells the phone (over Bluetooth) to fetch it.
bool offerPhoto(const uint8_t *data, size_t len, uint8_t reason, uint8_t diff, uint32_t epoch, const String &sdPath) {
  uint8_t *copy = (uint8_t *)ps_malloc(len);
  if (!copy) return false;
  memcpy(copy, data, len);
  free(readyBuf);
  readyBuf = copy;
  readyLen = len;
  readyId = ++photoId;
  readyAt = millis();
  readySdPath = sdPath;
  uint8_t m[12];
  m[0] = MSG_PHOTO_READY; m[1] = readyId; put32(m + 2, len);
  m[6] = reason; m[7] = diff; put32(m + 8, epoch);
  return sendRaw(m, 12);
}

void dropReady() {
  free(readyBuf);
  readyBuf = nullptr;
  readyLen = 0;
  readySdPath = "";
}

void sendPhoto(camera_fb_t *fb, uint8_t reason, uint8_t diff) {
  bool ok;
  if (wifiPhotos()) {
    if (readyBuf && reason == REASON_AUTO) return;   // the phone hasn't fetched the last one yet
    ok = offerPhoto(fb->buf, fb->len, reason, diff, nowEpoch(), String(""));
  } else {
    uint8_t extra[6] = {reason, diff};
    put32(extra + 2, nowEpoch());
    photoId++;
    ok = sendBlob(MSG_PHOTO_BEGIN, MSG_PHOTO_CHUNK, MSG_PHOTO_END, photoId, fb->buf, fb->len, extra, 6);
  }
  if (ok) {
    lastSentMs = millis();
    haveSent = true;
  }
}

// "Sharper photos": takes up to 3 frames and keeps the one with the biggest JPEG.
// A blurry photo compresses smaller, so the biggest file is usually the sharpest.
camera_fb_t *grabPhoto() {
  camera_fb_t *best = esp_camera_fb_get();
  if (!cfg.burst || !best) return best;
  for (int i = 0; i < 2; i++) {
    camera_fb_t *f = esp_camera_fb_get();
    if (!f) break;
    if (f->len > best->len) { esp_camera_fb_return(best); best = f; }
    else esp_camera_fb_return(f);
  }
  return best;
}
