// The OV3660's exposure settings for video: whole flashes of mains lamps, and how long a picture may be exposed.
// Plain C++, tested on a computer (firmware/tests).
//
// Lamps on mains power flash 100 (50 Hz) or 120 (60 Hz) times a second. A picture exposed for a whole number of
// flashes has even light; anything else gives dark bands that roll through the video. The camera counts exposure in
// rows, so it must be told how many rows one flash lasts. The driver's numbers are for a much slower clock than the
// one it then sets, which is why indoor videos had bands.
#pragma once
#include <stdint.h>

#define CAM_SYSCLK 50000000UL      // what the driver sets for JPEG with a 20 MHz crystal (set_pll 30, 1, 3)

enum CamLight : uint8_t {          // the app's "Light" choice (vexp)
  LIGHT_NORMAL = 0,
  LIGHT_INDOOR = 1,                // about 25 pictures a second, each exposed up to four flashes: brighter, less grain
  LIGHT_ACTION = 2,                // at most one flash: less blur from movement, darker indoors
  LIGHT_MAX = 2,
};

struct CamExposure {
  uint16_t vts;                    // rows per picture (sets the frame rate)
  uint16_t step50, step60;         // rows per lamp flash
  uint8_t bands50, bands60;        // at most this many flashes per picture
  uint16_t maxRows;                // the longest exposure
};

static inline uint16_t camRowsPerFlash(uint16_t hts, int hz) {      // rounded
  uint32_t perSec = CAM_SYSCLK / hts;                               // rows a second
  return (uint16_t)((perSec + hz) / (2 * hz));
}

// [hts], [vts]: the size mode's clocks per row and rows per picture. [keepRate]: never slow down in dim light.
static inline CamExposure camExposure(uint16_t hts, uint16_t vts, int mainsHz, uint8_t light, bool keepRate) {
  CamExposure e;
  e.step50 = camRowsPerFlash(hts, 50);
  e.step60 = camRowsPerFlash(hts, 60);
  uint16_t step = mainsHz == 60 ? e.step60 : e.step50;
  e.vts = vts;
  if (light == LIGHT_INDOOR && e.vts < 4 * step + 10) e.vts = 4 * step + 10;
  uint16_t inFrame = e.vts - 6;                                     // an exposure can't quite fill the picture's rows
  // (past one picture's rows the camera waits longer for each: brighter, but fewer pictures)
  e.maxRows = light == LIGHT_ACTION ? step : (keepRate || light == LIGHT_INDOOR || inFrame > 2352 ? inFrame : 2352);
  uint16_t b5 = e.maxRows / e.step50, b6 = e.maxRows / e.step60;
  e.bands50 = b5 < 1 ? 1 : b5 > 63 ? 63 : b5;
  e.bands60 = b6 < 1 ? 1 : b6 > 63 ? 63 : b6;
  return e;
}

static inline float camFps(uint16_t hts, uint16_t vts) { return (float)CAM_SYSCLK / hts / vts; }

// While recording: if the card falls behind, the pictures are made smaller for a while instead of skipped.
// [q]: the quality in use (bigger number: smaller files), [base]: the one you chose, [full]: how full the buffer is
// (0-100). Called twice a second. [calm]: calls in a row with the buffer nearly empty, kept by the caller.
static inline uint8_t camQuality(uint8_t q, uint8_t base, int full, uint8_t *calm) {
  if (full > 45) { *calm = 0; uint8_t n = q + (full > 70 ? 6 : 3); uint8_t top = base + 14 > 30 ? 30 : base + 14; return n > top ? (q > top ? q : top) : n; }
  if (full < 10 && q > base) {
    if (++*calm >= 8) { *calm = 0; return q - 1; }                   // slowly back, a step every 4 s
  } else *calm = 0;
  return q < base ? base : q;
}
