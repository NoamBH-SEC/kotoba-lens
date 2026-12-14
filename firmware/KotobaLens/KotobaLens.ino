// =====================================================================
//  Kotoba Lens clip firmware v2 (phone mode)
//  Seeed XIAO ESP32S3 Sense -> Bluetooth Low Energy -> Android app
//
//  The clip takes photos, notices when the scene changes, records short
//  voice clips, and sends them to the phone. The phone does the AI and
//  the voice. Optional: amplifier + speaker, battery level divider.
//
//  Button (D0 to GND, or the BOOT button):
//    1 press    = "now" (describe / identify / reveal quiz answer)
//    2 presses  = repeat the last sentence
//    3 presses  = talk: records your voice until you press once (max 8 s)
//    hold 2 s   = pause / resume
//    hold 6 s   = pairing mode (forget the old phone, pair a new one)
//
//    4 presses  = start / stop recording video to the microSD card
//
//  Voice commands (switched on in the app): "Kotoba start recording" /
//  "Kotoba stop recording", "Kotoba privacy on" / "Kotoba privacy off" and
//  "Kotoba start capturing Japanese".
//  Recognised on the clip itself (Voice.ino).
//
//  Wi-Fi photo mode (optional): at home, photos go over your Wi-Fi in full
//  size; the phone switches it on and off. Bluetooth is still used for the rest.
//
//  Video (needs a microSD card): 960x540 at about 35 frames a second with sound,
//  saved as AVI files. The phone turns them into 720p MP4s. Over Wi-Fi the app
//  can watch live and download the recordings.
//
//  Hardware settings: config.h. Everything else: the phone app.
//  Libraries: NimBLE-Arduino (by h2zero), version 2.
// =====================================================================
#include <Arduino.h>
#include <NimBLEDevice.h>
#include <ESP_I2S.h>
#include "esp_core_dump.h"
#include "esp_partition.h"
#include <Update.h>
#include <Preferences.h>
#include <SPI.h>
#include <SD.h>
#include <SD_MMC.h>
#include <sys/time.h>
#include <WiFi.h>
#include <WebServer.h>
#include "esp_camera.h"
#include "img_converters.h"
#include "esp_sleep.h"
#include "driver/rtc_io.h"
#include "esp_ota_ops.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/semphr.h"
#include "freertos/stream_buffer.h"
#include "freertos/idf_additions.h"
#include "esp_http_server.h"

#include "config.h"
#include "protocol.h"
#include "helpers.h"
#include "avi.h"
#include "esp_mn_iface.h"
#include "esp_mn_models.h"
#include "esp_mn_speech_commands.h"
#include "model_path.h"

#ifndef FW_VERSION
#define FW_VERSION "2.0.0"   // the GitHub build replaces this with 2.0.<build number>
#endif

// ---------------------------------------------------------------------
//  Types (declared first so the Arduino IDE's automatic prototypes compile)
// ---------------------------------------------------------------------
enum ButtonEvent { BTN_NONE, BTN_SINGLE, BTN_DOUBLE, BTN_TRIPLE, BTN_QUAD, BTN_HOLD_SHORT, BTN_HOLD_LONG };
struct RxMsg { uint8_t *data; uint16_t len; };
enum WifiState { WS_OFF, WS_CONNECTING, WS_READY, WS_FAILED };
struct ClipConfig {
  uint16_t checkSec = 4;       // how often to look for a change
  uint16_t minGapSec = 20;     // never send auto photos closer than this
  uint16_t maxQuietSec = 180;  // send one at least this often
  uint8_t threshold = 14;      // 0-255 change sensitivity
  bool autoMode = true;        // send photos on change by itself
  bool camSleep = true;        // switch the camera off between checks
  float volume = 0.3f;         // clip speaker volume
  bool burst = false;          // take 3 photos and send the sharpest
  bool sdQueue = true;         // keep photos on the microSD card while the phone is away
  uint16_t awayMin = 30;       // ...for this many minutes, then sleep
  uint16_t restMin = 5;        // nothing changed for this long (the clip is lying somewhere): rest; 0 = never
  uint16_t restCheckMin = 10;  // while resting, look this often, and wake on a change
};

// ---------------------------------------------------------------------
//  State
// ---------------------------------------------------------------------
NimBLEServer *server = nullptr;
NimBLECharacteristic *txChar = nullptr, *rxChar = nullptr, *batChar = nullptr;
volatile bool connected = false, secured = false;
volatile uint16_t connHandle = 0xFFFF;
volatile uint16_t peerMtu = 23;
volatile int bondsAtConnect = 0;
uint32_t pairingUntil = 0;
uint32_t disconnectedAt = 0;
bool wasSecured = false;
QueueHandle_t rxQueue;

ClipConfig cfg;
bool paused = false;
uint8_t photoId = 0, micId = 0;
uint32_t lastCheckMs = 0, lastSentMs = 0;
uint32_t lastChangeMs = 0;     // the last time the scene changed
bool resting = false;          // nothing has changed for a while: looking only every restCheckMin minutes
bool haveSent = false;
const int THUMB_W = 80, THUMB_H = 60;          // VGA scaled down 8x
uint8_t prevThumb[THUMB_W * THUMB_H];
bool havePrevThumb = false;
bool camOn = false;

I2SClass mic, spk;
bool micOk = false, spkOk = false;
// Which optional parts are soldered. Set from the app (Settings > Clip hardware), kept in flash.
Preferences prefs;
bool speakerFitted = SPEAKER_FITTED, dividerFitted = BATTERY_DIVIDER_FITTED;
bool recording = false;
uint32_t recordStart = 0, recordMaxMs = 0;
uint8_t recordPurpose = 0;
const size_t MIC_MAX = 16000 * 12;             // 12 s of mu-law audio
uint8_t *micBuf = nullptr;
size_t micLen = 0;

uint8_t *spkBuf = nullptr;
uint32_t spkLen = 0, spkExpected = 0;
uint16_t spkRate = 16000;
uint8_t spkCodec = CODEC_MULAW;
uint32_t i2sRate = 16000;

uint8_t *otaBuf = nullptr;
uint32_t otaSize = 0, otaReceived = 0, otaLastAck = 0, otaLastNack = 0xFFFFFFFF;
uint8_t otaSha[32];
bool otaActive = false;

uint32_t batteryMv = 0;
uint8_t batteryPct = 0;
uint32_t lastBatteryMs = 0;
bool pendingVerify = false, markedValid = false;

