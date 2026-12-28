// Kotoba Lens clip firmware: the camera in video mode, and its newest picture (live view, photos while recording).
// Its state is at the top of Video.ino.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// ---------------------------------------------------------------------
//  Camera in video mode
// ---------------------------------------------------------------------
// Exposure, lamp flicker and picture processing for the OV3660 ([hts], [vts]: the size's timing).
static void camOv3660Light(sensor_t *s, uint16_t hts, uint16_t vts) {
  CamExposure e = camExposure(hts, vts, vidMains, vidLight, vidDim);
  auto put16 = [&](int reg, uint16_t v) { s->set_reg(s, reg, 0xff, v >> 8); s->set_reg(s, reg + 1, 0xff, v & 0xff); };
  put16(0x380e, e.vts);
  put16(0x3a02, e.maxRows); put16(0x3a14, e.maxRows);                 // longest exposure at 60 and at 50 Hz
  put16(0x3a08, e.step50); put16(0x3a0a, e.step60);
  s->set_reg(s, 0x3a0e, 0xff, e.bands50); s->set_reg(s, 0x3a0d, 0xff, e.bands60);
  s->set_reg(s, 0x3c00, 0xff, vidMains == 60 ? 0x00 : 0x04);
  if (vidGentle) {
    // Near the chip's own defaults. The driver's stronger values smear fine texture and draw lines around edges.
    s->set_reg(s, 0x5306, 0xff, 0x09); s->set_reg(s, 0x5307, 0xff, 0x16);     // noise removal
    s->set_reg(s, 0x5302, 0xff, 0x18); s->set_reg(s, 0x5303, 0xff, 0x0e);     // sharpening
  }
}

static bool vidCameraInit() {
  camera_config_t c = {};
  cameraPins(c);
  // Also sizes the frame buffers (width x height / 5 bytes each, unless given below)
  static const framesize_t sizes[VID_RES_MAX + 1] = { FRAMESIZE_HD, FRAMESIZE_HD, FRAMESIZE_FHD, FRAMESIZE_XGA,
                                                      FRAMESIZE_VGA, FRAMESIZE_HVGA, FRAMESIZE_VGA,
                                                      FRAMESIZE_HD, FRAMESIZE_HD };
  c.frame_size = sizes[vidRes];
  if (vidRes == 1 || vidRes >= 7) c.jpeg_buffer_size = 300 * 1024;    // a busy picture at the best quality is bigger
  else if (vidRes == 3) c.jpeg_buffer_size = 230 * 1024;
  c.jpeg_quality = vidQNow = vidQuality;
  c.fb_count = 3;                      // a little slack while a frame is being copied
  c.grab_mode = CAMERA_GRAB_WHEN_EMPTY; // every frame, in order
  if (esp_camera_init(&c) != ESP_OK) return false;
  sensor_t *s = esp_camera_sensor_get();
  if (!s) return false;
  s->set_vflip(s, camVflip); s->set_hmirror(s, camHmirror);
  vidW = resolution[c.frame_size].width; vidH = resolution[c.frame_size].height;
  bool binned = vidRes == 0 || vidRes == 4 || vidRes == 5;
  if (s->id.PID == OV3660_PID && binned) {
    strcpy(vidSensor, "OV3660");
    // Binned 960x540 from the sensor's full 16:9 area (the values the driver itself
    // would use for a binned 16:9 size): about 35 frames a second at a 20 MHz clock.
    // 640x360 and 480x270 shrink the same binned picture further: same view and frame rate, smaller files.
    vidW = vidRes == 4 ? 640 : (vidRes == 5 ? 480 : 960);
    vidH = vidRes == 4 ? 360 : (vidRes == 5 ? 270 : 540);
    // (the scaler on for the smaller sizes: without it they'd be cut from the middle instead of shrunk)
    s->set_res_raw(s, 64, 242, 2015, 1333, 8, 2, 2172, 662, vidW, vidH, vidRes != 0, true);
    camOv3660Light(s, 2172, 662);
  } else if (s->id.PID == OV3660_PID) {
    strcpy(vidSensor, "OV3660");
    if (vidRes == 7) {
      s->set_res_raw(s, 224, 318, 1855, 1229, 16, 6, 2172, 932, 1280, 720, true, false);
      camOv3660Light(s, 2172, 932);
    } else if (vidRes == 8) {
      s->set_res_raw(s, 384, 408, 1695, 1139, 16, 6, 1604, 1039, 1280, 720, false, false);
      camOv3660Light(s, 1604, 1039);
    } else if (vidRes == 1) {
      camOv3660Light(s, 2172, 1129);                 // fewer idle rows than the driver's: ~20 fps instead of ~17
    } else camOv3660Light(s, vidRes == 2 ? 2172 : 2300, vidRes == 2 ? 1322 : 783);     // the driver's own timing
    if (vidRes >= 7) {
      // These come from the datasheet, not the driver: if no pictures arrive, use the driver's 1280x720.
      // (The first few may still be from before the change.)
      bool good = true;
      for (int i = 0; i < 5 && good; i++) {
        camera_fb_t *fb = esp_camera_fb_get();
        good = fb && fb->len > 2000;
        if (fb) esp_camera_fb_return(fb);
      }
      if (!good) {
        sendLog("Video: this camera gives no picture at the fast 1280x720; using the standard one");
        s->set_framesize(s, FRAMESIZE_HD);
        camOv3660Light(s, 2172, 1322);
      }
    }
  } else if (s->id.PID == OV5640_PID) {
    strcpy(vidSensor, "OV5640");     // its 1280x720 mode is already binned: about 25 fps
  } else {
    strcpy(vidSensor, s->id.PID == OV2640_PID ? "OV2640" : "other");
  }
  return true;
}

static void publishLatest(const uint8_t *buf, size_t len, int64_t ts) {
  if (len > LATEST_MAX) return;
  xSemaphoreTake(latestMux, portMAX_DELAY);
  memcpy(latestBuf, buf, len);
  latestLen = len;
  latestTs = ts;
  latestSeq++;
  xSemaphoreGive(latestMux);
}

// Copies the newest frame (if newer than `seq`). Returns its length, 0 if none.
static size_t copyLatest(uint8_t *dst, uint32_t *seq, int64_t *ts) {
  size_t n = 0;
  xSemaphoreTake(latestMux, portMAX_DELAY);
  if (latestLen && latestSeq != *seq) {
    memcpy(dst, latestBuf, latestLen);
    n = latestLen;
    *seq = latestSeq;
    if (ts) *ts = latestTs;
  }
  xSemaphoreGive(latestMux);
  return n;
}

bool videoLatestPhoto(uint8_t **buf, size_t *len) {
  if (!vidRun || !latestBuf) return false;
  uint8_t *b = (uint8_t *)ps_malloc(LATEST_MAX);
  if (!b) return false;
  uint32_t seq = 0xFFFFFFFF;
  size_t n = copyLatest(b, &seq, nullptr);
  if (!n) { free(b); return false; }
  *buf = b; *len = n;
  return true;
}
