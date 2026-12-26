// =====================================================================
//  Video: records to the microSD card, streams live over Wi-Fi to the app,
//  and lets the app list, download and delete the recordings.
//
//  The OV3660 camera's normal 1280x720 mode reads the whole 1080p area of the
//  sensor and shrinks it, which limits it to about 17 frames a second. Instead
//  the clip uses the sensor's "binning" mode: it combines pixels in pairs and
//  reads half as many lines, giving 960x540 at about 35 frames a second with
//  the same wide view. The phone scales it up to 720p.
//  (An OV5640 camera gives true 1280x720 at about 25 frames a second.)
//
//  Recording: three tasks share the work so the camera never waits for the card:
//    capture task (core 0) - takes each frame and copies it into a 2.5 MB buffer
//    sound task   (core 0) - reads the microphone into the same buffer
//    writer task  (core 1) - writes the buffer to the card in 32 KB pieces
//  If the card falls behind for more than a second or two, frames are skipped and
//  marked in the file, so the video keeps the right timing.
//
//  Task lifecycle (rec_lifecycle.h): every task creation is checked, and a start that fails part way is
//  rolled back (microphone released, file removed). Each task signals its exit on an event group; the main
//  loop waits for those signals, never for a fixed delay, before it frees anything a task can reach. A task
//  that doesn't exit in time leaves the recording STALLED: its memory is kept and no new recording starts
//  until videoLoop sees it exit and finishes the cleanup.
// =====================================================================

volatile bool vidRun = false;          // the camera is running in video mode
volatile bool vidRec = false;          // recording to the card
volatile bool modelBusy = false;       // the speech model is being installed (hModel)
volatile int vidStreamers = 0;         // live viewers over Wi-Fi

static uint8_t vidQuality = 12;        // JPEG quality: lower = sharper, bigger files
static bool vidDim = true;             // keep the frame rate in dim light (shorter exposure)
static uint16_t vidSegMin = 10;        // start a new file every this many minutes
// Picture size: 0 fast 960x540 (~35 fps, binned), 1 1280x720 (~17 fps), 2 1920x1080 (~17 fps),
// 3 1024x768 4:3 (~28 fps, taller view), 4 640x360 and 5 480x270 (binned like 0: same view and
// frame rate, much smaller files), 6 640x480 4:3. Frame rates for the OV3660.
// 7 and 8 are 1280x720 read from the middle of the sensor, which is faster: 7 from 5/6 of the width (~25 fps),
// 8 from 2/3 (~30 fps, pixel for pixel: for a wide-angle lens). OV3660 only; others use 1.
static uint8_t vidRes = 0;
#define VID_RES_MAX 8
static uint8_t vidMains = 50;          // 50 or 60: how fast lamps flicker where you are
static uint8_t vidLight = LIGHT_NORMAL;
static bool vidGentle = false;         // little noise removal and sharpening in the camera: the phone does it better
static uint8_t vidQNow = 12;           // the quality in use: worse than vidQuality while the card is behind
static char pageKey[17] = "";          // password for the clip's video page
static uint16_t vidW = 960, vidH = 540;
static char vidSensor[8] = "";

// ---- Capture task and newest frame (for live view and photos)
static volatile bool vidTaskQuit = false;
static bool vidCapStalled = false;     // the capture task didn't stop in time: the camera stays on until it does
// Exit signals from the tasks: RW_WRITER and RW_AUDIO (rec_lifecycle.h) for the recording, and this one for the
// capture task. A task sets its bit as its very last action, after it has stopped touching anything shared.
#define VEV_CAP_EXIT 0x04
static EventGroupHandle_t vidEvents = nullptr;
static const size_t LATEST_MAX = 420 * 1024;   // room for a 1920x1080 JPEG
static uint8_t *latestBuf = nullptr;
static size_t latestLen = 0;
static int64_t latestTs = 0;
static volatile uint32_t latestSeq = 0;
static SemaphoreHandle_t latestMux = nullptr;
static volatile float vidFps = 0;
static int64_t vidPrevTs = 0;
static volatile uint32_t vidFrameAt = 0;       // when the camera last gave a picture (millis)
static uint32_t vidIdleAt = 0;

// ---- Recording
static uint32_t RING_SIZE = 2560 * 1024;   // smaller while voice commands hold their 3 MB model
static const uint32_t IDX_MAX = 40000;   // about 17 minutes of chunks (files roll over before that)
static const uint32_t WRITE_PIECE = 32768;
static uint8_t *ring = nullptr, *recIdx = nullptr;
static volatile uint32_t rHead = 0, rTail = 0;
static SemaphoreHandle_t ringMux = nullptr;
static uint32_t idxCount = 0, moviPos = 0, recSlots = 0, recAudioBytes = 0, recMaxChunk = 0, recDrops = 0;
static volatile bool vidRecOpen = false, recVideoStarted = false;
static int64_t recT0 = 0, recLastTs = 0, recCalSum = 0;
static float recPeriod = 0;
static uint32_t recCal = 0;
static File recFile;
static char recPath[40] = "";
static volatile bool recWriterQuit = false, recWriteError = false, recWriterFinalizing = false;
static volatile bool recAudioQuit = false;
static RecLifecycle recLc;               // changed by the main loop only (the tasks just set their exit bits)
// The file being recorded may still be open in the writer, also after a stop that is still saving
static bool recFileBusy() { return vidRec || recLc.busy(); }
static volatile uint32_t recFileBytes = 0;
static uint64_t recFreeStart = 0;
static bool recFreeGuess = false;        // recording started before the card's free space was counted
static uint32_t recStartMs = 0, lastVidStatus = 0;
static int32_t cardFreeMb = -1;
// Free space on the card, worked out in the background. After an unclean stop (a crash or a flat battery)
// the card's free-space note is invalid and FAT has to count every cluster: on a big card that takes many
// seconds, so the video list must never wait for it (it did, and the app gave up: "Read timed out").
// Moving the count to a task wasn't enough: while it runs it holds the card, so the list still waited behind it
// (for over 40 s on a 32 GB card) and every request timed out. Now the list doesn't touch the card while the
// count runs: it answers "busy" at once and the app asks again. The count runs once, when the card is mounted,
// and is then kept up to date (deletes and recordings adjust it) instead of being redone.
static volatile bool cardFreeBusy = false;
static volatile int32_t cardFreeCountMs = -1;
static void cardFreeTask(void *) {
  uint32_t t0 = millis();
  if (sdMounted) cardFreeMb = (int32_t)(cardFreeBytes() / 1048576ULL);
  cardFreeCountMs = millis() - t0;               // logged by videoLoop (messages go out from the main loop)
  cardFreeBusy = false;
  vTaskDelete(nullptr);
}
void cardFreeRefresh() {
  if (cardFreeBusy || !sdMounted) return;
  cardFreeBusy = true;
  cardFreeMb = -1;                               // (it may be another card)
  if (xTaskCreatePinnedToCore(cardFreeTask, "cardfree", 4096, nullptr, 3, nullptr, 0) != pdPASS) cardFreeBusy = false;
}
bool cardCounting() { return cardFreeBusy; }     // the card answers nothing else meanwhile
// The card was taken out while it was in use: let go of it, so the next look for a card starts afresh. Main loop only.
void sdDropGone() {
  if (sdMounted && !recFileBusy() && !cardFreeBusy) sdUnmount();
}

static bool wasLive = false;
static bool vidRolling = false;        // starting the next file of the same recording (no beep)

static int64_t tsUs(const camera_fb_t *fb) { return (int64_t)fb->timestamp.tv_sec * 1000000LL + fb->timestamp.tv_usec; }

// ---------------------------------------------------------------------
//  Settings
// ---------------------------------------------------------------------
void videoNewPageKey() {
  snprintf(pageKey, sizeof pageKey, "%08lx%08lx", (unsigned long)esp_random(), (unsigned long)esp_random());
  prefs.putString("pkey", pageKey);
}

void videoLoadPrefs() {
  vidQuality = prefs.getUChar("vq", vidQuality);
  vidDim = prefs.getBool("vdim", vidDim);
  vidSegMin = prefs.getUShort("vseg", vidSegMin);
  vidRes = prefs.getUChar("vres", vidRes);
  if (vidRes > VID_RES_MAX) vidRes = 0;
  vidMains = prefs.getUChar("vhz", vidMains) == 60 ? 60 : 50;
  vidLight = prefs.getUChar("vexp", vidLight);
  if (vidLight > LIGHT_MAX) vidLight = LIGHT_NORMAL;
  vidGentle = prefs.getBool("vpic", vidGentle);
  String k = prefs.getString("pkey", "");
  if (k.length() == 16) strcpy(pageKey, k.c_str()); else videoNewPageKey();
}

