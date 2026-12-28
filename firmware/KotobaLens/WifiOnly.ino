// Kotoba Lens clip firmware: sending files with nothing but Wi-Fi on.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.
//
// Bluetooth and Wi-Fi share one radio, and most of the clip's ordinary memory: with both on, many packets get lost and
// few can be on their way. Bluetooth can't be paused, so for a big download the phone asks the clip to restart without
// it (CMD_VIDEO, VIDEO_WIFI_ONLY). It joins the same network at the same address, with the same key, and serves the card.
// The camera, microphone and speaker stay off. Then it restarts once more, back to normal (only_mode.h says when).
// What to do is kept in memory that lasts only through a restart and is wiped as soon as it is read, so a crash, a
// flat battery or anything unexpected always ends in the normal mode too.
#include "only_mode.h"
#include "esp_bt.h"
#include "esp_timer.h"

#define ONLY_MAGIC 0x4B4C574FUL
#define ONLY_STUCK_MS 60000                     // its loop hasn't run for this long: restart anyway

struct OnlyKeep { uint32_t magic, ip, gateway, mask, dns; uint8_t bssid[6]; uint8_t channel, spare; uint32_t check; };
RTC_NOINIT_ATTR static OnlyKeep onlyKeep;
RTC_NOINIT_ATTR static uint32_t onlySaidMagic;  // what it said while the phone wasn't connected, for the app's log
RTC_NOINIT_ATTR static char onlySaid[700];
static OnlyKeep onlyNow;
static volatile uint32_t onlyAliveAt = 0;

static uint32_t onlyCheck() { return crc32Update(ONLY_MAGIC, (const uint8_t *)&onlyKeep, offsetof(OnlyKeep, check)); }

// One line for the app's log, told once the clip is back to normal.
void wifiOnlySay(const char *text) {
  Serial.println(text);
  size_t k = strlen(onlySaid);
  if (k + strlen(text) + 2 < sizeof onlySaid) snprintf(onlySaid + k, sizeof onlySaid - k, "%s\n", text);
}
// Main loop, when the phone is connected again.
void wifiOnlyTell() {
  if (onlySaidMagic != ONLY_MAGIC) return;
  onlySaidMagic = 0;
  onlySaid[sizeof onlySaid - 1] = 0;
  for (char *l = strtok(onlySaid, "\n"); l; l = strtok(nullptr, "\n")) sendLogNow(l);
}

// The phone asks for it. Says yes (EV_WIFI_ONLY 1) and restarts, or no and why.
void wifiOnlyAsk() {
  const char *no = nullptr;
  if (!wifiReady()) no = "it isn't on Wi-Fi";
  else if (vidRec || recFileBusy() || talking()) no = "it is recording";
  else if (vidStreamers > 0) no = "someone is watching live";
  else if (otaActive || modelBusy || modelRestartAt) no = "it is being updated";
  // (a restart before a new firmware is confirmed would bring the old one back)
  else if (pendingVerify && !markedValid) no = "its firmware is new; wait 3 minutes";
  else if (!sdReady()) no = "it has no memory card";
  if (no) {
    char m[110];
    snprintf(m, sizeof m, "Wi-Fi only: not now, %s", no);
    sendLog(m);
    sendEvent(EV_WIFI_ONLY, 0);
    return;
  }
  OnlyKeep k = {};
  k.magic = ONLY_MAGIC;
  k.ip = (uint32_t)WiFi.localIP(); k.gateway = (uint32_t)WiFi.gatewayIP(); k.mask = (uint32_t)WiFi.subnetMask(); k.dns = (uint32_t)WiFi.dnsIP();
  const uint8_t *ap = WiFi.BSSID();
  if (ap) { memcpy(k.bssid, ap, 6); k.channel = WiFi.channel(); }
  sendLog("Wi-Fi only: restarting to send files");
  sendEvent(EV_WIFI_ONLY, 1);
  delay(300);                                   // (the answer goes out first)
  videoStopAll();
  wifiOff(WS_OFF);
  cameraStop();
  if (sdMounted && !cardCounting()) sdUnmount();
  onlyKeep = k;
  onlyKeep.check = onlyCheck();
  ESP.restart();
}

