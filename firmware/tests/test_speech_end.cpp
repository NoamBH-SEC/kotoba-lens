// speech_end.h, with the microphone's levelling (mic_level.h) in front of it: rooms, microphone offsets and voices.
#include "test.h"
#include <random>
#include <vector>
#include "../KotobaLens/speech_end.h"
#include "../KotobaLens/mic_level.h"

namespace {
struct Out { float seconds; bool heard; float peak; };
// 60 s of the room, then [talkMs] of speech with short gaps between words, then the room again.
Out listen(float room, float offset, float voice, int talkMs, int from = 300) {
  std::mt19937 rnd(7); std::normal_distribution<float> hiss(0, 1); std::uniform_real_distribution<float> u(0.5f, 1.1f);
  const int N = 512;
  std::vector<int16_t> b(N);
  auto fill = [&](float level) { for (auto &x : b) x = (int16_t)(offset + hiss(rnd) * level); };
  MicLevel mic;
  for (int i = 0; i < 1900; i++) { fill(room); mic.process(b.data(), N, true); }   // Voice.ino, while it listens
  SpeechEnd e; const float scale = mic.gain;
  e.begin(mic.room * scale, 1000);
  for (int t = 0;; t += 32) {
    bool talking = t > from && t < from + talkMs && (t / 160) % 4 != 3;
    fill(talking ? voice * u(rnd) : room);
    mic.process(b.data(), N, false);
    if (e.step(mic.raw * scale, 1000 + t)) return {t / 1000.f, e.heard, e.peak};
  }
}
}

TEST(speech_end_is_found_in_quiet_and_noisy_rooms) {
  for (float room : {15.f, 60.f, 100.f, 140.f}) for (float offset : {0.f, 150.f, 1500.f, -1500.f}) {
    Out o = listen(room, offset, room * 2.2f + 150, 3600);
    CHECK(o.heard);
    CHECK(o.seconds > 4.4f && o.seconds < 5.6f);            // 0.3 + 3.6 s, then 1 s of quiet
  }
}

TEST(speech_longer_than_five_seconds_is_not_cut) {
  Out o = listen(140, 1500, 450, 7000);
  CHECK(o.heard);
  CHECK(o.seconds > 7.8f && o.seconds < 9.0f);
}

TEST(a_short_command_ends_quickly) {
  Out o = listen(100, 0, 400, 800);
  CHECK(o.heard);
  CHECK(o.seconds < 3.0f);
}

TEST(silence_after_hi_esp_stops_at_five_seconds) {
  for (float room : {15.f, 140.f}) { Out o = listen(room, 1500, 0, 0); CHECK(!o.heard); CHECK(o.seconds > 4.9f && o.seconds < 5.2f); }
}

TEST(never_longer_than_ten_seconds) {
  Out o = listen(100, 0, 500, 60000);
  CHECK(o.seconds > 9.9f && o.seconds < 10.2f);
}

TEST(the_neural_answer_replaces_loudness) {
  SpeechEnd e; e.begin(600, 0);
  uint32_t t = 0;
  for (; t < 2000; t += 32) CHECK(!e.step(3000, t, 1));     // speaking
  CHECK(e.heard);
  bool stopped = false;                                     // the room stays loud (a TV), but it isn't speech
  for (; t < 6000 && !stopped; t += 32) stopped = e.step(3000, t, 0);
  CHECK(stopped);
  CHECK(t > 2900 && t < 3200);                              // 1 s after the last speech
}

TEST(neural_silence_is_nothing_said) {
  SpeechEnd e; e.begin(600, 0);
  uint32_t t = 0; bool stopped = false;
  for (; t < 9000 && !stopped; t += 32) stopped = e.step(600, t, 0);
  CHECK(stopped);
  CHECK(!e.heard);
  CHECK(t > 5000 && t < 5100);
}

TEST(a_quiet_distant_voice_ends_too) {                     // about a metre away: a few dozen steps
  for (float voice : {40.f, 60.f}) { Out o = listen(8, 1500, voice, 2000); CHECK(o.heard); CHECK(o.seconds > 2.8f && o.seconds < 4.2f); }
}
