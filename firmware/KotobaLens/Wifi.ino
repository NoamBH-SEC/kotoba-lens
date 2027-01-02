// Kotoba Lens clip firmware: Wi-Fi photo mode and joining networks.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// ---------------------------------------------------------------------
//  Wi-Fi photo mode (optional). The phone switches it on when it's on your
//  home Wi-Fi. Photos are then fetched by the phone in full size over Wi-Fi,
//  which is much faster than Bluetooth. Only a phone that knows the random
//  password sent over the encrypted Bluetooth link can fetch them.
// ---------------------------------------------------------------------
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
  readyAt = millis();                           // fetched: the phone now gets the same time again to store and confirm it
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
      videoNewPageKey();                       // a new video key every time, so an old one is useless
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
    } else if (millis() - wifiStartedAt > WIFI_JOIN_TIMEOUT_MS) {
      uint8_t why = lastWifiReason;            // (switching Wi-Fi off writes its own reason over it)
      bool absent = WiFi.status() == WL_NO_SSID_AVAIL;
      wifiOff(WS_FAILED);
      wifiRetryAt = millis() + WIFI_RETRY_MS;
      if (wifiTries++ % 6 == 0) {              // say so the first time, then once a minute
        char m[120];
        snprintf(m, sizeof m, "Wi-Fi: couldn't join \"%s\" (%s, reason %u); trying again every 10 s", wifiSsid.c_str(),
                 absent ? "network not found: on? 2.4 GHz?" : wifiReasonText(why), why);
        sendLog(m);
      }
      sendStatus();
    }
    return;
  }
  // Ready
  if (WiFi.status() != WL_CONNECTED) {
    uint8_t why = lastWifiReason;
    wifiOff(WS_FAILED);
    wifiRetryAt = millis() + 1000;             // straight back on, then every 10 s
    {
      char m[120];
      snprintf(m, sizeof m, "Wi-Fi: connection lost (%s, reason %u); rejoining", wifiReasonText(why), why);
      sendLog(m);
    }
    sendStatus();
    return;
  }
  web->handleClient();
  if (readyBuf && millis() - readyAt > WIFI_PHOTO_FETCH_MS) {   // the phone never fetched it
    dropReady();                                  // (a photo from the card stays on the card)
    if (++wifiMisses == 3)
      sendLog("The phone can't reach the clip over Wi-Fi: photos go over Bluetooth; Wi-Fi stays on for video");
  }
}

// The phone has saved the photo: free it, and delete it from the card if it came from there.
void photoDone(uint8_t id) {
  if (sentSdPath.length() && id == sentSdId) {  // one sent over Bluetooth
    if (sdMounted) {
      card().remove(sentSdPath);
      if (sdQueued) sdQueued--;
    }
    sentSdPath = ""; sentSdTries = 0;
    return;
  }
  if (!readyBuf || id != readyId) return;
  if (readySdPath.length() && sdMounted) {
    card().remove(readySdPath);
    if (sdQueued) sdQueued--;
  }
  wifiMisses = 0;
  dropReady();
}
