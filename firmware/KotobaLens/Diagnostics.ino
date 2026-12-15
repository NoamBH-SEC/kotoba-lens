// Kotoba Lens clip firmware: reports for the activity log (clip info, health, why it restarted).
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.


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
