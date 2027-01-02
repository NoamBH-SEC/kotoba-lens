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
//  "Hi ESP" (switched on in the app): the wake word is recognised on the clip
//  (Voice.ino); what you say after it is recorded and the phone understands it.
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
//
//  Files: this one has the shared types and state, setup() and loop(). The rest, one job each:
//  Messages (to the phone), Ble, Commands (from the phone), Button, Camera, Capture, Card (microSD),
//  Wifi, Audio (mic and speaker), Ota, Power (battery, sleep), Diagnostics (log reports),
//  Video, Voice. The Arduino tools join them into one file, this one first, then by name.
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
#include "status_json.h"
#include "avi.h"
#include "config_parse.h"
#include "rec_lifecycle.h"
#include "mic_owners.h"
#include "speech_end.h"
#include "mic_level.h"
#include "talk_recorder.h"
#include "voice_life.h"
#include "card_path.h"
#include "clip_stream.h"
#include "cam_timing.h"
struct FastConn;             // VideoFiles.ino (named here because the Arduino tools list its functions first)
#include "ota_guard.h"
#include "esp_wn_iface.h"
#include "esp_wn_models.h"
#include "esp_vadn_iface.h"
#include "esp_vadn_models.h"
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
volatile uint32_t connectedAt = 0;
// This connection's phone has sent something, so the app has finished setting up its side. Encryption is ready a
// second or two earlier, and until then the phone throws away what the clip sends without saying so.
volatile bool phoneHeard = false;
volatile bool bleDisconnectPending = false;   // set by the Bluetooth callback, handled by loop()
uint32_t pairingUntil = 0;
bool owned = false;               // a phone has paired (kept in settings)
volatile uint32_t disconnectedAt = 0;
bool wasSecured = false;
QueueHandle_t rxQueue;
std::atomic<uint32_t> rxLost{0};  // messages from the phone thrown away because the queue was full (said in loop())

ClipConfig cfg;
bool paused = false;
uint8_t pauseAway = 0;         // a pause or resume made on the clip while the phone was away, for the app when it's
                               // back: 0 none, 1 paused, 2 resumed, 3 resumed and capturing in Japanese mode (from 2.0.100
                               // firmware; no longer set since "Hi ESP")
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

uint8_t *spkBuf = nullptr;
uint32_t spkLen = 0, spkExpected = 0;
uint16_t spkRate = 16000;
uint8_t spkCodec = CODEC_MULAW;
uint32_t i2sRate = 16000;

uint8_t *otaBuf = nullptr;
uint32_t otaSize = 0, otaReceived = 0, otaLastAck = 0, otaLastNack = 0xFFFFFFFF;
uint32_t otaLastRxAt = 0;                    // when the update last received anything (see ota_guard.h)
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
// The web server's requests that have a file or folder of the card open. The card is only let go of when there are
// none (sdUnmount): closing it under an open file crashes the clip. The fast file server counts its own.
std::atomic<int> webCardUsers{0};
volatile uint32_t webAskedAt = 0;       // the last time the phone asked the web server for something (with the right key)

// Restarted with only Wi-Fi on, to send files (WifiOnly.ino)
bool wifiOnly = false;
volatile bool wifiOnlyDone = false;      // the phone says it has everything
void wifiOnlyAsk();
bool wifiOnlyAsked();
void wifiOnlyRun();
void wifiOnlySay(const char *text);
void wifiOnlyTell();

std::atomic<bool> cardLetGo{false};
struct CardUse {
  bool ok;                         // false: there is no card, or it is about to be let go of
  CardUse() { webCardUsers++; ok = sdMounted && !cardLetGo; }
  ~CardUse() { webCardUsers--; }
};
uint32_t sdRetryAt = 0;
volatile bool sdMountRequest = false;   // the web server asks; only the main loop mounts the card
// The web server found that the card doesn't answer any more: 1 asks the main loop to let go of it, 2 while it does.
// The web server only goes on once this is 0 again, so the card never disappears under a file it is reading.
std::atomic<uint8_t> sdGone{0};
uint16_t sdQueued = 0;
// A photo from the card goes only once the phone listens: a message sent the moment it connects is lost. The app says
// right after that whether to pause (CMD_PAUSE), which also decides if photos may go at all.
bool phoneListens = false;
bool phoneAcks = false;            // the app confirms photos sent over Bluetooth too (from 2.0.164 on, setting "ack")
String sentSdPath;                 // sent over Bluetooth, and kept on the card until the phone says it has it
uint8_t sentSdId = 0, sentSdTries = 0;
uint32_t sentSdAt = 0;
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
void videoStatus(StatusInfo &i);
void videoLoadPrefs();
void videoApplyConfig(const CfgDoc &doc);
void videoNewPageKey();

