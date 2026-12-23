// Makes the microphone's sound ready for "Hi ESP" and for recordings: takes out the constant offset these
// microphones sit on, then turns speech up to a steady level. Plain C++, tested on a computer (firmware/tests).
//
// The microphone is quiet: a voice a metre away is only a few dozen steps out of 32768. The gain used to rise only
// in sound above a fixed level, which such a voice (or a quiet room) never reached, so it stayed low and the wake
// word wasn't heard from there. Now it also rises in a quiet room, ready for a distant voice, and a block that
// would be too loud is turned down by itself, so a near voice isn't distorted.
#pragma once
#include <stdint.h>
#include <math.h>

struct MicLevel {
  static constexpr float GAIN_MIN = 1, GAIN_MAX = 32;
  static constexpr float PEAK = 30000;        // no sample goes above this
  float gain = 8;                             // learned; kept from one use to the next
  float room = 75;                            // the room's own level, before the gain
  float raw = 0;                              // the last block's level, before the gain

  // The microphone was off or its sound was skipped: start the offset filter afresh
  void restart() { primed = false; }

  // One block, changed in place. [learn] 1: listening, the gain and the room's level follow the sound;
  // 0: neither changes; -1: a recording, where the gain may only go down (so the pauses aren't turned up).
  void process(int16_t *s, int n, int learn) {
    if (n <= 0) return;
    if (!primed) { x1 = s[0]; y1 = 0; primed = true; applied = gain; }
    // Pass 1 (on copies of the filter's state): how loud this block is without the offset
    float a = x1, b = y1, peak = 0, sq = 0;
    for (int i = 0; i < n; i++) {
      b = s[i] - a + R * b; a = s[i];
      float m = fabsf(b);
      if (m > peak) peak = m;
      sq += b * b;
    }
    raw = sqrtf(sq / n);
    if (learn > 0) room = raw < room ? room * 0.8f + raw * 0.2f : room + (raw - room) / 300;   // down fast, up over ~10 s
    if (learn != 0) {
      if (raw * gain > 6000) gain *= 0.9f;
      else if (learn > 0 && raw * gain < 2000) gain *= 1.02f;       // slowly: about 1 s to double
      if (gain < GAIN_MIN) gain = GAIN_MIN;
      if (gain > GAIN_MAX) gain = GAIN_MAX;
    }
    float want = peak * gain > PEAK ? PEAK / peak : gain;
    // Pass 2: the filter again, with the gain moving to its new value over 2 ms (a jump would click)
    float step = (want - applied) / RAMP;
    for (int i = 0; i < n; i++) {
      y1 = s[i] - x1 + R * y1; x1 = s[i];
      if (i < RAMP) applied += step; else applied = want;
      float v = y1 * applied;
      s[i] = (int16_t)(v > 32767 ? 32767 : (v < -32768 ? -32768 : v));
    }
    applied = want;
  }

 private:
  static constexpr float R = 0.9764f;         // high-pass at about 60 Hz at 16 kHz: below any voice
  static constexpr int RAMP = 32;
  float x1 = 0, y1 = 0, applied = 8;
  bool primed = false;
};