// Values are already checked by cfgValidate (config_parse.h): vq 6-30, vseg 1-20, vres 0-VID_RES_MAX, vhz 50-60,
// vexp 0-LIGHT_MAX. New picture settings show from the next time the camera starts for video.
void videoApplyConfig(const CfgDoc &doc) {
  uint8_t q = cfgU8(doc, "vq", vidQuality);
  bool dim = cfgB(doc, "vdim", vidDim);
  uint16_t seg = cfgU16(doc, "vseg", vidSegMin);
  uint8_t res = cfgU8(doc, "vres", vidRes);
  if (res <= VID_RES_MAX && res != vidRes) { vidRes = res; prefs.putUChar("vres", res); videoCameraChanged(); }
  if (q != vidQuality) { vidQuality = vidQNow = q; prefs.putUChar("vq", q); if (vidRun) { sensor_t *s = esp_camera_sensor_get(); if (s) s->set_quality(s, q); } }
  if (dim != vidDim) { vidDim = dim; prefs.putBool("vdim", dim); }
  uint8_t hz = cfgU8(doc, "vhz", vidMains) >= 55 ? 60 : 50, light = cfgU8(doc, "vexp", vidLight);
  bool gentle = cfgB(doc, "vpic", vidGentle);
  if (hz != vidMains) { vidMains = hz; prefs.putUChar("vhz", hz); videoCameraChanged(); }
  if (light <= LIGHT_MAX && light != vidLight) { vidLight = light; prefs.putUChar("vexp", light); videoCameraChanged(); }
  if (gentle != vidGentle) { vidGentle = gentle; prefs.putBool("vpic", gentle); videoCameraChanged(); }
  if (seg != vidSegMin) { vidSegMin = seg; prefs.putUShort("vseg", seg); }
}

void videoStatusJson(char *out, size_t n) {
  const char *mode = vidRec ? (vidStreamers > 0 ? "rec+live" : "rec") : (vidStreamers > 0 ? "live" : "off");
  int32_t freeMb = vidRec && !recFreeGuess ? (int32_t)((recFreeStart - recFileBytes) / 1048576ULL) : (vidRec ? -1 : cardFreeMb);
  snprintf(out, n, ",\"vid\":\"%s\",\"vs\":%lu,\"vf\":%d,\"vd\":%lu,\"vw\":%u,\"vh\":%u,\"vq\":%u,\"vdim\":%s,"
           "\"vseg\":%u,\"vfree\":%ld,\"vcam\":\"%s\",\"vmmc\":%s,\"pk\":\"%s\"}",
           mode, vidRec ? (unsigned long)((millis() - recStartMs) / 1000) : 0UL, (int)(vidFps * 10),
           (unsigned long)recDrops, vidW, vidH, vidQuality, vidDim ? "true" : "false", vidSegMin, (long)freeMb,
           vidSensor, sdIsMmc ? "true" : "false", pageKey);
}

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
  c.ledc_channel = LEDC_CHANNEL_0;
  c.ledc_timer = LEDC_TIMER_0;
  c.pin_d0 = 15; c.pin_d1 = 17; c.pin_d2 = 18; c.pin_d3 = 16;
  c.pin_d4 = 14; c.pin_d5 = 12; c.pin_d6 = 11; c.pin_d7 = 48;
  c.pin_xclk = 10; c.pin_pclk = 13; c.pin_vsync = 38; c.pin_href = 47;
  c.pin_sccb_sda = 40; c.pin_sccb_scl = 39;
  c.pin_pwdn = -1; c.pin_reset = -1;
  c.xclk_freq_hz = 20000000;           // 20 MHz divides the chip's 80 MHz exactly
  c.pixel_format = PIXFORMAT_JPEG;
  // Also sizes the frame buffers (width x height / 5 bytes each, unless given below)
  static const framesize_t sizes[VID_RES_MAX + 1] = { FRAMESIZE_HD, FRAMESIZE_HD, FRAMESIZE_FHD, FRAMESIZE_XGA,
                                                      FRAMESIZE_VGA, FRAMESIZE_HVGA, FRAMESIZE_VGA,
                                                      FRAMESIZE_HD, FRAMESIZE_HD };
  c.frame_size = sizes[vidRes];
  if (vidRes == 1 || vidRes >= 7) c.jpeg_buffer_size = 300 * 1024;    // a busy picture at the best quality is bigger
  else if (vidRes == 3) c.jpeg_buffer_size = 230 * 1024;
  c.jpeg_quality = vidQNow = vidQuality;
  c.fb_count = 3;                      // a little slack while a frame is being copied
  c.fb_location = CAMERA_FB_IN_PSRAM;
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

// ---------------------------------------------------------------------
//  Recording buffer
// ---------------------------------------------------------------------
static void ringCopy(uint32_t pos, const uint8_t *src, uint32_t n) {
  uint32_t off = pos % RING_SIZE;
  uint32_t first = n < RING_SIZE - off ? n : RING_SIZE - off;
  if (src) { memcpy(ring + off, src, first); if (n > first) memcpy(ring, src + first, n - first); }
  else { memset(ring + off, 0, first); if (n > first) memset(ring, 0, n - first); }
}

// Adds one chunk (video frame, empty "repeat" frame, or sound) to the buffer and the index.
static bool ringPush(bool video, const uint8_t *data, uint32_t len) {
  uint32_t pad = len & 1, total = 8 + len + pad;
  bool ok = false;
  xSemaphoreTake(ringMux, portMAX_DELAY);
  if (vidRecOpen && RING_SIZE - (rHead - rTail) >= total && idxCount < IDX_MAX) {
    uint8_t hdr[8];
    memcpy(hdr, video ? "00dc" : "01wb", 4);
    aviPut32(hdr + 4, len);
    ringCopy(rHead, hdr, 8);
    if (len) ringCopy(rHead + 8, data, len);
    if (pad) ringCopy(rHead + 8 + len, nullptr, 1);
    aviIndexEntry(recIdx + idxCount * 16, video, 4 + moviPos, len);
    idxCount++;
    moviPos += total;
    if (video) recSlots++; else recAudioBytes += len;
    if (len > recMaxChunk) recMaxChunk = len;
    rHead += total;                     // last, so the writer only sees finished chunks
    ok = true;
  }
  xSemaphoreGive(ringMux);
  return ok;
}

// Keeps the video's timing right: a long gap between frames (a dropped frame, or the
// camera slowing down in the dark) becomes empty "show the last frame again" entries.
static void recPushFrame(const uint8_t *buf, size_t len, int64_t ts) {
  if (!recVideoStarted) {
    recT0 = recLastTs = ts;
    recCal = 0; recCalSum = 0; recPeriod = 0;
    recVideoStarted = true;
  } else {
    int64_t d = ts - recLastTs;
    recLastTs = ts;
    if (recCal < 10) {
      recCalSum += d;
      if (++recCal == 10) recPeriod = recCalSum / 10.0f;
    } else if (d < recPeriod * 1.4f) {
      recPeriod = recPeriod * 0.95f + d * 0.05f;
    } else if (d > recPeriod * 1.6f) {
      int gaps = (int)(d / recPeriod + 0.5f) - 1;
      if (gaps > 120) gaps = 120;
      for (int i = 0; i < gaps; i++) ringPush(true, nullptr, 0);
    }
  }
  if (!ringPush(true, buf, len)) {      // the card is behind: keep the timing, skip the picture
    ringPush(true, nullptr, 0);
    recDrops++;
  }
}

static void vidCaptureTask(void *) {
  while (!vidTaskQuit) {
    camera_fb_t *fb = esp_camera_fb_get();
    if (!fb) { vTaskDelay(2); continue; }
    int64_t ts = tsUs(fb);
    vidFrameAt = millis();
    if (vidPrevTs && ts > vidPrevTs) {
      float inst = 1e6f / (float)(ts - vidPrevTs);
      vidFps = vidFps == 0 ? inst : vidFps * 0.9f + inst * 0.1f;
    }
    vidPrevTs = ts;
    // With nobody watching live, a copy now and then is enough (for a photo during a video): copying every
    // picture twice kept the slow memory busy, which the recording needs
    if (vidStreamers > 0 || ts - latestTs > 300000) publishLatest(fb->buf, fb->len, ts);
    if (vidRecOpen) recPushFrame(fb->buf, fb->len, ts);
    esp_camera_fb_return(fb);
  }
  xEventGroupSetBits(vidEvents, VEV_CAP_EXIT);   // last: the camera may be switched off from here on
  vTaskDelete(nullptr);
}

