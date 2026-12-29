#pragma once
#include <cstddef>

// How many packets may be on their way over all connections together. The Wi-Fi driver copies each into ordinary memory
// (1.7 KB), and there is little of that: the camera, a recording and Bluetooth need some too. So it starts at what lwIP
// allows by itself, grows by one at a time while there is plenty left, and goes down at once when there isn't.
struct PushRoom {
  static const int USUAL = 16, MOST = 24;            // (41 KB if all of them wait in the driver at the same moment)
  static const int ALONE = 32;                       // with Bluetooth off there is far more memory (and the driver takes no more)
  int all = USUAL;
  // Every 10 ms. Returns how many each of [connections] may have. calm: a recording is running, no more than usual.
  int each(size_t free, int connections, bool calm, bool alone = false) {
    if (free < 18000) all = 6;
    else if (free < 28000) all = all > 10 ? all - 4 : 8;
    else if (free > (all < MOST ? 36000u : 60000u) && all < (alone ? ALONE : MOST)) all++;
    if (!alone && all > MOST) all = MOST;
    if (calm && all > USUAL) all = USUAL;
    int n = all / (connections > 3 ? connections : 3);      // (more may join before the next look)
    return n < 2 ? 2 : n;
  }
};
