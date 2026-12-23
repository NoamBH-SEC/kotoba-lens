// Where "Hi ESP" listening is in its life: one state instead of many on/off flags, so it can't be, say, both
// "stopped" and "starting". The main loop and the voice task each make their own moves; a move that isn't allowed
// from the current state does nothing and returns false. No hardware code: tested on a computer (firmware/tests).
//
//   main loop:  OFF -> STARTING,  READY or PAUSED -> LISTENING,  LISTENING -> PAUSING,  any of them -> STOPPING,
//               ENDED or FAILED -> OFF (after freeing everything)
//   voice task: STARTING -> READY (engine loaded),  PAUSING -> PAUSED (no longer reads the microphone),
//               its end -> ENDED, or FAILED if it couldn't work and nobody asked it to stop
#pragma once
#include <stdint.h>
#include <atomic>

enum VoicePhase : uint8_t {
  VOICE_OFF, VOICE_STARTING, VOICE_READY, VOICE_LISTENING, VOICE_PAUSING, VOICE_PAUSED, VOICE_STOPPING, VOICE_ENDED, VOICE_FAILED
};

struct VoiceLife {
  std::atomic<uint8_t> phase{VOICE_OFF};
  VoicePhase now() const { return (VoicePhase)phase.load(); }

  bool on() const { VoicePhase p = now(); return p >= VOICE_STARTING && p <= VOICE_PAUSED; }    // wanted and there
  bool working() const { return on() && now() != VOICE_PAUSED; }                                // needs full speed
  bool over() const { VoicePhase p = now(); return p == VOICE_ENDED || p == VOICE_FAILED; }     // the task has finished

  // ---- main loop
  bool start() { return move(VOICE_OFF, VOICE_STARTING); }
  bool listen() { return move(VOICE_READY, VOICE_LISTENING) || move(VOICE_PAUSED, VOICE_LISTENING); }
  bool pause() { return move(VOICE_LISTENING, VOICE_PAUSING); }
  bool stop() {
    uint8_t p = phase.load();
    while (p >= VOICE_STARTING && p <= VOICE_PAUSED) if (phase.compare_exchange_weak(p, VOICE_STOPPING)) return true;
    return false;
  }
  bool clear() { return move(VOICE_ENDED, VOICE_OFF) || move(VOICE_FAILED, VOICE_OFF); }

  // ---- voice task
  bool ready() { return move(VOICE_STARTING, VOICE_READY); }
  bool parked() { return move(VOICE_PAUSING, VOICE_PAUSED); }
  void exited() {                                       // its very last step
    uint8_t p = phase.load();
    while (!phase.compare_exchange_weak(p, p == VOICE_STOPPING ? VOICE_ENDED : VOICE_FAILED)) {}
  }

 private:
  bool move(VoicePhase from, VoicePhase to) { uint8_t f = from; return phase.compare_exchange_strong(f, to); }
};