static void vidAudioTask(void *) {
  static int16_t tmp[512];
  static uint8_t chunk[4096];           // 128 ms of sound
  size_t have = 0;
  while (!recAudioQuit) {
    size_t got = mic.readBytes((char *)tmp, sizeof tmp);
    if (got >= 2) voiceFeed(tmp, got / 2);           // voice commands keep listening during the video
    if (!recVideoStarted || got == 0) continue;   // the sound starts with the first frame
    size_t off = 0;
    while (off < got) {
      size_t n = got - off < sizeof(chunk) - have ? got - off : sizeof(chunk) - have;
      memcpy(chunk + have, (uint8_t *)tmp + off, n);
      have += n; off += n;
      if (have == sizeof(chunk)) { ringPush(false, chunk, have); have = 0; }
    }
  }
  if (have >= 2) ringPush(false, chunk, have & ~1u);   // (dropped if the buffer is already closed)
  xEventGroupSetBits(vidEvents, RW_AUDIO);         // last: the microphone may be released from here on
  vTaskDelete(nullptr);
}

static void recHeader(uint8_t *h, bool final, uint32_t entries, uint32_t moviBytes, uint32_t slots) {
  AviInfo a = {};
  a.width = vidW; a.height = vidH;
  a.videoSlots = slots;
  a.audioBytes = recAudioBytes;
  a.moviBytes = moviBytes;
  a.indexEntries = final ? entries : 0;
  a.maxChunk = recMaxChunk;
  uint32_t periodUs = recPeriod > 0 ? (uint32_t)recPeriod : 28700;
  if (final && slots > 1 && recLastTs > recT0) {
    uint64_t durMs = (uint64_t)(recLastTs - recT0 + periodUs) / 1000;   // exact average rate
    a.rate = slots * 1000; a.scale = (uint32_t)(durMs ? durMs : 1);
  } else {
    a.rate = 1000000; a.scale = periodUs;
  }
  aviBuildHeader(h, a);
}

static TaskHandle_t recWriterH = nullptr;        // set only when its stack is in PSRAM (then recWriterFree deletes it)

static void vidWriterTask(void *own) {
  // Ordinary memory is several times faster here than PSRAM, but Bluetooth and Wi-Fi drop messages without some of it
  uint32_t piece = WRITE_PIECE;
  while (piece > 8192 && heap_caps_get_free_size(MALLOC_CAP_INTERNAL) < piece + 26000) piece /= 2;
  uint8_t *wbuf = nullptr;
  for (; !wbuf && piece >= 4096; piece /= 2) {
    wbuf = (uint8_t *)heap_caps_malloc(piece, MALLOC_CAP_DMA | MALLOC_CAP_INTERNAL);
    if (wbuf) break;
  }
  if (!wbuf) { piece = WRITE_PIECE; wbuf = (uint8_t *)ps_malloc(piece); }
  uint32_t lastHeader = millis(), safeEntries = 0, safeSlots = 0;
  while (wbuf) {
    uint32_t avail = rHead - rTail;
    // Closed (no producer adds any more) and asked to finish: write out what's left, then the index
    bool finishing = recWriterQuit && !vidRecOpen;
    if (avail >= piece || (finishing && avail > 0)) {
      uint32_t n = avail < piece ? avail : piece;
      uint32_t off = rTail % RING_SIZE, first = n < RING_SIZE - off ? n : RING_SIZE - off;
      memcpy(wbuf, ring + off, first);
      if (n > first) memcpy(wbuf + first, ring, n - first);
      if (recFile.write(wbuf, n) != n) { recWriteError = true; break; }
      rTail += n;
      recFileBytes += n;
    } else if (finishing) {
      break;
    } else {
      vTaskDelay(pdMS_TO_TICKS(4));
    }
    // Every 10 s, update the header so a sudden power cut still leaves a playable file
    if (millis() - lastHeader > 10000 && !finishing) {
      lastHeader = millis();
      uint32_t written = recFileBytes;
      while (safeEntries < idxCount) {
        const uint8_t *e = recIdx + safeEntries * 16;
        uint32_t end = get32(e + 8) - 4 + 8 + get32(e + 12);
        if (end > written) break;
        if (!memcmp(e, "00dc", 4)) safeSlots++;
        safeEntries++;
      }
      uint8_t h[AVI_HDR_LEN];
      recHeader(h, false, 0, written, safeSlots);
      size_t pos = recFile.position();
      recFile.seek(0);
      recFile.write(h, AVI_HDR_LEN);
      recFile.flush();                           // without this the card still lists the file as empty after a power cut
      recFile.seek(pos);
    }
  }
  recWriterFinalizing = true;
  if (wbuf && !recWriteError) {
    // Index, then the final header
    uint8_t tag[8];
    memcpy(tag, "idx1", 4);
    aviPut32(tag + 4, idxCount * 16);
    bool ok = recFile.write(tag, 8) == 8;
    for (uint32_t i = 0; ok && i < idxCount * 16; i += piece) {
      uint32_t n = idxCount * 16 - i < piece ? idxCount * 16 - i : piece;
      memcpy(wbuf, recIdx + i, n);
      ok = recFile.write(wbuf, n) == n;
    }
    uint8_t h[AVI_HDR_LEN];
    recHeader(h, true, idxCount, moviPos, recSlots);
    ok = ok && recFile.seek(0) && recFile.write(h, AVI_HDR_LEN) == AVI_HDR_LEN;
    if (!ok) recWriteError = true;
  }
  recFile.close();
  if (wbuf) free(wbuf); else recWriteError = true;
  xEventGroupSetBits(vidEvents, RW_WRITER);        // last: the buffers may be freed from here on
  if (own) vTaskSuspend(nullptr);                  // recWriterFree deletes it
  vTaskDelete(nullptr);
}

// ---------------------------------------------------------------------
//  Starting and stopping
// ---------------------------------------------------------------------
static bool vidSyncObjects() {
  if (!latestMux) latestMux = xSemaphoreCreateMutex();
  if (!ringMux) ringMux = xSemaphoreCreateMutex();
  if (!vidEvents) vidEvents = xEventGroupCreate();
  return latestMux && ringMux && vidEvents;
}

static bool vidEngineStart() {
  if (vidCapStalled) return false;             // the last capture task hasn't stopped yet (videoLoop finishes it)
  if (vidRun) return true;
  if (camOn) { esp_camera_deinit(); camOn = false; camHi = false; }
  if (!vidSyncObjects()) return false;
  if (!latestBuf) latestBuf = (uint8_t *)ps_malloc(LATEST_MAX);
  if (!latestBuf) return false;
  vidRun = true;                       // (for cpuUpdate; cleared again if the camera fails)
  cpuUpdate();
  if (!vidCameraInit()) { esp_camera_deinit(); vidRun = false; cpuUpdate(); return false; }
  latestLen = 0; latestTs = 0;
  vidFps = 0; vidPrevTs = 0;
  vidFrameAt = millis();
  vidTaskQuit = false;
  xEventGroupClearBits(vidEvents, VEV_CAP_EXIT);
  if (xTaskCreatePinnedToCore(vidCaptureTask, "vidcap", 4096, nullptr, 4, nullptr, 0) != pdPASS) {
    esp_camera_deinit();                       // no task was created, so nothing else uses the camera
    vidRun = false; cpuUpdate();
    sendLog("Video: couldn't start the camera task (memory)");
    return false;
  }
  vidIdleAt = millis();
  return true;
}

// The capture task waits at most the camera driver's frame timeout (about 4 s) inside esp_camera_fb_get
static void vidEngineFinishStop() {
  esp_camera_deinit();
  vidCapStalled = false;
  vidRun = false;
  vidFps = 0;
  cpuUpdate();
}

static void vidEngineStop() {
  if (!vidRun || vidCapStalled) return;
  vidTaskQuit = true;
  if (xEventGroupWaitBits(vidEvents, VEV_CAP_EXIT, pdFALSE, pdTRUE, pdMS_TO_TICKS(6000)) & VEV_CAP_EXIT) {
    vidEngineFinishStop();
  } else {
    // Switching the camera off under a running task would crash it: keep it on until the task has stopped
    vidCapStalled = true;
    sendLog("Video: the camera task is slow to stop; the camera switches off once it has");
  }
}

// ---- Recording: the shared stop path (also rolls back a start that failed part way)
static void recReleaseMicIfDone() {
  if (!recLc.micReleasable()) return;
  vidMicBusy = false;
  micRelease(MIC_VIDEO);
  recLc.micReleased();
}

