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
bool recFileBusy() { return vidRec || recLc.busy(); }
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
  if (cardFreeBusy || !sdMounted || wifiOnly) return;   // (Wi-Fi only: the count would keep the files waiting)
  cardFreeBusy = true;
  cardFreeMb = -1;                               // (it may be another card)
  if (xTaskCreatePinnedToCore(cardFreeTask, "cardfree", 4096, nullptr, 3, nullptr, 0) != pdPASS) cardFreeBusy = false;
}
bool cardCounting() { return cardFreeBusy; }     // the card answers nothing else meanwhile
// The card was taken out while it was in use: let go of it, so the next look for a card starts afresh. Main loop only.
void sdDropGone() {
  if (sdMounted && !recFileBusy() && !cardFreeBusy) sdUnmount();
}

// ---- The web server (VideoWeb.ino, VideoFiles.ino)
static volatile bool webQuit = false;   // the servers are being stopped: requests under way give up
volatile uint32_t modelRestartAt = 0;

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

void videoStatus(StatusInfo &i) {
  i.vid = vidRec ? (vidStreamers > 0 ? "rec+live" : "rec") : (vidStreamers > 0 ? "live" : "off");
  i.vs = vidRec ? (unsigned long)((millis() - recStartMs) / 1000) : 0UL;
  i.vf = (int)(vidFps * 10); i.vd = recDrops; i.vw = vidW; i.vh = vidH; i.vq = vidQuality; i.vdim = vidDim; i.vseg = vidSegMin;
  i.vfree = vidRec && !recFreeGuess ? (long)((recFreeStart - recFileBytes) / 1048576ULL) : (vidRec ? -1L : (long)cardFreeMb);
  i.vcam = vidSensor; i.vmmc = sdIsMmc; i.pk = pageKey;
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
static bool recStopCore(bool keepBuffers, uint32_t waitMs) {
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
    if (xEventGroupWaitBits(vidEvents, RW_WRITER, pdFALSE, pdTRUE, pdMS_TO_TICKS(waitMs)) & RW_WRITER)
      recLc.workerExited(RW_WRITER);
    if (recWriterFinalizing) recLc.writerFinalizing();
  }
  recLc.settle();                                // CLEANUP, or STALLED if a task is still running
  return recFinishCleanup(keepBuffers);
}

// A start that failed part way: undo everything, remove the unfinished file, tell the app.
static void recRollBack(const char *msg, uint8_t ev) {
  bool writerRan = recLc.alive & RW_WRITER;
  bool clean = recStopCore(false, 20000);
  if (!writerRan) recFile.close();               // (the writer closes it when it ran)
  if (clean && recPath[0]) card().remove(recPath);
  sendLog(msg);
  if (!clean) sendLog("Video: still cleaning up after the failed start");
  sendEvent(EV_VIDEO, ev); beepKind(3);
}

static bool recSayLate = false;        // the app is told that it stopped once the file is complete
static bool recStopFully = false;      // the clip is updating or going to sleep: wait until the file is complete
// Called from videoLoop while a stop is STALLED: finishes the cleanup once the late task has exited.
static void recCheckStalled() {
  if (recLc.state != REC_STALLED || !vidEvents) return;
  EventBits_t b = xEventGroupGetBits(vidEvents);
  if (b & RW_AUDIO) recLc.workerExited(RW_AUDIO);
  if (b & RW_WRITER) recLc.workerExited(RW_WRITER);
  if (!recFinishCleanup(false)) return;
  sendLog("Video: the last recording has finished saving");
  if (!recSayLate) return;
  recSayLate = false;                            // now it is known how it went
  beepKind(recWriteError ? 3 : 6);
  sendEvent(EV_VIDEO, recWriteError ? 4 : 0);
}

void videoStartRecording(bool fromButton) {
  if (vidRec || otaActive) return;
  if (modelBusy) {                               // the clip restarts when it's in
    sendLog("Video: the speech model is being installed; try again in a minute");
    sendEvent(EV_VIDEO, 3); beepKind(3);
    return;
  }
  for (int i = 0; i < 250 && recLc.busy(); i++) { recCheckStalled(); if (recLc.busy()) delay(20); }   // (5 s: it's often nearly done)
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
  bool cam = vidEngineStart();
  if (!cam && fastFilesBusy()) {                 // files on their way hold the memory it needs: they wait (the phone asks again)
    fastFilesRelease();
    delay(400);
    cam = vidEngineStart();
    fastFilesResume();
  }
  if (!cam) { recRollBack("Camera failed to start for video", 3); return; }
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
  // The buffers are kept for the next file when rolling over, which waits for this one. Otherwise the last seconds are
  // written in the background: the clip answers to everything else meanwhile
  bool clean = recStopCore(vidRolling, vidRolling || recStopFully ? 20000 : 1500);
  vidRec = false;
  bool err = recWriteError || (!clean && (vidRolling || recStopFully));
  if (!recFreeGuess) cardFreeMb = (int32_t)((recFreeStart - recFileBytes) / 1048576ULL);
  else if (cardFreeMb >= 0) cardFreeMb -= (int32_t)(recFileBytes / 1048576UL);   // counted meanwhile (a little high)
  recFreeGuess = false;
  if (!clean) sendLog("Video: the recording finishes saving in the background");
  if (!clean && why && !recStopFully) recSayLate = true;
  if (why) {
    char msg[150];
    uint32_t secs = (millis() - recStartMs) / 1000;
    snprintf(msg, sizeof msg, "Video %s: %s, %lu s, %lu frames%s%s", why, recPath + 7, (unsigned long)secs,
             (unsigned long)recSlots, recDrops ? ", some frames skipped (slow card)" : "",
             recWriteError ? ". The card had a write error" : "");
    sendLog(msg);
    if (!recSayLate) { beepKind(err ? 3 : 6); sendEvent(EV_VIDEO, err ? 4 : 0); }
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
  recStopFully = true;
  videoStopRecording("stopped");
  for (int i = 0; i < 1000 && recLc.busy(); i++) { recCheckStalled(); if (recLc.busy()) delay(20); }   // (one stopped just before)
  recStopFully = false;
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
