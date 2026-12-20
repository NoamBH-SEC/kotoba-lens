// Who holds the shared microphone. Talking, the video's sound and "Hi ESP" each hold it at most once, so a
// release can never be counted twice and a second acquire by the same owner can't leak a reference (the old
// counter could do both). No hardware code: tested on a PC (firmware/tests).
#pragma once
#include <stdint.h>

enum : uint8_t { MIC_TALK = 1, MIC_VIDEO = 2, MIC_VOICE = 4 };

struct MicOwners {
  uint8_t held = 0;
  bool has(uint8_t who) const { return (held & who) != 0; }
  bool none() const { return held == 0; }
  // What the caller must do with the hardware:
  //   acquire: true -> start it first (it's the first owner); release: true -> stop it (that was the last owner)
  bool needsStart(uint8_t who) const { return none() && !has(who); }
  void add(uint8_t who) { held |= who; }
  bool remove(uint8_t who) {           // true if the microphone should now be switched off
    if (!has(who)) return false;       // not held by this owner: nothing to do (never counted twice)
    held &= (uint8_t)~who;
    return none();
  }
};