// The writer has said it's finished: its stack is given back (a task can't free the stack it stands on).
static void recWriterFree() {
  if (!recWriterH || (recLc.alive & RW_WRITER)) return;
  for (int i = 0; i < 100 && eTaskGetState(recWriterH) != eSuspended; i++) delay(1);
  vTaskDeleteWithCaps(recWriterH);
  recWriterH = nullptr;
}

// Frees what no task can reach any more and returns to IDLE if everything has stopped.
static bool recFinishCleanup(bool keepBuffers) {
  recReleaseMicIfDone();
  recWriterFree();
  if (!keepBuffers && recLc.mayFreeBuffers()) {   // memory back (voice commands use it)
    free(ring); ring = nullptr; free(recIdx); recIdx = nullptr;
    recLc.buffersFreed();
  }
  return recLc.finish();
}

// Stops the sound task, closes the buffer, lets the writer finish the file, then cleans up. Waits on the tasks'
// exit signals (with a deadline), never frees memory a task can still reach. True if it all stopped.
static bool recStopCore(bool keepBuffers) {
  recLc.beginStop();
  if (recLc.alive & RW_AUDIO) {                  // 1. the sound task pushes its last piece and stops
    recAudioQuit = true;
    if (xEventGroupWaitBits(vidEvents, RW_AUDIO, pdFALSE, pdTRUE, pdMS_TO_TICKS(1500)) & RW_AUDIO)
      recLc.workerExited(RW_AUDIO);
  }
  xSemaphoreTake(ringMux, portMAX_DELAY);        // 2. nothing more goes into the buffer, from any task
  vidRecOpen = false;
  xSemaphoreGive(ringMux);
  recLc.closeRing();
  recReleaseMicIfDone();
  if (recLc.alive & RW_WRITER) {                 // 3. the writer empties the buffer, writes the index, closes
    recWriterQuit = true;
    if (xEventGroupWaitBits(vidEvents, RW_WRITER, pdFALSE, pdTRUE, pdMS_TO_TICKS(20000)) & RW_WRITER)
      recLc.workerExited(RW_WRITER);
    if (recWriterFinalizing) recLc.writerFinalizing();
  }
  recLc.settle();                                // CLEANUP, or STALLED if a task is still running
  return recFinishCleanup(keepBuffers);
}

// A start that failed part way: undo everything, remove the unfinished file, tell the app.
static void recRollBack(const char *msg, uint8_t ev) {
  bool writerRan = recLc.alive & RW_WRITER;
  bool clean = recStopCore(false);
  if (!writerRan) recFile.close();               // (the writer closes it when it ran)
  if (clean && recPath[0]) card().remove(recPath);
  sendLog(msg);
  if (!clean) sendLog("Video: still cleaning up after the failed start");
  sendEvent(EV_VIDEO, ev); beepKind(3);
}

// Called from videoLoop while a stop is STALLED: finishes the cleanup once the late task has exited.
static void recCheckStalled() {
  if (recLc.state != REC_STALLED || !vidEvents) return;
  EventBits_t b = xEventGroupGetBits(vidEvents);
  if (b & RW_AUDIO) recLc.workerExited(RW_AUDIO);
  if (b & RW_WRITER) recLc.workerExited(RW_WRITER);
  if (recFinishCleanup(false)) sendLog("Video: the last recording has finished saving");
}

void videoStartRecording(bool fromButton) {
  if (vidRec || otaActive) return;
  if (modelBusy) {                               // the clip restarts when it's in
    sendLog("Video: the speech model is being installed; try again in a minute");
    sendEvent(EV_VIDEO, 3); beepKind(3);
    return;
  }
  if (recLc.busy()) {                            // the last recording is still being saved (or cleaned up)
    sendLog("Video: the last recording is still being saved; try again in a moment");
    sendEvent(EV_VIDEO, 3); beepKind(3);
    return;
  }
  if (talking()) stopRecording();               // a voice message in progress
  sdRetryAt = millis();
  if (!sdReady()) {
    sendLog("Video needs a microSD card in the clip");
    sendEvent(EV_VIDEO, 3); beepKind(3);
    return;
  }
  // The free space as counted at mount and kept up to date since: counting again here could hold the clip
  // for many seconds on a big card. Not known yet (still counting): start anyway, and let the count finish.
  recFreeGuess = cardFreeMb < 0 && cardFreeBusy;
  recFreeStart = cardFreeMb >= 0 ? (uint64_t)cardFreeMb * 1048576ULL : (recFreeGuess ? 64ULL * 1024 * 1048576ULL : cardFreeBytes());
  if (cardFreeMb < 0 && !recFreeGuess) cardFreeMb = recFreeStart / 1048576ULL;
  if (recFreeStart < 200ULL * 1048576ULL) {
    sendLog("The microSD card is full: delete some videos first");
    sendEvent(EV_VIDEO, 2); beepKind(3);
    return;
  }
  if (!vidSyncObjects()) { sendLog("Not enough memory for video"); sendEvent(EV_VIDEO, 3); beepKind(3); return; }
  recLc.begin();                                 // ALLOCATING
  fastFilesMakeRoom();
  recPath[0] = 0;
  if (!ring) RING_SIZE = voiceOn() ? 1280 * 1024 : 2560 * 1024;
  if (!ring) ring = (uint8_t *)ps_malloc(RING_SIZE);
  if (!recIdx) recIdx = (uint8_t *)ps_malloc(IDX_MAX * 16);
  if (ring || recIdx) recLc.buffersAllocated();
  if (!ring || !recIdx) { recRollBack("Not enough memory for video", 3); return; }
  uint32_t epoch = nowEpoch();
  char path[sizeof recPath];
  // Never over an older video: the numbers start again after a USB install, and the clock can be set back.
  // (Not checked while the free space is being counted: the card doesn't answer then.)
  if (epoch) {
    do snprintf(path, sizeof path, "/video/V_%010lu.avi", (unsigned long)epoch++); while (!cardFreeBusy && card().exists(path));
  } else {
    uint16_t n = prefs.getUShort("vnum", 0);
    do snprintf(path, sizeof path, "/video/N_%05u.avi", (unsigned)++n); while (!cardFreeBusy && card().exists(path));
    prefs.putUShort("vnum", n);
  }
  recFile = card().open(path, FILE_WRITE);
  if (!recFile) { recRollBack("Couldn't create a video file on the card", 4); return; }
  strcpy(recPath, path);
  if (!vidEngineStart()) { recRollBack("Camera failed to start for video", 3); return; }
  uint8_t h[AVI_HDR_LEN];
  recHeader(h, false, 0, 0, 0);
  if (recFile.write(h, AVI_HDR_LEN) != AVI_HDR_LEN) { recRollBack("Couldn't write to the video file on the card", 4); return; }
  rHead = 0; rTail = 0;
  idxCount = moviPos = recSlots = recAudioBytes = recMaxChunk = recDrops = 0;
  recFileBytes = 0;
  recVideoStarted = false;
  recWriteError = false; recWriterFinalizing = false;
  recWriterQuit = false; recAudioQuit = false;
  xEventGroupClearBits(vidEvents, RW_WRITER | RW_AUDIO);
  // The microphone, if the clip has one: a video with a working microphone but no sound isn't recorded
  if (micOk) {
    if (!micAcquire(MIC_VIDEO)) { recRollBack("Video: the microphone failed to start", 3); return; }
    recLc.micAcquired();
  }
  xSemaphoreTake(ringMux, portMAX_DELAY);
  vidRecOpen = true;
  xSemaphoreGive(ringMux);
  recLc.openRing();
  // Its stack in PSRAM: a free piece of 8 KB of ordinary memory isn't always there
  if (xTaskCreatePinnedToCoreWithCaps(vidWriterTask, "vidwrite", 8192, (void *)1, 2, &recWriterH, 1, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT) != pdPASS) recWriterH = nullptr;
  if (!recWriterH && xTaskCreatePinnedToCore(vidWriterTask, "vidwrite", 8192, nullptr, 2, nullptr, 1) != pdPASS) {
    recRollBack("Video: couldn't start the card writer (memory)", 3);
    return;
  }
  recLc.workerStarted(RW_WRITER);
  if (recLc.micHeld) {
    vidMicBusy = true;                           // (voice commands listen through the video's sound from now)
    if (xTaskCreatePinnedToCore(vidAudioTask, "vidsound", 4096, nullptr, 3, nullptr, 0) != pdPASS) {
      vidMicBusy = false;
      recRollBack("Video: couldn't start the sound task (memory)", 3);
      return;
    }
    recLc.workerStarted(RW_AUDIO);
  }
  recLc.commit();                                // RECORDING
  vidRec = true;
  recStartMs = millis();
  lastVidStatus = 0;
  if (vidRolling) return;
  beepKind(5);
  sendEvent(EV_VIDEO, 1);
  char msg[80];
  snprintf(msg, sizeof msg, "Recording video %ux%u (%s card mode)", vidW, vidH, sdIsMmc ? "fast" : "SPI");
  sendLog(msg);
}

