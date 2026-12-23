// When you've finished speaking after "Hi ESP". Plain C++, so firmware/tests can run it on a computer.
#pragma once
#include <stdint.h>
#include <math.h>

// How loud a block is. The average is taken out first: these microphones sit on a constant offset, which counted
// as room noise and hid the speech.
static inline float soundLevel(const int16_t *s, int n) {
  if (n <= 0) return 0;
  int64_t sum = 0, sq = 0;
  for (int i = 0; i < n; i++) { sum += s[i]; sq += (int32_t)s[i] * s[i]; }
  float mean = (float)sum / n, var = (float)sq / n - mean * mean;
  return var > 0 ? sqrtf(var) : 0;
}

struct SpeechEnd {
  float noise = 0, peak = 0;
  bool heard = false;                     // speech has started
  int loudBlocks = 0;
  uint32_t start = 0, lastLoud = 0;

  // [background]: the room's level before you spoke, after the same gain as the levels given to step()
  void begin(float background, uint32_t now) {
    noise = background < 100 ? 100 : background;
    peak = 0; heard = false; loudBlocks = 0; start = lastLoud = now;
  }
  // Speech is 1.6 times the room (4 dB). It was 2.2 times, but the gain lifts a room's own sound to about 2000 and
  // speech to only 4000-5000, so ordinary speech could miss it, and every recording then stopped at a fixed 5 s.
  float floorLevel() const { return noise * 1.6f > 500 ? noise * 1.6f : 500; }
  bool unclear() const { return !heard && peak > noise * 1.3f; }

  // One block's level. True when the recording should stop. [speech]: what the neural detector says about the
  // block (1 speech, 0 not); -1 when it isn't in use, and then loudness decides.
  bool step(float level, uint32_t now, int speech = -1) {
    if (level > peak) peak = level;
    bool loud = speech < 0 ? level > floorLevel() : speech > 0;
    // Follows the room down quickly and up slowly, also while "loud", so it can never get stuck below a noisy room
    noise = level < noise ? (noise * 3 + level) / 4 : noise + (level - noise) / (loud ? 1500 : 64);
    if (loud) { lastLoud = now; if (++loudBlocks >= 3) heard = true; }
    uint32_t el = now - start;
    if (el > 10000) return true;                            // 10 s at most
    if (!heard) return el > (unclear() ? 7000u : 5000u);    // nothing said; or something it can't tell: a bit longer
    return now - lastLoud > 1000;                           // 1 s quiet after speaking
  }
};
