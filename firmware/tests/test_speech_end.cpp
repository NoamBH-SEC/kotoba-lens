// speech_end.h, with the voice task's own automatic gain in front of it: rooms, microphone offsets and voices.
#include "test.h"
#include <random>
#include <vector>
#include "../KotobaLens/speech_end.h"

namespace {
struct Out { float seconds; bool heard; float peak; };
// 60 s of the room, then [talkMs] of speech with short gaps between words, then the room again.
Out listen(float room, float offset, float voice, int talkMs, int from = 300) {
  std::mt19937 rnd(7); std::normal_distribution<float> hiss(0, 1); std::uniform_real_distribution<float> u(0.5f, 1.1f);
  const int N = 512;
  std::vector<int16_t> b(N);
  auto fill = [&](float level) { for (auto &x : b) x = (int16_t)(offset + hiss(rnd) * level); };
  float gain = 4, bg = 600;
  for (int i = 0; i < 1900; i++) {                          // Voice.ino: voiceLevel, then the background
    fill(room);
    float r = soundLevel(b.data(), N), l = r * gain;
    if (r > 60) { if (l > 6000) gain *= 0.9f; else if (l < 2000) gain *= 1.02f; if (gain > 16) gain = 16; if (gain < 1) gain = 1; }
    float g = r * gain; bg = g < bg ? bg * 0.8f + g * 0.2f : bg + (g - bg) / 300;
  }
  SpeechEnd e; e.begin(bg, 1000);
  for (int t = 0;; t += 32) {
    bool talking = t > from && t < from + talkMs && (t / 160) % 4 != 3;
    fill(talking ? voice * u(rnd) : room);
    if (e.step(soundLevel(b.data(), N) * gain, 1000 + t)) return {t / 1000.f, e.heard, e.peak};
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