// why: shown in the app's log; nullptr = starting the next file (no beep)
void videoStopRecording(const char *why) {
  if (!vidRec) return;
  bool clean = recStopCore(vidRolling);          // the buffers are kept for the next file when rolling over
  vidRec = false;
  bool err = recWriteError || !clean;
  if (!recFreeGuess) cardFreeMb = (int32_t)((recFreeStart - recFileBytes) / 1048576ULL);
  else if (cardFreeMb >= 0) cardFreeMb -= (int32_t)(recFileBytes / 1048576UL);   // counted meanwhile (a little high)
  recFreeGuess = false;
  if (!clean) sendLog("Video: the card is slow; the recording finishes saving in the background");
  if (why) {
    char msg[150];
    uint32_t secs = (millis() - recStartMs) / 1000;
    snprintf(msg, sizeof msg, "Video %s: %s, %lu s, %lu frames%s%s", why, recPath + 7, (unsigned long)secs,
             (unsigned long)recSlots, recDrops ? ", some frames skipped (slow card)" : "",
             recWriteError ? ". The card had a write error" : "");
    sendLog(msg);
    beepKind(err ? 3 : 6);
    sendEvent(EV_VIDEO, err ? 4 : 0);
  }
}

// The picture size or the flip changed. Live view restarts the camera with it at once (the viewer just
// sees a short pause); a recording keeps going and the change applies from the next recording.
void videoCameraChanged() {
  if (vidRun && !vidRec) vidEngineStop();       // videoLoop starts it again while someone is watching
}

static void recFreeAfterRoll() {        // the next file didn't start: the kept buffers aren't needed
  if (!vidRec && ring && recLc.mayFreeBuffers()) { free(ring); ring = nullptr; free(recIdx); recIdx = nullptr; recLc.buffersFreed(); }
}

// The camera can stop giving pictures (a loose cable, a fault in its driver); a recording then went on as sound only.
// It is switched off and on again, and a recording goes on in a new file. Only once in a row: if there was no picture
// since the last time either, the recording stops.
static void videoCheckCamera() {
  uint32_t at = vidFrameAt;                      // (read before the time: the capture task keeps changing it)
  if (!vidRun || vidCapStalled || millis() - at < 12000) return;
  bool rec = vidRec, again = rec && recVideoStarted;
  if (again) { vidRolling = true; videoStopRecording(nullptr); }
  else if (rec) videoStopRecording("stopped: the camera gives no pictures");
  sendLog("Video: the camera stopped giving pictures; switching it off and on");
  vidEngineStop();                               // (videoLoop starts it again for someone watching live)
  if (!again) return;
  videoStartRecording(false);
  vidRolling = false;
  recFreeAfterRoll();
}

void videoStopAll() {
  videoStopRecording("stopped");
  vidEngineStop();
}

void videoLoop() {
  static bool cardBad = false;                   // the card failed while its file was still open: let go of it after
  recCheckStalled();
  if (cardBad && !recFileBusy()) { cardBad = false; sdUnmount(); }
  videoCheckCamera();
  if (vidCapStalled && (xEventGroupGetBits(vidEvents) & VEV_CAP_EXIT)) vidEngineFinishStop();
  if (cardFreeCountMs >= 0) {
    char m[90];
    snprintf(m, sizeof m, "Card: %ld MB free, counted in %.1f s", (long)cardFreeMb, cardFreeCountMs / 1000.0f);
    cardFreeCountMs = -1;
    sendLog(m);
  }
  // Live viewers wake the camera; it goes back to sleep 3 s after the last one leaves
  if (vidStreamers > 0 && !vidRun && !otaActive && !vidCapStalled) {
    if (!vidEngineStart()) sendLog("Camera failed to start for live view");
  }
  if (vidRun) {
    if (vidRec || vidStreamers > 0) vidIdleAt = millis();
    else if (millis() - vidIdleAt > 3000) vidEngineStop();
  }
  // Give Wi-Fi more of the radio while someone watches live or fetches files (Bluetooth checks in less often)
  bool live = vidStreamers > 0 || fastFilesBusy();
  if (live != wasLive && secured && server && connHandle != 0xFFFF) {
    server->updateConnParams(connHandle, live ? 80 : 24, live ? 160 : 40, 0, 400);
    wasLive = live;
  }
  if (!vidRec) return;
  // The card is behind: smaller pictures for a while, rather than skipping some
  static uint32_t qAt = 0;
  static uint8_t qCalm = 0;
  if (millis() - qAt > 500) {
    qAt = millis();
    uint8_t q = camQuality(vidQNow, vidQuality, (int)((uint64_t)(rHead - rTail) * 100 / RING_SIZE), &qCalm);
    if (q != vidQNow) {
      if (vidQNow == vidQuality) sendLog("Video: the card is behind; smaller pictures for a while");
      vidQNow = q;
      sensor_t *s = esp_camera_sensor_get();
      if (s) s->set_quality(s, q);
    }
  }
  if (recWriteError || (sdMounted && cardType() == CARD_NONE)) {
    videoStopRecording("stopped: microSD card error");
    if (recFileBusy()) cardBad = true; else sdUnmount();
    return;
  }
  if (recFreeGuess && cardFreeMb >= 0 && !cardFreeBusy) {   // the count finished during the recording
    recFreeStart = (uint64_t)cardFreeMb * 1048576ULL + recFileBytes;
    recFreeGuess = false;
  }
  if (recFreeStart - recFileBytes < 100ULL * 1048576ULL) {
    videoStopRecording("stopped: the microSD card is full");
    sendEvent(EV_VIDEO, 2);
    return;
  }
  // A new file every few minutes keeps files a handy size (and well under the card's 4 GB limit)
  if (millis() - recStartMs > vidSegMin * 60000UL || idxCount > IDX_MAX - 3000 || recFileBytes > 3600UL * 1048576UL) {
    vidRolling = true;
    videoStopRecording(nullptr);
    videoStartRecording(false);                  // refused (and reported) if the last file is still saving
    vidRolling = false;
    recFreeAfterRoll();
    return;
  }
  if (secured && millis() - lastVidStatus > 10000) { lastVidStatus = millis(); sendStatus(); }
}

// ---------------------------------------------------------------------
//  Over Wi-Fi, for the app only (no browser page)
//    port 81: the file list, downloads, delete
//    port 82: live video (MJPEG) and single snapshots
//    port 83: fast downloads and watching recordings (VideoFiles.ino)
//  Every request needs ?k=<key>, a password the clip sends the app over encrypted Bluetooth.
// ---------------------------------------------------------------------
static httpd_handle_t httpFiles = nullptr, httpLive = nullptr;
// The servers are stopping: every long answer ends early. Stopping waits for the answer in progress, on the main loop,
// so one that went on (someone still watching live while Bluetooth had dropped) held up the whole clip.
static volatile bool webQuit = false;

static bool keyOk(httpd_req_t *r) {
  char q[96], k[24];
  if (httpd_req_get_url_query_str(r, q, sizeof q) != ESP_OK) return false;
  if (httpd_query_key_value(q, "k", k, sizeof k) != ESP_OK) return false;
  return pageKey[0] && strcmp(k, pageKey) == 0;
}

static esp_err_t deny(httpd_req_t *r) {
  httpd_resp_set_status(r, "403 Forbidden");
  httpd_resp_set_type(r, "text/plain");
  return httpd_resp_sendstr(r, "no");
}

static bool goodName(const char *n) {
  size_t len = strlen(n);
  if (len < 5 || len > 30 || strcmp(n + len - 4, ".avi")) return false;
  for (size_t i = 0; i < len; i++) if (!(isalnum((int)n[i]) || n[i] == '_' || n[i] == '.' || n[i] == '-')) return false;
  return n[0] != '.';
}

