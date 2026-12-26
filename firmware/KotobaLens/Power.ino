// Kotoba Lens clip firmware: battery and deep sleep.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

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
  if (sdMounted && !recFileBusy()) sdUnmount();   // (a video that still couldn't finish keeps the card)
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
