// The video recording's life, as a small state machine with no hardware code, so every path (including the
// failures) is tested on a PC (firmware/tests). Video.ino drives it from the main loop only; the worker tasks
// never touch it, they only signal that they have exited (an event group bit), which the main loop records here.
//
//   IDLE -> ALLOCATING -> RECORDING -> STOPPING -> DRAINING -> FINALIZING -> CLEANUP -> IDLE
//                 \______________________/  (a start that fails part way goes straight to STOPPING)
//   A worker that doesn't exit in time leaves it in STALLED: its memory is kept (never freed under a running
//   task) and no new recording can start, until the main loop sees the worker exit and finishes the cleanup.
#pragma once
#include <stdint.h>

enum RecState : uint8_t {
  REC_IDLE, REC_ALLOCATING, REC_RECORDING, REC_STOPPING, REC_DRAINING, REC_FINALIZING, REC_CLEANUP, REC_STALLED
};

// The worker tasks of one recording (bits, so they can be event group bits too)
enum : uint8_t { RW_WRITER = 1, RW_AUDIO = 2 };

static inline const char *recStateName(RecState s) {
  static const char *n[] = {"idle", "allocating", "recording", "stopping", "draining", "finalizing", "cleanup", "stalled"};
  return s <= REC_STALLED ? n[s] : "?";
}

struct RecLifecycle {
  RecState state = REC_IDLE;
  uint8_t alive = 0;          // workers that may still be running (and touching the buffers)
  bool ringOpen = false;      // producers (camera frames, sound) may still add to the buffer
  bool micHeld = false;       // this recording holds one reference on the shared microphone
  bool buffers = false;       // the buffer and index are allocated

  // ---- starting
  bool begin() {                              // IDLE -> ALLOCATING; false while anything is still in progress
    if (state != REC_IDLE) return false;
    state = REC_ALLOCATING;
    return true;
  }
  void buffersAllocated() { buffers = true; }
  void micAcquired() { micHeld = true; }
  void workerStarted(uint8_t w) { alive |= w; }
  void openRing() { ringOpen = true; }
  bool commit() {                             // ALLOCATING -> RECORDING: everything it needs is running
    if (state != REC_ALLOCATING || !(alive & RW_WRITER) || !ringOpen) return false;
    state = REC_RECORDING;
    return true;
  }

  // ---- stopping (also used to roll back a start that failed part way)
  void beginStop() { if (state == REC_RECORDING || state == REC_ALLOCATING) state = REC_STOPPING; }
  void closeRing() {                          // nothing more goes into the buffer; the writer empties it
    ringOpen = false;
    if (state == REC_STOPPING) state = REC_DRAINING;
  }
  void writerFinalizing() { if (state == REC_DRAINING) state = REC_FINALIZING; }
  void workerExited(uint8_t w) { alive &= (uint8_t)~w; }
  // The microphone can be given back once the sound task no longer reads it
  bool micReleasable() const { return micHeld && !(alive & RW_AUDIO); }
  void micReleased() { micHeld = false; }
  // The buffers can be freed only when no task can reach them
  bool mayFreeBuffers() const { return buffers && alive == 0 && !ringOpen; }
  void buffersFreed() { buffers = false; }

  // After waiting for the workers: CLEANUP if they all exited, else STALLED (memory kept, no new start)
  void settle() {
    if (state == REC_IDLE || state == REC_ALLOCATING || state == REC_RECORDING) return;
    state = (alive == 0 && !ringOpen) ? REC_CLEANUP : REC_STALLED;
  }
  // Back to IDLE once nothing is running and the microphone is back. (Buffers may be kept for the next file.)
  bool finish() {
    if (state != REC_CLEANUP && state != REC_STALLED) return state == REC_IDLE;
    if (alive || ringOpen || micHeld) return false;
    state = REC_IDLE;
    return true;
  }
  bool recordingActive() const { return state == REC_RECORDING; }
  bool busy() const { return state != REC_IDLE; }
};