// Looks after the card before a list: 0 no card, 1 busy (its free space is being counted), 2 ready.
// The web server never mounts or unmounts it: it asks the main loop and waits a moment.
static int cardForList() {
  if (sdMounted && !recFileBusy() && !cardFreeBusy && !sdAnswers()) {   // taken out
    sdGone = 1;
    for (int i = 0; i < 60 && sdGone; i++) delay(50);
    uint8_t asked = 1;
    if (sdGone.compare_exchange_strong(asked, 0)) return 1;   // the main loop was busy all along: take it back, ask again later
    while (sdGone) delay(20);                                 // (it had just begun)
  }
  if (!sdMounted && !vidRec) {                 // look for the card now (the main loop mounts it), not in 3 hours
    sdMountRequest = true;
    for (int i = 0; i < 80 && sdMountRequest; i++) delay(50);
  }
  if (!sdMounted) return 0;
  // The card's free space is being counted (once, after the card is mounted): it holds the card, so answer
  // at once instead of waiting behind it; the app asks again in a few seconds
  if (!cardFreeBusy && !vidRec && cardFreeMb < 0) cardFreeRefresh();   // unknown (the count failed): count again
  return cardFreeBusy ? 1 : 2;
}
static long cardFreeNowMb() {
  return vidRec && !recFreeGuess ? (long)((recFreeStart - recFileBytes) / 1048576ULL) : (vidRec ? -1L : (long)cardFreeMb);
}

static esp_err_t hList(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  httpd_resp_set_type(r, "application/json");
  httpd_resp_set_hdr(r, "Cache-Control", "no-store");
  int state = cardForList();
  if (state == 0) return httpd_resp_sendstr(r, "{\"rec\":false,\"free\":-1,\"files\":[],\"card\":false}");
  if (state == 1) return httpd_resp_sendstr(r, "{\"rec\":false,\"free\":-1,\"files\":[],\"card\":true,\"busy\":true}");
  CardUse use;
  if (!use.ok) return httpd_resp_sendstr(r, "{\"rec\":false,\"free\":-1,\"files\":[],\"card\":true,\"busy\":true}");
  uint32_t t0 = millis();
  String js = String("{\"rec\":") + (vidRec ? "true" : "false") + ",\"free\":" +
              cardFreeNowMb() + ",\"files\":[";
  File dir = card().open("/video");
  int count = 0;
  uint8_t h[AVI_HDR_LEN];
  for (File f = dir ? dir.openNextFile() : File(); f && count < 300 && !cardLetGo; f = dir.openNextFile()) {
    String n = f.name();
    if (!f.isDirectory() && goodName(n.c_str())) {
      bool busy = recFileBusy() && strcmp(recPath + 7, n.c_str()) == 0;
      uint16_t w = 0, hh = 0; uint32_t slots = 0, rate = 0, scale = 1;
      size_t got = f.read(h, sizeof h);
      aviReadHeader(h, got, &w, &hh, &slots, &rate, &scale);
      float fps = scale ? (float)rate / scale : 0;
      float secs = fps > 0 ? slots / fps : 0;
      char e[160];
      snprintf(e, sizeof e, "%s{\"n\":\"%s\",\"b\":%lu,\"s\":%.1f,\"f\":%.1f,\"w\":%u,\"h\":%u,\"busy\":%s}", count ? "," : "",
               n.c_str(), (unsigned long)f.size(), secs, fps, w, hh, busy ? "true" : "false");
      js += e;
      count++;
    }
    f.close();
  }
  if (dir) dir.close();
  if (millis() - t0 > 3000) {                    // slow card: say so in the activity log
    char m[80];
    snprintf(m, sizeof m, "Video list took %lu s (%d files)", (unsigned long)((millis() - t0) / 1000), count);
    sendLog(m);
  }
  js += "],\"card\":true}";
  return httpd_resp_send(r, js.c_str(), js.length());
}

static bool sendAll(httpd_req_t *r, const uint8_t *d, size_t n) {
  while (n) {
    int s = httpd_send(r, (const char *)d, n);
    if (s <= 0) return false;
    d += s; n -= s;
  }
  return true;
}

// Work space for the card explorer: one, because this server handles one request at a time, and in PSRAM, because
// ordinary memory gets tight with video, voice and Wi-Fi together. Made at the first request and kept.
struct ExplorerBuf {
  char q[513], enc[513], path[CARD_PATH_MAX + 1], name[300], e[480], head[110];
  uint8_t h[AVI_HDR_LEN];
};
static ExplorerBuf *xb = nullptr;

// The path in ?p=, decoded and checked, into xb->path.
static bool reqPath(httpd_req_t *r) {
  if (!xb) xb = (ExplorerBuf *)ps_malloc(sizeof(ExplorerBuf));
  if (!xb) return false;
  if (httpd_req_get_url_query_str(r, xb->q, sizeof xb->q) != ESP_OK ||
      httpd_query_key_value(xb->q, "p", xb->enc, sizeof xb->enc) != ESP_OK) return false;
  return cardPath(xb->enc, xb->path, sizeof xb->path);
}

// The card explorer: what's in one folder (?p=/video). Sub-folders have "d":1; the clip's own videos also have their
// length, frame rate and size. At most 300 entries ("more" says there are others).
static esp_err_t hDir(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  httpd_resp_set_type(r, "application/json");
  httpd_resp_set_hdr(r, "Cache-Control", "no-store");
  if (!reqPath(r)) { httpd_resp_set_status(r, "400 Bad Request"); return httpd_resp_sendstr(r, "{}"); }
  const char *path = xb->path;
  char *name = xb->name, *e = xb->e, *head = xb->head;
  const size_t eSize = sizeof xb->e;
  int state = cardForList();
  if (state == 0) return httpd_resp_sendstr(r, "{\"card\":false,\"files\":[]}");
  if (state == 1) return httpd_resp_sendstr(r, "{\"card\":true,\"busy\":true,\"files\":[]}");
  CardUse use;
  if (!use.ok) return httpd_resp_sendstr(r, "{\"card\":true,\"busy\":true,\"files\":[]}");
  File dir = card().open(path);
  if (!dir || !dir.isDirectory()) {
    if (dir) dir.close();
    return httpd_resp_sendstr(r, "{\"card\":true,\"gone\":true,\"files\":[]}");
  }
  uint32_t t0 = millis();
  bool videos = strcmp(path, "/video") == 0, more = false;
  int count = 0;
  String js;
  js.reserve(8192);
  for (File f = dir.openNextFile(); f; f = dir.openNextFile()) {
    if (count >= 300 || cardLetGo) { more = true; f.close(); break; }
    if (jsonName(f.name(), name, sizeof xb->name)) {
      int k;
      if (f.isDirectory()) k = snprintf(e, eSize, "%s{\"n\":\"%s\",\"d\":1}", count ? "," : "", name);
      else {
        k = snprintf(e, eSize, "%s{\"n\":\"%s\",\"b\":%lu,\"t\":%ld", count ? "," : "", name, (unsigned long)f.size(), (long)f.getLastWrite());
        if (videos && goodName(f.name())) {
          uint16_t w = 0, hh = 0; uint32_t slots = 0, rate = 0, scale = 1;
          size_t got = f.read(xb->h, sizeof xb->h);
          aviReadHeader(xb->h, got, &w, &hh, &slots, &rate, &scale);
          float fps = scale ? (float)rate / scale : 0;
          bool busy = recFileBusy() && strcmp(recPath + 7, f.name()) == 0;
          k += snprintf(e + k, eSize - k, ",\"s\":%.1f,\"f\":%.1f,\"w\":%u,\"h\":%u,\"busy\":%s", fps > 0 ? slots / fps : 0.0f, fps, w, hh,
                        busy ? "true" : "false");
        }
        k += snprintf(e + k, eSize - k, "}");
      }
      if (k > 0 && k < (int)eSize) { js += e; count++; }
    }
    f.close();
  }
  dir.close();
  if (millis() - t0 > 3000) {
    char m[90];
    snprintf(m, sizeof m, "Card folder list took %lu s (%d entries)", (unsigned long)((millis() - t0) / 1000), count);
    sendLog(m);
  }
  snprintf(head, sizeof xb->head, "{\"card\":true,\"rec\":%s,\"free\":%ld,\"more\":%s,\"files\":[", vidRec ? "true" : "false", cardFreeNowMb(),
           more ? "true" : "false");
  if (httpd_resp_send_chunk(r, head, strlen(head)) != ESP_OK) return ESP_FAIL;
  if (js.length() && httpd_resp_send_chunk(r, js.c_str(), js.length()) != ESP_OK) return ESP_FAIL;
  if (httpd_resp_send_chunk(r, "]}", 2) != ESP_OK) return ESP_FAIL;
  return httpd_resp_send_chunk(r, nullptr, 0);
}

