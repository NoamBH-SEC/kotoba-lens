// Kotoba Lens clip firmware: when an unfinished wireless update is given up.
// Portable (no Arduino code), so it is tested on a computer: see firmware/tests.
//
// An update holds a PSRAM buffer the size of the firmware, keeps the camera off and keeps the clip from deep
// sleep. If the phone goes away or stops sending in the middle, the update is abandoned, so the clip goes
// back to normal and can sleep, instead of waiting for the rest forever.
#pragma once
#include <stdint.h>

#define OTA_IDLE_MS 60000UL   // nothing received for this long during an update: it is abandoned

enum OtaGiveUp : uint8_t { OTA_KEEP = 0, OTA_GIVE_UP_DISCONNECTED = 1, OTA_GIVE_UP_IDLE = 2 };

// What to do with an update in progress. Works across millis() wrapping round (after 49 days).
inline OtaGiveUp otaShouldGiveUp(bool active, bool phoneDisconnected, uint32_t now, uint32_t lastRx) {
  if (!active) return OTA_KEEP;
  if (phoneDisconnected) return OTA_GIVE_UP_DISCONNECTED;
  if ((uint32_t)(now - lastRx) > OTA_IDLE_MS) return OTA_GIVE_UP_IDLE;
  return OTA_KEEP;
}
