// The one voice recording: Talk, a spoken answer, or what follows "Hi ESP". Everything about it is in here and is
// only changed through these functions, which Audio.ino calls holding one lock, so the main loop and the voice task
// can't change it at the same moment. No hardware code: tested on a computer (firmware/tests).
//
//   IDLE -> RECORDING -> ENDED -> (taken by the main loop) -> IDLE
// While a finished recording is being sent, a new one goes into the other buffer. With only one buffer (no memory
// for two) it is SENDING until released, and a new one can't start.
#pragma once
#include <stdint.h>
#include <stddef.h>
#include "helpers.h"
#include "speech_end.h"

enum TalkPhase : uint8_t { TALK_IDLE, TALK_RECORDING, TALK_ENDED, TALK_SENDING };
enum TalkSource : uint8_t { FROM_LOOP, FROM_VOICE };   // who reads the microphone and feeds the recording
#define PURPOSE_WAKE 2                                 // after "Hi ESP" (1: Talk or an answer)

struct TalkResult {
  const uint8_t *data = nullptr;
  size_t len = 0;
  uint8_t purpose = 0;
  bool autoEnd = false, heard = false, neural = false;
  float noise = 0, peak = 0;
};

struct TalkRecorder {
  uint8_t *buf[2] = {nullptr, nullptr};
  size_t cap = 0;
  volatile TalkPhase phase = TALK_IDLE;
  volatile TalkSource source = FROM_LOOP;
  volatile bool autoEnd = false;         // stops by itself when you stop speaking
  uint8_t purpose = 0;

  bool active() const { return phase == TALK_RECORDING || phase == TALK_ENDED; }

  // [room], [gain]: the room's level before the gain, and the gain now (mic_level.h). [settleMs]: sound at the
  // start that can't count as speech (the clip's own "your turn" beep dying away); it is still recorded.
  bool begin(TalkSource from, uint8_t why, uint32_t ms, bool stopWhenQuiet, uint32_t settleMs, float room, float gain, uint32_t now) {
    if (phase != TALK_IDLE || !buf[0]) return false;
    len = 0; maxMs = ms; startedAt = now; settle = settleMs; scale = gain;
    source = from; purpose = why; autoEnd = stopWhenQuiet; neural = false;
    vad.begin(room * gain, settleMs);
    phase = TALK_RECORDING;
    return true;
  }

  // One block, already levelled; [raw] is its level before the gain. [speech]: the neural detector's answer, or -1.
  void feed(TalkSource from, const int16_t *s, int n, float raw, int speech) {
    if (phase != TALK_RECORDING || from != source) return;
    for (int i = 0; i < n && len < cap; i++) buf[0][len++] = muLawEncode(s[i]);
    uint32_t ms = (uint32_t)(len / 16);                // time counted in sound, so a late task changes nothing
    if (speech >= 0) neural = true;
    if ((autoEnd && ms > settle && vad.step(raw * scale, ms, speech)) || len >= cap || ms >= maxMs) phase = TALK_ENDED;
  }

  // Time to finish? Also when its sound stopped coming.
  bool due(uint32_t now) const {
    return phase == TALK_ENDED || (phase == TALK_RECORDING && now - startedAt >= maxMs + 1000);
  }

  // The main loop takes it, finished or stopped by hand. False if there is none.
  bool take(TalkResult *r) {
    if (!active()) return false;
    r->data = buf[0]; r->len = len; r->purpose = purpose; r->autoEnd = autoEnd;
    r->heard = vad.heard; r->neural = neural; r->noise = vad.noise; r->peak = vad.peak;
    if (buf[1]) { uint8_t *t = buf[0]; buf[0] = buf[1]; buf[1] = t; phase = TALK_IDLE; }
    else phase = TALK_SENDING;
    return true;
  }
  void sent() { if (phase == TALK_SENDING) phase = TALK_IDLE; }
  bool drop() { bool was = active(); if (was) phase = TALK_IDLE; return was; }

 private:
  size_t len = 0;
  uint32_t startedAt = 0, maxMs = 0, settle = 0;
  float scale = 1;
  bool neural = false;
  SpeechEnd vad;
};