// Sends one file from the card, or the part of it asked for (Range).
static esp_err_t sendCardFile(httpd_req_t *r, const char *path, const char *type) {
  if (recFileBusy() && strcasecmp(path, recPath) == 0) {
    httpd_resp_set_status(r, "409 Conflict");
    return httpd_resp_sendstr(r, "Still recording: stop the video first");
  }
  if (cardFreeBusy) { httpd_resp_set_status(r, "503 Busy"); return httpd_resp_sendstr(r, "busy"); }
  CardUse use;
  if (!use.ok) { httpd_resp_set_status(r, "503 Busy"); return httpd_resp_sendstr(r, "busy"); }
  File f = card().open(path);
  if (!f || f.isDirectory()) { if (f) f.close(); httpd_resp_send_404(r); return ESP_OK; }
  uint32_t size = f.size(), start = 0, end = size ? size - 1 : 0;
  char range[48];
  bool partial = httpd_req_get_hdr_value_str(r, "Range", range, sizeof range) == ESP_OK && byteRange(range, size, &start, &end);
  uint32_t left = size ? end - start + 1 : 0;
  char hdr[260];
  int hl = snprintf(hdr, sizeof hdr, "HTTP/1.1 %s\r\nContent-Type: %s\r\nContent-Length: %lu\r\nAccept-Ranges: bytes\r\nConnection: close\r\n",
                    partial ? "206 Partial Content" : "200 OK", type, (unsigned long)left);
  if (partial) hl += snprintf(hdr + hl, sizeof hdr - hl, "Content-Range: bytes %lu-%lu/%lu\r\n", (unsigned long)start, (unsigned long)end, (unsigned long)size);
  hl += snprintf(hdr + hl, sizeof hdr - hl, "\r\n");
  const size_t B = 16384;
  uint8_t *buf = (uint8_t *)heap_caps_malloc(B, MALLOC_CAP_DMA | MALLOC_CAP_INTERNAL);
  if (!buf) buf = (uint8_t *)ps_malloc(B);
  bool ok = buf && sendAll(r, (const uint8_t *)hdr, hl) && f.seek(start);
  while (ok && left && !webQuit && !cardLetGo) {
    size_t n = f.read(buf, left < B ? left : B);
    if (n == 0) break;                         // (the card was taken out: the phone sees the file end early)
    ok = sendAll(r, buf, n);
    left -= n;
  }
  free(buf);
  f.close();
  httpd_sess_trigger_close(r->handle, httpd_req_to_sockfd(r));
  return ESP_OK;
}

static esp_err_t hFile(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  if (!reqPath(r) || !sdMounted) { httpd_resp_send_404(r); return ESP_OK; }
  return sendCardFile(r, xb->path, "application/octet-stream");
}

// Deletes one file. Never a folder, the video being recorded, or a photo waiting to be sent: the main loop may be
// reading that one, and it goes by itself once the phone has it.
static esp_err_t hFileDelete(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  if (!reqPath(r) || !sdMounted) { httpd_resp_send_404(r); return ESP_OK; }
  const char *path = xb->path;
  if ((recFileBusy() && strcasecmp(path, recPath) == 0) || strncasecmp(path, "/kotoba/", 8) == 0) {
    httpd_resp_set_status(r, "409 Conflict");
    return httpd_resp_sendstr(r, "in use");
  }
  if (cardFreeBusy) { httpd_resp_set_status(r, "503 Busy"); return httpd_resp_sendstr(r, "busy"); }
  CardUse use;
  if (!use.ok) { httpd_resp_set_status(r, "503 Busy"); return httpd_resp_sendstr(r, "busy"); }
  File f = card().open(path);
  bool file = f && !f.isDirectory();
  uint32_t size = file ? (uint32_t)f.size() : 0;
  if (f) f.close();
  int gone = file ? fastFilesDelete(path) : 0;
  if (gone < 0) { httpd_resp_set_status(r, "409 Conflict"); return httpd_resp_sendstr(r, "in use"); }
  if (!gone) { httpd_resp_send_404(r); return ESP_OK; }
  if (cardFreeMb >= 0) cardFreeMb += (int32_t)(size / 1048576UL);
  return httpd_resp_sendstr(r, "deleted");
}

static esp_err_t hDownload(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  char name[40];
  const char *p = r->uri + 3;                  // after "/v/"
  size_t i = 0;
  while (p[i] && p[i] != '?' && i < sizeof(name) - 1) { name[i] = p[i]; i++; }
  name[i] = 0;
  if (!goodName(name) || !sdMounted) { httpd_resp_send_404(r); return ESP_OK; }
  String path = String("/video/") + name;
  if (recFileBusy() && path == recPath) {
    httpd_resp_set_status(r, "409 Conflict");
    return httpd_resp_sendstr(r, "Still recording: stop the video first");
  }
  CardUse use;
  if (!use.ok) { httpd_resp_set_status(r, "503 Busy"); return httpd_resp_sendstr(r, "busy"); }
  File f = card().open(path);
  if (!f) { httpd_resp_send_404(r); return ESP_OK; }
  uint32_t size = f.size(), start = 0;
  char range[48];
  bool partial = false;
  if (httpd_req_get_hdr_value_str(r, "Range", range, sizeof range) == ESP_OK) {
    unsigned long s = 0;
    if (sscanf(range, "bytes=%lu-", &s) == 1 && s < size) { start = s; partial = true; }
  }
  char hdr[400];
  int hl;
  if (partial)
    hl = snprintf(hdr, sizeof hdr, "HTTP/1.1 206 Partial Content\r\nContent-Type: video/x-msvideo\r\nContent-Length: %lu\r\n"
                  "Content-Range: bytes %lu-%lu/%lu\r\nAccept-Ranges: bytes\r\nContent-Disposition: attachment; filename=\"%s\"\r\n"
                  "Connection: close\r\n\r\n", (unsigned long)(size - start), (unsigned long)start, (unsigned long)(size - 1),
                  (unsigned long)size, name);
  else
    hl = snprintf(hdr, sizeof hdr, "HTTP/1.1 200 OK\r\nContent-Type: video/x-msvideo\r\nContent-Length: %lu\r\n"
                  "Accept-Ranges: bytes\r\nContent-Disposition: attachment; filename=\"%s\"\r\nConnection: close\r\n\r\n",
                  (unsigned long)size, name);
  const size_t B = 16384;
  uint8_t *buf = (uint8_t *)heap_caps_malloc(B, MALLOC_CAP_DMA | MALLOC_CAP_INTERNAL);
  if (!buf) buf = (uint8_t *)ps_malloc(B);
  bool ok = buf && sendAll(r, (const uint8_t *)hdr, hl) && f.seek(start);
  uint32_t left = size - start;
  while (ok && left && !webQuit && !cardLetGo) {
    size_t n = f.read(buf, left < B ? left : B);
    if (n == 0) break;
    ok = sendAll(r, buf, n);
    left -= n;
  }
  free(buf);
  f.close();
  httpd_sess_trigger_close(r->handle, httpd_req_to_sockfd(r));
  return ESP_OK;
}

static esp_err_t hDelete(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  char q[96], n[40];
  if (httpd_req_get_url_query_str(r, q, sizeof q) != ESP_OK || httpd_query_key_value(q, "n", n, sizeof n) != ESP_OK ||
      !goodName(n) || !sdMounted) { httpd_resp_send_404(r); return ESP_OK; }
  String path = String("/video/") + n;
  if (recFileBusy() && path == recPath) { httpd_resp_set_status(r, "409 Conflict"); return httpd_resp_sendstr(r, "recording"); }
  if (cardFreeBusy) { httpd_resp_set_status(r, "503 Busy"); return httpd_resp_sendstr(r, "busy"); }
  CardUse use;
  if (!use.ok) { httpd_resp_set_status(r, "503 Busy"); return httpd_resp_sendstr(r, "busy"); }
  File f = card().open(path);
  uint32_t size = f ? (uint32_t)f.size() : 0;
  if (f) f.close();
  int gone = fastFilesDelete(path.c_str());
  if (gone < 0) { httpd_resp_set_status(r, "409 Conflict"); return httpd_resp_sendstr(r, "in use"); }
  bool ok = gone > 0;
  if (ok && cardFreeMb >= 0) cardFreeMb += (int32_t)(size / 1048576UL);   // kept up to date, not counted again
  return httpd_resp_sendstr(r, ok ? "deleted" : "not found");
}