// ---------------------------------------------------------------------
//  Small utilities
// ---------------------------------------------------------------------
bool sdMounted = false;
bool sdIsMmc = false;              // fast 1-bit SD_MMC mode (else SPI)
fs::FS &card() { return sdIsMmc ? (fs::FS &)SD_MMC : (fs::FS &)SD; }
uint8_t cardType() { return sdIsMmc ? SD_MMC.cardType() : SD.cardType(); }
uint64_t cardFreeBytes() {
  if (!sdMounted) return 0;
  return sdIsMmc ? SD_MMC.totalBytes() - SD_MMC.usedBytes() : SD.totalBytes() - SD.usedBytes();
}
uint32_t sdRetryAt = 0;
volatile bool sdMountRequest = false;   // the web server asks; only the main loop mounts the card
uint16_t sdQueued = 0;
const uint32_t SD_RETRY_MS = 3UL * 60 * 60 * 1000;   // look for a card every 3 hours (or when asked)

// Wi-Fi photo mode
WifiState wifiState = WS_OFF;
bool wifiWanted = false;
String wifiSsid, wifiPass;
uint32_t wifiStartedAt = 0;
char wifiToken[17] = "";
WebServer *web = nullptr;
uint8_t *readyBuf = nullptr;      // the photo waiting for the phone to fetch it
size_t readyLen = 0;
uint8_t readyId = 0;
uint32_t readyAt = 0;
String readySdPath;               // set if it came from the microSD card (deleted once the phone has it)
uint8_t wifiMisses = 0;           // photos the phone didn't fetch in time

bool wifiReady() { return wifiState == WS_READY && web != nullptr; }
// Photos go over Wi-Fi unless the phone missed three in a row (it can't reach the clip): then over
// Bluetooth again, while Wi-Fi stays up for video. The phone reaching /ping turns them back on.
bool wifiPhotos() { return wifiReady() && wifiMisses < 3; }
uint32_t wifiRetryAt = 0;              // while Wi-Fi is wanted but not connected: when to try again
uint16_t wifiTries = 0;
#define WIFI_RETRY_MS 10000

// Video (Video.ino)
extern volatile bool vidRun, vidRec;
extern volatile int vidStreamers;
void videoLoop();
void videoStartRecording(bool fromButton);
void videoStopRecording(const char *why);
void videoStopAll();
bool videoLatestPhoto(uint8_t **buf, size_t *len);
void videoServersStart();
void videoServersStop();
void videoStatusJson(char *out, size_t n);
void videoLoadPrefs();
void videoApplyConfig(const char *js);
void videoNewPageKey();

// Voice commands (Voice.ino)
extern volatile bool voiceRun;
void voiceLoop();
void voiceLoadPrefs();
void voiceApplyConfig(const char *js);
void voiceStatusJson(char *out, size_t n);
void voiceFeed(const int16_t *pcm, size_t samples);
void voiceStopAll();
volatile bool vidMicBusy = false;   // the video's sound task is reading the microphone (voice listens through it)

// Full speed while video or voice commands run, otherwise the power-saving speed in config.h
// Full speed while video or voice commands run, and the whole time Wi-Fi is on: changing the processor
// speed while Wi-Fi is connected made the clip drop off Wi-Fi (switching voice commands on did exactly that).
// So the speed only ever changes while Wi-Fi is off; with Wi-Fi on it stays at full speed.
extern int wifiStateNow();
void cpuUpdate() {
  bool wifiUp = wifiStateNow() != 0;
  int want = (vidRun || voiceRun || wifiUp) ? 240 : CPU_MHZ;
  if (getCpuFrequencyMhz() == (uint32_t)want) return;
  if (wifiUp && want < 240) return;            // never slow down under a live Wi-Fi connection
  setCpuFrequencyMhz(want);
}
const char *wifiStateText() {
  switch (wifiState) {
    case WS_CONNECTING: return "connecting";
    case WS_READY: return "ready";
    case WS_FAILED: return "failed";
    default: return wifiSsid.length() ? "off" : "no network saved";
  }
}

// The LED shares its pin with the microSD card's chip select, so it stays dark while a card is in use.
void led(bool on) { if (!sdMounted) digitalWrite(PIN_LED, on ? LOW : HIGH); }

bool pairingOpen() { return bondsAtConnect == 0 || (int32_t)(millis() - pairingUntil) < 0; }

uint16_t maxPayload() {
  uint16_t m = peerMtu;
  if (server && connHandle != 0xFFFF) {
    uint16_t p = server->getPeerMTU(connHandle);
    if (p > m) m = p;
  }
  if (m < 23) m = 23;
  uint16_t room = m - 3;
  return room > 500 ? 500 : room;
}