// Start of setup(): was this restart meant to be Wi-Fi only? Answers yes once.
bool wifiOnlyAsked() {
  bool yes = esp_reset_reason() == ESP_RST_SW && onlyKeep.magic == ONLY_MAGIC && onlyKeep.check == onlyCheck();
  onlyNow = onlyKeep;
  onlyKeep.magic = 0;
  return yes && wifiSsid.length();
}

static void wifiOnlyBack(const char *why) {
  videoServersStop();                           // (the file server says how it went as it ends)
  char m[110];
  snprintf(m, sizeof m, "Wi-Fi only: back to normal after %lu s (%s)", (unsigned long)(millis() / 1000), why);
  wifiOnlySay(m);
  WiFi.disconnect(true);
  if (sdMounted) sdUnmount();
  delay(50);
  ESP.restart();
}

// Runs instead of the normal clip, and ends in a restart.
void wifiOnlyRun() {
  wifiOnly = true;
  onlySaid[0] = 0; onlySaidMagic = ONLY_MAGIC;
  setCpuFrequencyMhz(240);
  onlyAliveAt = millis();
  esp_timer_handle_t guard = nullptr;
  esp_timer_create_args_t g = {};
  g.callback = [](void *) { if (millis() - onlyAliveAt > ONLY_STUCK_MS) esp_restart(); };
  g.name = "only";
  if (esp_timer_create(&g, &guard) == ESP_OK) esp_timer_start_periodic(guard, 5000000);
  esp_bt_controller_mem_release(ESP_BT_MODE_BLE);      // Bluetooth's memory, for packets on their way
  sdRetryAt = millis();
  sdReady();
  WiFi.persistent(false);
  WiFi.mode(WIFI_STA);
  WiFi.setHostname("kotoba-lens");
  WiFi.setSleep(false);                         // the radio stays on: possible only without Bluetooth
  WiFi.setAutoReconnect(true);
  WiFi.config(IPAddress(onlyNow.ip), IPAddress(onlyNow.gateway), IPAddress(onlyNow.mask), IPAddress(onlyNow.dns));   // where the phone expects it
  if (onlyNow.channel) WiFi.begin(wifiSsid.c_str(), wifiPass.c_str(), onlyNow.channel, onlyNow.bssid);
  else WiFi.begin(wifiSsid.c_str(), wifiPass.c_str());
  wifiState = WS_CONNECTING;
  OnlyMode mode;
  mode.begin(millis());
  uint32_t seen = webAskedAt;
  for (;;) {
    uint32_t now = millis();
    onlyAliveAt = now;
    bool used = fastFilesBusy() || webCardUsers > 0 || webAskedAt != seen;
    seen = webAskedAt;
    switch (mode.step(now, WiFi.status() == WL_CONNECTED, used, wifiOnlyDone, readButton() != BTN_NONE)) {
      case OnlyMode::JOINED: {
        wifiState = WS_READY;
        videoServersStart();
        char m[110];
        snprintf(m, sizeof m, "Wi-Fi only: on the network after %.1f s, signal %d dBm, %u KB memory free", now / 1000.0f, (int)WiFi.RSSI(),
                 (unsigned)(heap_caps_get_free_size(MALLOC_CAP_INTERNAL) / 1024));
        wifiOnlySay(m);
        break;
      }
      case OnlyMode::TRY_ANY: WiFi.disconnect(); delay(100); WiFi.begin(wifiSsid.c_str(), wifiPass.c_str()); break;
      case OnlyMode::DONE: delay(200); wifiOnlyBack("the phone has everything"); break;
      case OnlyMode::BUTTON: wifiOnlyBack("the button was pressed"); break;
      case OnlyMode::NO_WIFI: wifiOnlyBack("couldn't join the Wi-Fi"); break;
      case OnlyMode::LOST: wifiOnlyBack("the Wi-Fi went away"); break;
      case OnlyMode::IDLE: wifiOnlyBack("the phone stopped asking"); break;
      default: break;
    }
    { uint8_t asked = 1; if (sdGone.compare_exchange_strong(asked, 2)) { sdDropGone(); sdGone = 0; } }
    if (sdMountRequest) { sdRetryAt = millis(); sdReady(); sdMountRequest = false; }
    delay(10);
  }
}