// The voice commands speech model, sent by the app over Wi-Fi into the "model" flash partition (so it
// needs no USB install). Body: the srmodels.bin file; header X-Sha256: its SHA-256. Written block by
// block, read back and checked, then the clip restarts to use it.
volatile uint32_t modelRestartAt = 0;
static esp_err_t hModel(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  const esp_partition_t *p = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_ANY, "model");
  char want[65] = "";
  httpd_req_get_hdr_value_str(r, "X-Sha256", want, sizeof want);
  size_t len = r->content_len;
  auto fail = [&](const char *status, const char *msg) {
    modelBusy = false;
    httpd_resp_set_status(r, status);
    sendLog(msg);
    return httpd_resp_sendstr(r, msg);
  };
  if (!p) return fail("500 Internal Server Error", "Speech model: this clip has no model partition (needs the USB install once)");
  if (len < 1024 || len > p->size || strlen(want) != 64) return fail("400 Bad Request", "Speech model: wrong size or no checksum");
  if (vidRec || otaActive) return fail("409 Conflict", "Speech model: busy (recording or updating), try again later");
  modelBusy = true;                              // voiceLoop stops voice commands (they read the old model)
  for (int i = 0; i < 300 && voiceUsingModel() && !webQuit; i++) delay(50);
  if (voiceUsingModel()) return fail("409 Conflict", "Speech model: voice commands didn't stop, try again");
  sendLog("Speech model: receiving from the phone");
  uint8_t *buf = (uint8_t *)heap_caps_malloc(4096, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
  if (!buf) return fail("500 Internal Server Error", "Speech model: out of memory");
  size_t got = 0, erased = 0;
  int silent = 0;
  // The first 4 bytes (how many models there are) are written last: until then the partition reads as empty, so a
  // transfer cut off by anything, a power cut included, is never loaded as a model
  uint8_t head[4] = {0xFF, 0xFF, 0xFF, 0xFF};
  while (got < len) {
    int n = httpd_req_recv(r, (char *)buf, len - got < 4096 ? len - got : 4096);
    // 5 s without anything. The phone may just be slow, but if it went out of range nothing would ever come
    if (n == HTTPD_SOCK_ERR_TIMEOUT && ++silent < 6 && !webQuit) continue;
    if (n <= 0 || webQuit) { free(buf); return fail("400 Bad Request", "Speech model: the transfer broke off; nothing used"); }
    while (erased < got + n) {                  // erase 64 KB ahead of the writing
      size_t e = p->size - erased < 65536 ? p->size - erased : 65536;
      if (esp_partition_erase_range(p, erased, e) != ESP_OK) { free(buf); return fail("500 Internal Server Error", "Speech model: flash erase failed"); }
      erased += e;
    }
    for (size_t i = 0; got + i < 4 && i < (size_t)n; i++) { head[got + i] = buf[i]; buf[i] = 0xFF; }
    if (esp_partition_write(p, got, buf, n) != ESP_OK) { free(buf); return fail("500 Internal Server Error", "Speech model: flash write failed"); }
    got += n;
    silent = 0;
  }
  if (esp_partition_write(p, 0, head, 4) != ESP_OK) { free(buf); return fail("500 Internal Server Error", "Speech model: flash write failed"); }
  // Read it back and check it is exactly what the phone sent
  Sha256Run c;
  sha256Begin(&c);
  uint8_t h[32];
  for (size_t o = 0; o < len; o += 4096) {
    size_t n = len - o < 4096 ? len - o : 4096;
    esp_partition_read(p, o, buf, n);
    sha256Part(&c, buf, n, o + n >= len, h);
  }
  free(buf);
  char hex[65];
  for (int i = 0; i < 32; i++) sprintf(hex + i * 2, "%02x", h[i]);
  if (strcasecmp(hex, want) != 0) {
    uint32_t zero = 0;                           // spoil the header, so a half-good model is never loaded
    esp_partition_erase_range(p, 0, 4096);
    esp_partition_write(p, 0, &zero, 4);
    return fail("422 Unprocessable Entity", "Speech model: the check failed; send it again");
  }
  char m[96];
  snprintf(m, sizeof m, "Speech model: installed (%u KB) and checked; the clip restarts to use it", (unsigned)(len / 1024));
  sendLog(m);
  httpd_resp_sendstr(r, "ok");
  modelRestartAt = millis() + 1500;              // the main loop restarts the clip
  return ESP_OK;
}

// Live video: one JPEG after another (MJPEG), each with the time it was taken (X-Timestamp, µs).
static esp_err_t hStream(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  uint8_t *buf = (uint8_t *)ps_malloc(LATEST_MAX);
  if (!buf) { httpd_resp_send_500(r); return ESP_OK; }
  httpd_resp_set_type(r, "multipart/x-mixed-replace;boundary=kotobaframe");
  httpd_resp_set_hdr(r, "Cache-Control", "no-store");
  httpd_resp_set_hdr(r, "Access-Control-Allow-Origin", "*");
  char vs[24];
  snprintf(vs, sizeof vs, "%ux%u", vidW, vidH);
  vidStreamers = vidStreamers + 1;
  uint32_t seq = latestSeq, waited = 0;
  while (!webQuit) {
    int64_t ts = 0;
    size_t n = latestMux ? copyLatest(buf, &seq, &ts) : 0;
    if (!n) {
      vTaskDelay(pdMS_TO_TICKS(4));
      if ((waited += 4) > 8000) break;          // the camera stopped
      continue;
    }
    waited = 0;
    char part[160];
    int pl = snprintf(part, sizeof part, "--kotobaframe\r\nContent-Type: image/jpeg\r\nContent-Length: %u\r\nX-Timestamp: %lld\r\n\r\n",
                      (unsigned)n, (long long)ts);
    if (httpd_resp_send_chunk(r, part, pl) != ESP_OK || httpd_resp_send_chunk(r, (const char *)buf, n) != ESP_OK ||
        httpd_resp_send_chunk(r, "\r\n", 2) != ESP_OK) break;
  }
  vidStreamers = vidStreamers - 1;
  free(buf);
  httpd_sess_trigger_close(r->handle, httpd_req_to_sockfd(r));
  return ESP_OK;
}

static esp_err_t hSnap(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  uint8_t *buf = (uint8_t *)ps_malloc(LATEST_MAX);
  if (!buf) { httpd_resp_send_500(r); return ESP_OK; }
  vidStreamers = vidStreamers + 1;
  uint32_t seq = latestSeq;
  size_t n = 0;
  for (int i = 0; i < 1500 && !n && !webQuit; i++) { n = latestMux ? copyLatest(buf, &seq, nullptr) : 0; if (!n) vTaskDelay(pdMS_TO_TICKS(4)); }
  vidStreamers = vidStreamers - 1;
  esp_err_t e;
  if (n) { httpd_resp_set_type(r, "image/jpeg"); e = httpd_resp_send(r, (const char *)buf, n); }
  else { httpd_resp_send_500(r); e = ESP_OK; }
  free(buf);
  return e;
}

void videoServersStart() {
  webQuit = false;
  fastFilesStart();
  if (!httpFiles) {
    httpd_config_t c = HTTPD_DEFAULT_CONFIG();
    c.server_port = 81;
    c.ctrl_port = 32781;
    c.stack_size = 8192;
    c.max_open_sockets = 4;
    c.lru_purge_enable = true;
    c.uri_match_fn = httpd_uri_match_wildcard;
    c.send_wait_timeout = 15;
    if (httpd_start(&httpFiles, &c) == ESP_OK) {
      httpd_uri_t u[] = {
        {"/api/list", HTTP_GET, hList, nullptr},
        {"/v/*", HTTP_GET, hDownload, nullptr}, {"/del", HTTP_POST, hDelete, nullptr},
        {"/model", HTTP_POST, hModel, nullptr},
        {"/api/dir", HTTP_GET, hDir, nullptr}, {"/api/file", HTTP_GET, hFile, nullptr},
        {"/api/remove", HTTP_POST, hFileDelete, nullptr},
      };
      for (auto &x : u) httpd_register_uri_handler(httpFiles, &x);
    } else httpFiles = nullptr;
  }
  if (!httpLive) {
    httpd_config_t c = HTTPD_DEFAULT_CONFIG();
    c.server_port = 82;
    c.ctrl_port = 32782;
    c.stack_size = 6144;
    c.max_open_sockets = 3;
    c.lru_purge_enable = true;
    c.send_wait_timeout = 5;
    if (httpd_start(&httpLive, &c) == ESP_OK) {
      httpd_uri_t u[] = { {"/stream", HTTP_GET, hStream, nullptr}, {"/snap", HTTP_GET, hSnap, nullptr} };
      for (auto &x : u) httpd_register_uri_handler(httpLive, &x);
    } else httpLive = nullptr;
  }
}

void videoServersStop() {
  webQuit = true;
  fastFilesStop();
  if (httpLive) { httpd_stop(httpLive); httpLive = nullptr; }
  if (httpFiles) { httpd_stop(httpFiles); httpFiles = nullptr; }
  vidStreamers = 0;
}