// Sends one notification, waiting briefly if Bluetooth buffers are full.
bool sendRaw(const uint8_t *d, size_t n) {
  if (!secured || !txChar) return false;
  for (int tries = 0; tries < 200; tries++) {
    if (!secured) return false;
    if (txChar->notify(d, n, connHandle)) return true;
    delay(3);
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
#define LOG_KEEP 30
static char logKeep[LOG_KEEP][120];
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
  uint8_t buf[300];
  size_t n = strlen(text);
  if (n > 290) n = 290;
  buf[0] = MSG_LOG;
  memcpy(buf + 1, text, n);
  sendRaw(buf, n + 1);
  Serial.println(text);
}

void sendStatus() {
  char js[700];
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
  uint8_t buf[710];
  size_t n = strlen(js);
  buf[0] = MSG_STATUS;
  memcpy(buf + 1, js, n);
  sendRaw(buf, n + 1);
}

void sendOtaAck(uint32_t offset, uint8_t state) {
  uint8_t m[6];
  m[0] = MSG_OTA_ACK; put32(m + 1, offset); m[5] = state;
  sendRaw(m, 6);
}

// ---------------------------------------------------------------------
//  Bluetooth: only your bonded phone can use the clip
// ---------------------------------------------------------------------
int lastBleReason = -1;       // why Bluetooth last dropped (reported when the phone is back)
uint16_t bleDrops = 0;
uint8_t lastWifiReason = 0;   // why Wi-Fi last dropped or failed (ESP-IDF reason code)
int camPid = 0;               // the photo camera's sensor, once it has started

class ServerCB : public NimBLEServerCallbacks {
 public:
  void onConnect(NimBLEServer *s, NimBLEConnInfo &info) {
    connected = true;
    secured = false;
    connHandle = info.getConnHandle();
    bondsAtConnect = NimBLEDevice::getNumBonds();
    NimBLEDevice::startSecurity(connHandle);   // ask the phone to encrypt (or pair)
  }
  void onDisconnect(NimBLEServer *s, NimBLEConnInfo &info, int reason) {
    lastBleReason = reason;
    bleDrops++;
    connected = false;
    secured = false;
    connHandle = 0xFFFF;
    disconnectedAt = millis();
    recording = false;
  }
  void onMTUChange(uint16_t m, NimBLEConnInfo &info) { peerMtu = m; }
  void onAuthenticationComplete(NimBLEConnInfo &info) {
    if (!info.isEncrypted()) {                  // pairing failed or refused
      server->disconnect(info.getConnHandle());
      return;
    }
    bool newBond = NimBLEDevice::getNumBonds() > bondsAtConnect;
    if (newBond && !pairingOpen()) {           // a stranger tried to pair: refuse
      NimBLEDevice::deleteBond(info.getIdAddress());
      server->disconnect(info.getConnHandle());
      return;
    }
    pairingUntil = 0;
    secured = true;
    server->updateConnParams(info.getConnHandle(), 24, 40, 0, 400);  // 30-50 ms, saves power
  }
};

void queueRx(const uint8_t *d, size_t n) {
  if (!secured || n == 0 || n > 520) return;
  RxMsg m;
  m.data = (uint8_t *)malloc(n);
  if (!m.data) return;
  memcpy(m.data, d, n);
  m.len = n;
  if (xQueueSend(rxQueue, &m, 0) != pdTRUE) free(m.data);
}

// Both callback styles are declared so this builds with older and newer NimBLE 2.x.
class RxCB : public NimBLECharacteristicCallbacks {
 public:
  void onWrite(NimBLECharacteristic *c, NimBLEConnInfo &info) {
    NimBLEAttValue v = c->getValue();
    queueRx(v.data(), v.size());
  }
  uint8_t onWrite(NimBLECharacteristic *c, NimBLEAttValue &v, NimBLEConnInfo &info) {
    queueRx(v.data(), v.size());
    return 0;
  }
};

void bleInit() {
  NimBLEDevice::init(DEVICE_NAME);
  NimBLEDevice::setMTU(517);
  NimBLEDevice::setSecurityAuth(true, false, true);         // bond, secure connections
  NimBLEDevice::setSecurityIOCap(BLE_HS_IO_NO_INPUT_OUTPUT);
  server = NimBLEDevice::createServer();
  server->setCallbacks(new ServerCB());
  server->advertiseOnDisconnect(true);

  NimBLEService *svc = server->createService(SERVICE_UUID);
  txChar = svc->createCharacteristic(TX_CHAR_UUID, NIMBLE_PROPERTY::NOTIFY);
  rxChar = svc->createCharacteristic(RX_CHAR_UUID, NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);
  rxChar->setCallbacks(new RxCB());
  svc->start();

  if (dividerFitted) {
    NimBLEService *bs = server->createService("180F");
    batChar = bs->createCharacteristic("2A19", NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
    uint8_t p = 0;
    batChar->setValue(&p, 1);
    bs->start();
  }
  NimBLEService *dis = server->createService("180A");
  NimBLECharacteristic *fw = dis->createCharacteristic("2A26", NIMBLE_PROPERTY::READ);
  fw->setValue((const uint8_t *)FW_VERSION, strlen(FW_VERSION));
  dis->start();

  NimBLEAdvertising *adv = NimBLEDevice::getAdvertising();
  adv->addServiceUUID(SERVICE_UUID);
  adv->setMinInterval(160);   // 100 ms
  adv->setMaxInterval(320);   // 200 ms: slower advertising saves power
  adv->start();
}

void openPairing() {
  NimBLEDevice::deleteAllBonds();
  pairingUntil = millis() + 120000;            // 2 minutes to pair a phone
  if (connected) server->disconnect(connHandle);
  Serial.println("Pairing mode: pair from the app within 2 minutes");
}

// ---------------------------------------------------------------------
//  Camera, switched off between checks to save power
// ---------------------------------------------------------------------
bool camHi = false;                  // started for full-size photos (Wi-Fi mode)
bool camVflip = CAMERA_UPSIDE_DOWN;  // flip top to bottom (app: Flip vertically), kept on the clip
bool camHmirror = CAMERA_UPSIDE_DOWN; // flip left to right (app: Flip horizontally), kept on the clip
void videoCameraChanged();           // Video.ino: restart video with new camera settings
framesize_t camMax = FRAMESIZE_VGA;  // the biggest size this camera gives

bool cameraStart() {
  if (vidRun) return false;          // the camera is busy with video
  bool wantHi = wifiPhotos();
  if (camOn && camHi == wantHi) return true;
  if (camOn) { esp_camera_deinit(); camOn = false; }
  camera_config_t c = {};
  c.ledc_channel = LEDC_CHANNEL_0;
  c.ledc_timer = LEDC_TIMER_0;
  c.pin_d0 = 15; c.pin_d1 = 17; c.pin_d2 = 18; c.pin_d3 = 16;   // XIAO ESP32S3 Sense
  c.pin_d4 = 14; c.pin_d5 = 12; c.pin_d6 = 11; c.pin_d7 = 48;
  c.pin_xclk = 10; c.pin_pclk = 13; c.pin_vsync = 38; c.pin_href = 47;
  c.pin_sccb_sda = 40; c.pin_sccb_scl = 39;
  c.pin_pwdn = -1; c.pin_reset = -1;
  c.xclk_freq_hz = 20000000;
  c.pixel_format = PIXFORMAT_JPEG;
  // In Wi-Fi mode the camera starts at up to 2048x1536 (it picks its own largest size if smaller),
  // checks for changes at 640x480 as usual, and switches up only for the photos it sends.
  c.frame_size = wantHi ? FRAMESIZE_QXGA : FRAMESIZE_VGA;
  c.jpeg_quality = wantHi ? 10 : 12;
  c.fb_count = 2;
  c.fb_location = CAMERA_FB_IN_PSRAM;
  c.grab_mode = CAMERA_GRAB_LATEST;
  esp_err_t camErr = esp_camera_init(&c);
  if (camErr != ESP_OK && wantHi) {             // full size didn't fit: try the normal size before giving up
    c.frame_size = FRAMESIZE_VGA; c.jpeg_quality = 12;
    camErr = esp_camera_init(&c);
    if (camErr == ESP_OK) wantHi = false;
  }
  if (camErr != ESP_OK) {
    static uint32_t told = 0;
    if (!told || millis() - told > 600000) {
      told = millis();
      char m[160];
      snprintf(m, sizeof m, "Camera didn't start (error 0x%x; memory %u KB, largest %u KB, PSRAM %u KB free%s)", camErr,
               (unsigned)(heap_caps_get_free_size(MALLOC_CAP_INTERNAL) / 1024),
               (unsigned)(heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL | MALLOC_CAP_DMA) / 1024),
               (unsigned)(heap_caps_get_free_size(MALLOC_CAP_SPIRAM) / 1024), voiceRun ? ", voice commands on" : "");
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

// ---------------------------------------------------------------------
//  microSD card: keeps photos while the phone is away, sends them later.
//  The card is optional. The clip looks for one when the phone connects,
//  every 3 hours, and when you press "Check microSD card now" in the app,
//  so a card can be added or removed at any time.
// ---------------------------------------------------------------------
void sdUnmount() {
  if (sdIsMmc) SD_MMC.end(); else SD.end();
  sdIsMmc = false;
  sdMounted = false;
  pinMode(PIN_LED, OUTPUT);
  digitalWrite(PIN_LED, HIGH);       // LED off
}

bool sdReady() {
  if (sdMounted) {
    if (cardType() != CARD_NONE) return true;
    if (vidRec) return false;        // a write error during a recording is handled there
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
    if (SD_MMC.begin("/sdcard", true, false, freq) && SD_MMC.cardType() != CARD_NONE) { ok = true; sdIsMmc = true; break; }
    SD_MMC.end();
  }
  if (!ok) {                         // some cards only work in SPI mode
    SPI.begin(PIN_SD_SCK, PIN_SD_MISO, PIN_SD_MOSI, PIN_SD_CS);
    ok = SD.begin(PIN_SD_CS, SPI, 20000000) && SD.cardType() != CARD_NONE;
    if (!ok) { SD.end(); ok = SD.begin(PIN_SD_CS, SPI, 10000000) && SD.cardType() != CARD_NONE; }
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
    Serial.printf("microSD card found (%s mode)\n", sdIsMmc ? "SD_MMC 1-bit" : "SPI");
    return true;
  }
  sdUnmount();
  return false;
}

void sdSave(camera_fb_t *fb) {
  if (!sdReady() || sdQueued >= 400) return;
  char path[48];
  snprintf(path, sizeof path, "/kotoba/%010lu_%08lu.jpg", (unsigned long)nowEpoch(), (unsigned long)millis());
  File f = card().open(path, FILE_WRITE);
  if (!f) { sdUnmount(); return; }
  size_t w = f.write(fb->buf, fb->len);
  f.close();
  if (w != fb->len) { card().remove(path); sdUnmount(); return; }
  sdQueued++;
  lastSentMs = millis();
  haveSent = true;
}

// Sends one waiting photo from the card (called from the loop while connected).
void sdSendOne() {
  static uint32_t lastTry = 0;
  if (!secured || paused || otaActive || recording || vidRec || millis() - lastTry < 300) return;   // paused: they wait
  lastTry = millis();
  if (!sdMounted && sdQueued == 0) return;
  if (wifiPhotos() && readyBuf) return;         // one at a time over Wi-Fi
  if (!sdReady()) return;
  File dir = card().open("/kotoba");
  if (!dir) { sdQueued = 0; return; }
  File f = dir.openNextFile();
  while (f && f.isDirectory()) { f.close(); f = dir.openNextFile(); }
  if (!f) { dir.close(); sdQueued = 0; return; }
  String name = String("/kotoba/") + f.name();
  size_t len = f.size();
  uint8_t *buf = (len > 0 && len < 400000) ? (uint8_t *)ps_malloc(len) : nullptr;
  bool ok = buf && f.read(buf, len) == len;
  f.close();
  dir.close();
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
  if (ok || len == 0 || len >= 400000) {
    card().remove(name);
    if (sdQueued) sdQueued--;
  }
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
  if (cfg.camSleep && !voiceRun) cameraStop();   // with voice commands on, a stopped camera may not get its memory back
}

void autoCheck() {
  // Without the phone, keep looking only if photos can wait on a microSD card.
  bool away = !secured;
  if (away && !(cfg.sdQueue && sdReady())) return;
  if (paused || !cfg.autoMode || otaActive || recording || vidRun) return;
  uint32_t every = resting ? cfg.restCheckMin * 60000UL : cfg.checkSec * 1000UL;
  if (millis() - lastCheckMs < every) return;
  lastCheckMs = millis();
  if (!lastChangeMs) lastChangeMs = millis();
  if (!cameraStart()) return;
  camera_fb_t *fb = esp_camera_fb_get();
  if (fb) {
    static uint8_t thumb[THUMB_W * THUMB_H];
    bool ok = makeThumb(fb, thumb);
    uint32_t diff = (ok && havePrevThumb) ? meanAbsDiff(thumb, prevThumb, sizeof(thumb)) : 255;
    uint32_t since = (millis() - lastSentMs) / 1000;
    bool changed = diff >= cfg.threshold;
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
    }
    if (fb) esp_camera_fb_return(fb);
  }
  if (cfg.camSleep && !voiceRun) cameraStop();   // with voice commands on, a stopped camera may not get its memory back
}


// ---------------------------------------------------------------------
//  Wi-Fi photo mode (optional). The phone switches it on when it's on your
//  home Wi-Fi. Photos are then fetched by the phone in full size over Wi-Fi,
//  which is much faster than Bluetooth. Only a phone that knows the random
//  password sent over the encrypted Bluetooth link can fetch them.
// ---------------------------------------------------------------------
uint32_t securedAt = 0;
const char *voiceCrashNote();

// One line about the clip's state: sent when the phone connects after a start, then every 15 minutes.
void clipInfo(const char *title) {
  char m[290];
  uint32_t up = millis() / 60000;
  const char *cam = camPid == OV3660_PID ? "OV3660" : camPid == OV5640_PID ? "OV5640" : camPid == OV2640_PID ? "OV2640" :
                    camPid ? "other" : "not started yet";
  const char *sd = !sdMounted ? "no card" : sdIsMmc ? "card (fast mode)" : "card (SPI mode)";
  esp_reset_reason_t why = esp_reset_reason();
  const char *started = why == ESP_RST_POWERON ? "power on" : why == ESP_RST_SW ? "restart/update" :
    why == ESP_RST_PANIC ? "crash" : why == ESP_RST_BROWNOUT ? "brownout" : why == ESP_RST_DEEPSLEEP ? "wake from sleep" :
    (why == ESP_RST_INT_WDT || why == ESP_RST_TASK_WDT || why == ESP_RST_WDT) ? "watchdog" : "other";
  snprintf(m, sizeof m, "%s: fw %s (started by %s), up %luh%02lum, memory %u KB (lowest %u) + PSRAM %u KB free, camera %s, %s, "
           "battery %s, %.0f C, Wi-Fi %s%s",
           title, FW_VERSION, started, (unsigned long)(up / 60), (unsigned long)(up % 60),
           (unsigned)(heap_caps_get_free_size(MALLOC_CAP_INTERNAL) / 1024),
           (unsigned)(heap_caps_get_minimum_free_size(MALLOC_CAP_INTERNAL) / 1024),
           (unsigned)(heap_caps_get_free_size(MALLOC_CAP_SPIRAM) / 1024), cam, sd,
           dividerFitted ? (String(batteryPct) + "%").c_str() : "not measured", temperatureRead(),
           wifiStateText(), wifiReady() ? (String(" ") + String((int)WiFi.RSSI()) + " dBm").c_str() : "");
  sendLogNow(m);
}

void tellResetReason() {
  esp_reset_reason_t why = esp_reset_reason();
  const char *w = why == ESP_RST_PANIC ? "a crash" : why == ESP_RST_INT_WDT ? "a freeze (interrupt watchdog)" :
                  why == ESP_RST_TASK_WDT ? "a freeze (task watchdog)" : why == ESP_RST_WDT ? "a freeze (watchdog)" :
                  why == ESP_RST_BROWNOUT ? "low battery voltage (brownout)" : nullptr;
  if (!w) return;
  char m[360];
  snprintf(m, sizeof m, "The clip restarted after %s", w);
#if CONFIG_ESP_COREDUMP_ENABLE_TO_FLASH
  esp_core_dump_summary_t *sum = (esp_core_dump_summary_t *)malloc(sizeof(esp_core_dump_summary_t));
  if (sum && esp_core_dump_get_summary(sum) == ESP_OK) {
    snprintf(m + strlen(m), sizeof m - strlen(m), " in task %s at 0x%08lx", sum->exc_task, (unsigned long)sum->exc_pc);
    // The chain of calls that led there (matched against firmware.elf from the release to find the function)
    char bt[200] = "";
    for (int i = 0; i < (int)sum->exc_bt_info.depth && i < 12; i++)
      snprintf(bt + strlen(bt), sizeof bt - strlen(bt), "%s%08lx", i ? " " : "", (unsigned long)sum->exc_bt_info.bt[i]);
    if (bt[0]) { char l[240]; snprintf(l, sizeof l, "Crash call chain%s: %s", sum->exc_bt_info.corrupted ? " (partly corrupted)" : "", bt); sendLogNow(l); }
  }
  free(sum);
  char reason[80];
  if (esp_core_dump_get_panic_reason(reason, sizeof reason) == ESP_OK)
    snprintf(m + strlen(m), sizeof m - strlen(m), ": %s", reason);
#else
  snprintf(m + strlen(m), sizeof m - strlen(m), " (no crash dump in this build)");
#endif
  const char *v = voiceCrashNote();
  if (v[0]) snprintf(m + strlen(m), sizeof m - strlen(m), ". %s", v);
  sendLogNow(m);
}

void wifiOff(WifiState to) {
  videoServersStop();
  if (web) { web->stop(); delete web; web = nullptr; }
  if (wifiState != WS_OFF || WiFi.getMode() != WIFI_OFF) {
    WiFi.disconnect(true);
    WiFi.mode(WIFI_OFF);
  }
  dropReady();
  wifiState = to;
  wifiToken[0] = 0;
  cpuUpdate();                                 // Wi-Fi is off now: back to the power-saving speed if nothing else needs more
  if (camHi) cameraStop();                     // the next photo starts the camera at the normal size
}

bool tokenOk() { return web && wifiToken[0] && web->arg("t") == wifiToken; }

void webPhoto() {
  if (!tokenOk()) { web->send(403, "text/plain", "no"); return; }
  if (!readyBuf || web->arg("id").toInt() != readyId) { web->send(404, "text/plain", "gone"); return; }
  web->setContentLength(readyLen);
  web->send(200, "image/jpeg", "");
  web->sendContent((const char *)readyBuf, readyLen);
}

void webPing() {
  if (!tokenOk()) { web->send(403, "text/plain", "no"); return; }
  wifiMisses = 0;                               // the phone can reach the clip: photos over Wi-Fi again
  web->send(200, "text/plain", "ok");
}

const char *wifiReasonText(uint8_t r) {
  switch (r) {
    case 2: case 15: case 204: case 205: return "wrong password?";
    case 8: return "left the network";
    case 200: case 4: return "signal lost";
    case 201: return "network not found";
    case 202: return "authentication failed";
    case 203: return "association failed";
    case 0: return "no reason given";
    default: return "see ESP-IDF Wi-Fi reason codes";
  }
}

int wifiStateNow() { return (int)wifiState; }

void wifiOn() {
  if (wifiSsid.length() == 0) { wifiState = WS_OFF; sendStatus(); return; }
  if (wifiState == WS_CONNECTING || wifiState == WS_READY) return;
  if (getCpuFrequencyMhz() != 240) setCpuFrequencyMhz(240);   // before Wi-Fi starts (see cpuUpdate)
  WiFi.mode(WIFI_STA);
  WiFi.setHostname("kotoba-lens");
  WiFi.setSleep(true);                         // modem sleep: needed to share the radio with Bluetooth
  WiFi.setAutoReconnect(false);                // the clip does its own retrying, every 10 s
  WiFi.begin(wifiSsid.c_str(), wifiPass.c_str());
  wifiStartedAt = millis();
  wifiMisses = 0;
  wifiState = WS_CONNECTING;
  sendStatus();
}

void wifiStep() {
  if (wifiState == WS_OFF) return;
  if (!secured || !wifiWanted) { wifiOff(WS_OFF); return; }   // only while the phone is connected
  if (wifiState == WS_FAILED) {                // wanted but not connected: try again every 10 s
    if ((int32_t)(millis() - wifiRetryAt) >= 0) { wifiState = WS_OFF; wifiOn(); }
    return;
  }
  if (wifiState == WS_CONNECTING) {
    if (WiFi.status() == WL_CONNECTED) {
      snprintf(wifiToken, sizeof wifiToken, "%08lx%08lx", (unsigned long)esp_random(), (unsigned long)esp_random());
      web = new WebServer(80);
      web->on("/photo", webPhoto);
      web->on("/ping", webPing);
      web->begin();
      wifiState = WS_READY;
      wifiTries = 0;
      videoServersStart();
      if (camOn) cameraStop();                 // restart the camera ready for full-size photos
      {
        char m[150];
        snprintf(m, sizeof m, "Wi-Fi: joined \"%s\" as %s, signal %d dBm, channel %d, after %lu s",
                 wifiSsid.c_str(), WiFi.localIP().toString().c_str(), (int)WiFi.RSSI(), (int)WiFi.channel(),
                 (unsigned long)((millis() - wifiStartedAt) / 1000));
        sendLog(m);
      }
      sendStatus();
    } else if (millis() - wifiStartedAt > 15000) {
      wifiOff(WS_FAILED);
      wifiRetryAt = millis() + WIFI_RETRY_MS;
      if (wifiTries++ % 6 == 0) {              // say so the first time, then once a minute
        char m[120];
        snprintf(m, sizeof m, "Wi-Fi: couldn't join \"%s\" (%s, reason %u); trying again every 10 s", wifiSsid.c_str(),
                 WiFi.status() == WL_NO_SSID_AVAIL ? "network not found: on? 2.4 GHz?" : wifiReasonText(lastWifiReason),
                 lastWifiReason);
        sendLog(m);
      }
      sendStatus();
    }
    return;
  }
  // Ready
  if (WiFi.status() != WL_CONNECTED) {
    wifiOff(WS_FAILED);
    wifiRetryAt = millis() + 1000;             // straight back on, then every 10 s
    {
      char m[120];
      snprintf(m, sizeof m, "Wi-Fi: connection lost (%s, reason %u); rejoining", wifiReasonText(lastWifiReason), lastWifiReason);
      sendLog(m);
    }
    sendStatus();
    return;
  }
  web->handleClient();
  if (readyBuf && millis() - readyAt > 20000) {   // the phone never fetched it
    dropReady();                                  // (a photo from the card stays on the card)
    if (++wifiMisses == 3)
      sendLog("The phone can't reach the clip over Wi-Fi: photos go over Bluetooth; Wi-Fi stays on for video");
  }
}

// The phone has saved the photo: free it, and delete it from the card if it came from there.
void photoDone(uint8_t id) {
  if (!readyBuf || id != readyId) return;
  if (readySdPath.length() && sdMounted) {
    card().remove(readySdPath);
    if (sdQueued) sdQueued--;
  }
  wifiMisses = 0;
  dropReady();
}

// "Check microSD card now" in the app.
void sdCheckNow() {
  sdRetryAt = millis();
  if (sdMounted && !vidRec && cardType() == CARD_NONE) sdUnmount();
  bool ok = sdReady();
  char msg[80];
  if (ok) snprintf(msg, sizeof msg, "microSD card found, %u photos waiting", (unsigned)sdQueued);
  else snprintf(msg, sizeof msg, "No microSD card found (next automatic check in 3 hours)");
  sendLog(msg);
  sendStatus();
}

// ---------------------------------------------------------------------
//  Microphone (built into the camera board): record, then send
// ---------------------------------------------------------------------
bool micBegin() {
  if (!MIC_ENABLED) return false;
  mic.setPinsPdmRx(PIN_MIC_CLK, PIN_MIC_DATA);
  return mic.begin(I2S_MODE_PDM_RX, 16000, I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_MONO);
}

// The microphone is shared by talking, video sound and voice commands: on while anyone needs it.
static int micUsers = 0;
bool micAcquire() {
  if (micUsers == 0 && !micBegin()) return false;
  micUsers++;
  return true;
}
void micRelease() {
  if (micUsers > 0 && --micUsers == 0) mic.end();
}

void startRecording(uint16_t maxMs, uint8_t purpose) {
  if (!micOk || !micBuf || recording) return;
  if (vidRec) { sendLog("The microphone is recording video sound: stop the video to talk"); beepKind(3); return; }
  if (!micAcquire()) { sendLog("Microphone failed to start"); return; }
  int16_t junk[400];                           // the first ~25 ms are noise
  mic.readBytes((char *)junk, sizeof(junk));
  micLen = 0;
  recordStart = millis();
  recordMaxMs = maxMs < 500 ? 500 : (maxMs > 12000 ? 12000 : maxMs);
  recordPurpose = purpose;
  recording = true;
  led(true);
}

void stopRecording() {
  if (!recording) return;
  recording = false;
  led(false);
  micRelease();                                // the microphone is off unless someone needs it
  sendEvent(EV_TALK_END, recordPurpose);
  uint8_t extra[4];
  put16(extra, 16000); extra[2] = CODEC_MULAW; extra[3] = recordPurpose;
  micId++;
  sendBlob(MSG_MIC_BEGIN, MSG_MIC_CHUNK, MSG_MIC_END, micId, micBuf, micLen, extra, 4);
}

void recordStep() {
  static int16_t buf[512];
  size_t got = mic.readBytes((char *)buf, sizeof(buf)) / 2;
  for (size_t i = 0; i < got && micLen < MIC_MAX; i++) micBuf[micLen++] = muLawEncode(buf[i]);
  if (micLen >= MIC_MAX || millis() - recordStart >= recordMaxMs) stopRecording();
}

// ---------------------------------------------------------------------
//  Optional speaker: plays audio the phone sends, and beeps
// ---------------------------------------------------------------------
void setSpkRate(uint32_t rate) {
  if (rate == i2sRate) return;
  spk.configureTX(rate, I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_STEREO);
  i2sRate = rate;
}

void playBuffer() {
  if (!spkOk || !spkBuf || spkLen == 0) return;
  setSpkRate(spkRate);
  const int vol = (int)(cfg.volume * 256);
  int16_t out[512];
  size_t samples = spkCodec == CODEC_MULAW ? spkLen : spkLen / 2;
  size_t i = 0;
  while (i < samples) {
    size_t n = 0;
    while (n < 512 && i < samples) {
      int32_t s = spkCodec == CODEC_MULAW ? muLawDecode(spkBuf[i]) : (int16_t)get16(spkBuf + 2 * i);
      int16_t v = (int16_t)((s * vol) >> 8);
      out[n++] = v; out[n++] = v;
      i++;
    }
    spk.write((const uint8_t *)out, n * 2);
  }
  memset(out, 0, sizeof(out));
  for (int k = 0; k < 4; k++) spk.write((const uint8_t *)out, sizeof(out));
}

void beep(int hz, int ms) {
  if (!spkOk) return;
  setSpkRate(16000);
  const int vol = (int)(cfg.volume * 6000);
  int16_t out[320];
  int total = 16 * ms, done = 0;
  while (done < total) {
    int n = 0;
    while (n < 320 && done < total) {
      float env = done < 160 ? done / 160.0f : (total - done < 160 ? (total - done) / 160.0f : 1.0f);
      int16_t v = (int16_t)(sinf(2 * PI * hz * done / 16000.0f) * vol * env);
      out[n++] = v; out[n++] = v; done++;
    }
    spk.write((const uint8_t *)out, n * 2);
  }
}

void beepKind(uint8_t kind) {
  switch (kind) {
    case 1: beep(660, 90); delay(50); beep(880, 120); break;    // ready / resumed
    case 2: beep(880, 90); delay(50); beep(440, 150); break;    // paused
    case 3: beep(330, 250); break;                              // error
    case 4: beep(990, 80); break;                               // your turn (quiz)
    case 5: beep(660, 70); delay(40); beep(990, 70); delay(40); beep(990, 70); break;   // video started
    case 6: beep(990, 70); delay(40); beep(660, 70); delay(40); beep(440, 120); break;  // video stopped
    default: beep(880, 60); break;
  }
}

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
  if (otaReceived - otaLastAck >= 16384 || otaReceived == otaSize) {
    sendOtaAck(otaReceived, OTA_RECEIVING);
    otaLastAck = otaReceived;
  }
}

// ---------------------------------------------------------------------
//  Battery (needs the two-resistor divider)
// ---------------------------------------------------------------------
void readBattery() {
  if (!dividerFitted) return;
  uint32_t s = 0;
  for (int i = 0; i < 16; i++) s += analogReadMilliVolts(PIN_BATTERY);
  batteryMv = (s / 16) * 2;                    // the divider halves the voltage
  batteryPct = batteryPercent(batteryMv);
  if (batChar) {
    uint8_t p = batteryPct;
    batChar->setValue(&p, 1);
    if (secured) batChar->notify();
  }
}

// ---------------------------------------------------------------------
//  Deep sleep: when no phone is connected for a while. Button wakes it.
// ---------------------------------------------------------------------
void goToSleep() {
  videoStopAll();
  sendEvent(EV_SLEEPING, 0);
  delay(150);
  wifiOff(WS_OFF);
  cameraStop();
  if (sdMounted) sdUnmount();
  led(false);
  rtc_gpio_pullup_en((gpio_num_t)PIN_BUTTON);
  rtc_gpio_pulldown_dis((gpio_num_t)PIN_BUTTON);
  rtc_gpio_pullup_en(GPIO_NUM_0);
  rtc_gpio_pulldown_dis(GPIO_NUM_0);
  esp_sleep_enable_ext1_wakeup((1ULL << PIN_BUTTON) | (1ULL << 0), ESP_EXT1_WAKEUP_ANY_LOW);
  Serial.println("Deep sleep. Press the button to wake.");
  delay(50);
  esp_deep_sleep_start();
}

// ---------------------------------------------------------------------
//  Commands from the phone
// ---------------------------------------------------------------------
// Returns true if a hardware setting changed (the clip then restarts to use it).
bool applyConfig(const uint8_t *d, size_t n) {
  char js[400];
  if (n >= sizeof(js)) n = sizeof(js) - 1;
  memcpy(js, d, n);
  js[n] = 0;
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

// ---------------------------------------------------------------------
//  Button: 1, 2 or 3 presses, hold 2 s, hold 6 s
// ---------------------------------------------------------------------
ButtonEvent readButton() {
  static bool down = false, longSent = false;
  static uint32_t downAt = 0, lastUp = 0;
  static int clicks = 0;
  bool pressed = digitalRead(PIN_BUTTON) == LOW || digitalRead(0) == LOW;
  uint32_t now = millis();
  if (pressed && !down) { down = true; downAt = now; longSent = false; }
  if (pressed && down && !longSent && now - downAt > 6000) { longSent = true; clicks = 0; return BTN_HOLD_LONG; }
  if (!pressed && down) {
    down = false;
    uint32_t held = now - downAt;
    if (longSent) return BTN_NONE;
    if (held > 2000) { clicks = 0; return BTN_HOLD_SHORT; }
    if (held > 30) {
      if (recording) { clicks = 0; return BTN_SINGLE; }   // stop talking right away
      clicks++;
      lastUp = now;
    }
  }
  if (!down && clicks > 0 && now - lastUp > 450) {
    int c = clicks;
    clicks = 0;
    return c >= 4 ? BTN_QUAD : (c == 3 ? BTN_TRIPLE : (c == 2 ? BTN_DOUBLE : BTN_SINGLE));
  }
  return BTN_NONE;
}

// Pause or resume taking photos from the clip itself (button hold, voice). Video isn't affected.
// The app hears about it (EV_PAUSE), so its screens, the watch and the location privacy pause follow.
void setPausedFromClip(bool p) {
  if (paused == p) { beepKind(p ? 2 : 1); sendEvent(EV_PAUSE, p ? 1 : 0); return; }   // already so: just confirm
  paused = p;
  prefs.putBool("paused", paused);
  if (paused) cameraStop();
  sendEvent(EV_PAUSE, paused ? 1 : 0);
  beepKind(paused ? 2 : 1);
  if (secured) sendStatus();
}

void handleButton(ButtonEvent e) {
  if (e == BTN_NONE) return;
  if (e == BTN_HOLD_LONG) { openPairing(); return; }
  if (e == BTN_QUAD) {                         // video works without the phone too
    if (vidRec) videoStopRecording("stopped with the button"); else videoStartRecording(true);
    return;
  }
  if (!secured) { beepKind(3); return; }
  switch (e) {
    case BTN_SINGLE:
      if (recording) { stopRecording(); break; }
      sendEvent(EV_PRESS_1, 0);
      captureNow(REASON_BUTTON);
      lastChangeMs = millis();                 // you're wearing it: stop resting
      if (resting) { resting = false; sendStatus(); }
      break;
    case BTN_DOUBLE: sendEvent(EV_PRESS_2, 0); break;
    case BTN_TRIPLE:
      if (micOk && !vidRec) { sendEvent(EV_TALK_START, 1); startRecording(8000, 1); }
      else beepKind(3);
      break;
    case BTN_HOLD_SHORT:
      setPausedFromClip(!paused);
      break;
    default: break;
  }
}

// ---------------------------------------------------------------------
//  Setup and main loop
// ---------------------------------------------------------------------
void setup() {
  Serial.begin(115200);
  setCpuFrequencyMhz(CPU_MHZ);
  pinMode(PIN_BUTTON, INPUT_PULLUP);
  pinMode(0, INPUT_PULLUP);
  pinMode(PIN_LED, OUTPUT);
  led(false);
  prefs.begin("kotoba", false);
  speakerFitted = prefs.getBool("spk", SPEAKER_FITTED);
  dividerFitted = prefs.getBool("div", BATTERY_DIVIDER_FITTED);
  cfg.burst = prefs.getBool("burst", cfg.burst);
  cfg.sdQueue = prefs.getBool("sdq", cfg.sdQueue);
  cfg.awayMin = prefs.getUShort("away", cfg.awayMin);
  paused = prefs.getBool("paused", false);
  wifiSsid = prefs.getString("wssid", "");
  wifiPass = prefs.getString("wpass", "");
  bool f = prefs.getBool("flip", CAMERA_UPSIDE_DOWN);   // from 2.0.50, before the two switches
  camVflip = prefs.getBool("vflip", f); camHmirror = prefs.getBool("hmirror", f);
  videoLoadPrefs();
  voiceLoadPrefs();
  WiFi.mode(WIFI_OFF);                         // Wi-Fi stays off unless the phone asks for it
  WiFi.onEvent([](WiFiEvent_t, WiFiEventInfo_t info) { lastWifiReason = info.wifi_sta_disconnected.reason; },
               ARDUINO_EVENT_WIFI_STA_DISCONNECTED);
  if (dividerFitted) {
    analogReadResolution(12);
    analogSetPinAttenuation(PIN_BATTERY, ADC_11db);
  }
  rxQueue = xQueueCreate(96, sizeof(RxMsg));

  if (!psramFound()) Serial.println("No PSRAM: set Tools > PSRAM to OPI PSRAM");
  // Start the microphone first so it gets the I2S unit that supports it,
  // then the speaker, then switch the microphone off until it's needed.
  micOk = micBegin();
  if (speakerFitted) {
    spk.setPins(PIN_I2S_BCLK, PIN_I2S_LRC, PIN_I2S_DOUT);
    spkOk = spk.begin(I2S_MODE_STD, 16000, I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_STEREO);
  }
  if (micOk) mic.end();
  micBuf = (uint8_t *)ps_malloc(MIC_MAX);

  esp_ota_img_states_t st;
  if (esp_ota_get_state_partition(esp_ota_get_running_partition(), &st) == ESP_OK &&
      st == ESP_OTA_IMG_PENDING_VERIFY) pendingVerify = true;

  if (!cameraStart()) Serial.println("Camera failed: check the camera board is clicked on");
  cameraStop();
  bleInit();
  readBattery();
  disconnectedAt = millis();
  beepKind(1);
  Serial.printf("Kotoba Lens %s ready. Mic %s, speaker %s, %d phone(s) paired.\n", FW_VERSION,
                micOk ? "on" : "off", spkOk ? "on" : "off", NimBLEDevice::getNumBonds());
}

void loop() {
  processRx();
  handleButton(readButton());
  if (recording) recordStep();

  if (secured && !wasSecured) {               // phone just connected securely
    if (cfg.sdQueue) { sdRetryAt = millis(); sdReady(); }   // look for photos waiting on a card
    securedAt = millis();
    readBattery();
    sendStatus();
  }
  wasSecured = secured;
  // Why the clip last restarted (if it crashed or froze), a few seconds after the phone connects, once
  // the app is surely listening (a message sent the moment it connects can be lost).
  static bool toldReset = false;
  static uint32_t lastHealth = 0, lowMemTold = 0;
  static bool toldConnect = false;
  if (!secured) toldConnect = false;
  if (secured && !toldConnect && millis() - securedAt > 4000) {
    toldConnect = true;
    sendKeptLogs();
    if (!toldReset) { toldReset = true; tellResetReason(); clipInfo("Clip info"); }
    if (lastBleReason >= 0) {
      char m[120];
      snprintf(m, sizeof m, "Bluetooth: last dropped with reason 0x%x%s (%u drops since start)", lastBleReason,
               lastBleReason == 0x208 ? " (connection timed out: out of range?)" : lastBleReason == 0x213 ?
               " (the phone ended it)" : lastBleReason == 0x216 ? " (the clip ended it)" : "", bleDrops);
      sendLogNow(m);
      lastBleReason = -1;
    }
    lastHealth = millis();
  }
  if (secured && toldConnect && millis() - lastHealth > 15UL * 60000) { lastHealth = millis(); clipInfo("Health"); }
  if (millis() - lowMemTold > 300000 && heap_caps_get_free_size(MALLOC_CAP_INTERNAL) < 25000) {
    lowMemTold = millis();
    char m[100];
    snprintf(m, sizeof m, "Warning: internal memory low (%u KB free, largest block %u KB)",
             (unsigned)(heap_caps_get_free_size(MALLOC_CAP_INTERNAL) / 1024),
             (unsigned)(heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL) / 1024));
    sendLog(m);
  }

  if (sdMountRequest) { sdRetryAt = millis(); sdReady(); sdMountRequest = false; }   // asked by the video list
  wifiStep();
  if (!secured && wifiState != WS_OFF) { wifiOff(WS_OFF); wifiWanted = false; }
  videoLoop();
  voiceLoop();
  autoCheck();
  sdSendOne();

  if (millis() - lastBatteryMs > 60000) {
    lastBatteryMs = millis();
    readBattery();
    if (secured) sendStatus();
  }

  if ((int32_t)(millis() - pairingUntil) < 0) led((millis() / 250) % 2);   // blink while pairing
  else if (!recording) led(false);

  // A new firmware is kept only once your phone has connected to it.
  if (pendingVerify && !markedValid) {
    if (secured && millis() > CONFIRM_AFTER_MS) {   // a firmware that crashes within 3 minutes is rolled back
      esp_ota_mark_app_valid_cancel_rollback();
      markedValid = true;
      sendLog("New firmware confirmed");
    } else if (millis() > 10UL * 60 * 1000) {
      esp_ota_mark_app_invalid_rollback_and_reboot();
    }
  }

  // Sleep when no phone has been around for a while (longer while photos are being kept on a card).
  uint32_t awakeMin = (cfg.sdQueue && sdMounted && cfg.awayMin > SLEEP_AFTER_DISCONNECT_MIN)
                      ? cfg.awayMin : SLEEP_AFTER_DISCONNECT_MIN;
  if (!connected && !otaActive && !vidRun && !voiceRun && (int32_t)(millis() - pairingUntil) >= 0 &&
      millis() - disconnectedAt > awakeMin * 60000UL)
    goToSleep();

  if (!recording) delay(wifiReady() ? 2 : 10);
}