// Voice commands (Voice.ino)
bool voiceOn();              // switched on and loaded (listening, or paused while the phone is away)
bool voiceWorking();         // the same, but not while paused: needs full speed
bool voiceListening();       // the voice task is reading the microphone
const char *voiceWordName();
void voiceLoop();
void voiceLoadPrefs();
void voiceApplyConfig(const CfgDoc &doc);
void voiceStatus(StatusInfo &i);
void voiceFeed(const int16_t *pcm, size_t samples);
void voiceStopAll();
bool voiceWakePending();
bool voiceUsingModel();
volatile bool vidMicBusy = false;   // the video's sound task is reading the microphone (voice listens through it)

// A voice recording (Audio.ino)
bool talking();
bool talkFromLoop();
void talkInit();
void startRecording(uint16_t maxMs, uint8_t purpose, bool untilQuiet = false);

// Speech on the clip's speaker (Audio.ino)
void speechStep();
void speechStop();

// Full speed while video or voice commands run, and the whole time Wi-Fi is on: changing the processor
// speed while Wi-Fi is connected made the clip drop off Wi-Fi (switching voice commands on did exactly that).
// So the speed only ever changes while Wi-Fi is off; with Wi-Fi on it stays at full speed.
extern int wifiStateNow();
void cpuUpdate() {
  bool wifiUp = wifiStateNow() != 0;
  int want = (vidRun || voiceWorking() || wifiUp) ? 240 : CPU_MHZ;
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

// A new phone may pair with a clip that has never had one, or for 2 minutes after the button is held.
bool pairingOpen() { return (!owned && bondsAtConnect == 0) || limitActive(millis(), pairingUntil); }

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


// The main loop does nearly everything the clip answers to: if it ever hangs, the clip would look dead until its
// battery ran out. A timer watches it, and restarts the clip (with a crash report for the app's log) after 5 minutes
// without a turn. That is far longer than its slowest jobs take; sending over Bluetooth counts as being alive.
#define LOOP_STUCK_MS (5UL * 60 * 1000)
volatile uint32_t loopAliveAt = 0;
static void loopWatch(void *) {
  uint32_t at = loopAliveAt;
  if (millis() - at > LOOP_STUCK_MS) esp_system_abort("the main loop was stuck for 5 minutes");
}
static void loopWatchStart() {
  loopAliveAt = millis();
  esp_timer_create_args_t a = {};
  a.callback = loopWatch; a.name = "loopwatch";
  esp_timer_handle_t t;
  if (esp_timer_create(&a, &t) == ESP_OK) esp_timer_start_periodic(t, 10000000);
}

// A new firmware that restarts before it is confirmed is rolled back. A restart or sleep the phone asked for isn't a
// fault, and the phone being connected shows that this firmware can be updated again: keep it.
void confirmFirmware() {
  if (!pendingVerify || markedValid || !secured) return;
  esp_ota_mark_app_valid_cancel_rollback();
  markedValid = true;
  sendLog("New firmware confirmed");
}

// Restarts on purpose: a video is finished first, or it would lose its index.
void restartClip() {
  videoStopAll();
  confirmFirmware();
  delay(500);
  ESP.restart();
}

// Shared with the parts in the other .ino files (they come after this one when the sketch is joined)
bool recFileBusy();                 // Video.ino
bool cardCounting();                // Video.ino
void cardFreeRefresh();             // Video.ino
void sendLogNow(const char *text);   // Messages.ino (declared by hand: the tools skip functions declared before use)
int lastBleReason = -1;       // why Bluetooth last dropped (reported when the phone is back)
uint16_t bleDrops = 0;
uint8_t lastWifiReason = 0;   // why Wi-Fi last dropped or failed (ESP-IDF reason code)
int camPid = 0;               // the photo camera's sensor, once it has started
bool camHi = false;                  // started for full-size photos (Wi-Fi mode)
bool camVflip = CAMERA_UPSIDE_DOWN;  // flip top to bottom (app: Flip vertically), kept on the clip
bool camHmirror = CAMERA_UPSIDE_DOWN; // flip left to right (app: Flip horizontally), kept on the clip
void videoCameraChanged();           // Video.ino: restart video with new camera settings
framesize_t camMax = FRAMESIZE_VGA;  // the biggest size this camera gives
uint32_t securedAt = 0;
const char *voiceCrashNote();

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
  pauseAway = prefs.getUChar("pawy", 0);
  // When to look and when to rest: kept, so they also apply after a restart without the phone (waking from
  // deep sleep, an update), not just once the phone has sent them again.
  cfg.checkSec = prefs.getUShort("chk", cfg.checkSec);
  cfg.minGapSec = prefs.getUShort("gap", cfg.minGapSec);
  cfg.maxQuietSec = prefs.getUShort("quiet", cfg.maxQuietSec);
  cfg.threshold = prefs.getUChar("thr", cfg.threshold);
  cfg.autoMode = prefs.getBool("auto", cfg.autoMode);
  cfg.restMin = prefs.getUShort("rest", cfg.restMin);
  cfg.restCheckMin = prefs.getUShort("restchk", cfg.restCheckMin);
  if (cfg.checkSec < 1) cfg.checkSec = 1;
  if (cfg.restCheckMin < 1) cfg.restCheckMin = 1;
  wifiSsid = prefs.getString("wssid", "");
  wifiPass = prefs.getString("wpass", "");
  bool f = prefs.getBool("flip", CAMERA_UPSIDE_DOWN);   // from 2.0.50, before the two switches
  camVflip = prefs.getBool("vflip", f); camHmirror = prefs.getBool("hmirror", f);
  videoLoadPrefs();
  if (wifiOnlyAsked()) wifiOnlyRun();          // (never comes back: it ends in a restart)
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
  talkInit();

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
  loopWatchStart();
}

