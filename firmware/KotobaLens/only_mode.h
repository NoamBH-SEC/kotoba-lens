#pragma once
#include <cstdint>

// When the clip, restarted with only Wi-Fi on (WifiOnly.ino), goes back to normal. It always does by itself: when the
// phone says it has everything, when the button is pressed, and when nothing is happening, whatever the reason.
struct OnlyMode {
  static const uint32_t ANY_WAY_MS = 8000;        // not on the network by now: look for it on every channel
  static const uint32_t JOIN_MS = 25000;          // not by now either: give up
  static const uint32_t LOST_MS = 30000;          // the network has been gone this long
  static const uint32_t IDLE_MS = 60000;          // the phone hasn't asked for anything, and nothing is being sent
  enum What { STAY, JOINED, TRY_ANY, DONE, BUTTON, NO_WIFI, LOST, IDLE };
  uint32_t start = 0, usedAt = 0, lostAt = 0;
  bool up = false, tried = false, lost = false;
  void begin(uint32_t now) { *this = OnlyMode(); start = now; }
  // [on]: connected to the network. [used]: something is being sent, or was asked for since the last step.
  What step(uint32_t now, bool on, bool used, bool done, bool button) {
    if (button) return BUTTON;
    if (done) return DONE;
    if (!up) {
      if (on) { up = true; usedAt = now; return JOINED; }
      if (now - start > JOIN_MS) return NO_WIFI;
      if (!tried && now - start > ANY_WAY_MS) { tried = true; return TRY_ANY; }
      return STAY;
    }
    if (on) lost = false;
    else if (!lost) { lost = true; lostAt = now; }
    else if (now - lostAt > LOST_MS) return LOST;
    if (used) usedAt = now;
    return now - usedAt > IDLE_MS ? IDLE : STAY;
  }
};