void loop() {
  loopAliveAt = millis();
  bool phoneDropped = false;
  if (bleDisconnectPending) {                  // the phone dropped: finish what it was part of, here
    bleDisconnectPending = false;
    phoneDropped = true;
    phoneListens = phoneAcks = false;          // the next connection starts over (an unconfirmed photo is sent again)
    sentSdPath = ""; sentSdTries = 0;
    wasSecured = false;                        // (it may be back already: greet it again)
    abortRecording();                          // talking / "Hi ESP": nothing to send it to; microphone back
    // A video keeps recording to the card and "Hi ESP" keeps listening, as before: they don't need the phone.
  }
  // An unfinished update is given up if the phone went away or stopped sending: its memory is freed and the
  // clip can sleep again (before, it stayed "updating" and awake until the battery ran out)
  switch (otaShouldGiveUp(otaActive, phoneDropped, millis(), otaLastRxAt)) {
    case OTA_GIVE_UP_DISCONNECTED: otaReset(); Serial.println("Update abandoned: the phone disconnected"); break;
    case OTA_GIVE_UP_IDLE: otaReset(); sendLog("Update abandoned: nothing received for 60 s"); break;
    default: break;
  }
  // Something that connects but never pairs would keep the clip awake and your phone out: 60 s is enough
  if (connected && !secured) {
    uint32_t at = connectedAt;                 // (read before the time: the Bluetooth task may be changing it)
    if (millis() - at > UNPAIRED_MAX_MS) {
      connectedAt = millis();
      static uint32_t told = 0;
      if (!told || millis() - told > 3600000UL) { told = millis() | 1; sendLog("Bluetooth: a device connected without pairing; disconnected it"); }
      server->disconnect(connHandle);
    }
  }
  processRx();
  handleButton(readButton());
  if (talking()) recordStep();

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
    wifiOnlyTell();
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

  { uint8_t asked = 1; if (sdGone.compare_exchange_strong(asked, 2)) { sdDropGone(); sdGone = 0; } }
  if (sdMountRequest) { sdRetryAt = millis(); sdReady(); sdMountRequest = false; }   // asked by the video list
  wifiStep();
  if (!secured && wifiState != WS_OFF) { wifiOff(WS_OFF); wifiWanted = false; }
  videoLoop();
  voiceLoop();
  autoCheck();
  sdSendOne();
  speechStep();

  if (millis() - lastBatteryMs > 60000) {
    lastBatteryMs = millis();
    readBattery();
    if (secured) sendStatus();
  }

  if (pairingUntil && !limitActive(millis(), pairingUntil)) pairingUntil = 0;   // the 2 minutes to pair are over
  if (pairingUntil) led((millis() / 250) % 2);   // blink while pairing
  else if (!talking()) led(false);

  // A new firmware is kept only once your phone has connected to it.
  if (pendingVerify && !markedValid) {
    if (secured && millis() > CONFIRM_AFTER_MS) {   // a firmware that crashes within 3 minutes is rolled back
      confirmFirmware();
    } else if (millis() > 10UL * 60 * 1000 && !recFileBusy()) {   // (not in the middle of a video)
      esp_ota_mark_app_invalid_rollback_and_reboot();
    }
  }

  // Sleep when no phone has been around for a while (longer while photos are being kept on a card).
  uint32_t awakeMin = (cfg.sdQueue && sdMounted && cfg.awayMin > SLEEP_AFTER_DISCONNECT_MIN)
                      ? cfg.awayMin : SLEEP_AFTER_DISCONNECT_MIN;
  uint32_t goneAt = disconnectedAt;            // (read before the time: the Bluetooth task may be changing it)
  if (!connected && !otaActive && !vidRun && !voiceOn() && !pairingUntil &&
      millis() - goneAt > awakeMin * 60000UL)
    goToSleep();

  if (!talkFromLoop()) delay(wifiReady() ? 2 : 10);
}
