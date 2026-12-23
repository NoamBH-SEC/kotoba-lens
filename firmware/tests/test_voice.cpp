// mic_level.h, talk_recorder.h and voice_life.h.
#include "test.h"
#include <random>
#include <thread>
#include <mutex>
#include <vector>
#include "../KotobaLens/mic_level.h"
#include "../KotobaLens/talk_recorder.h"
#include "../KotobaLens/voice_life.h"

namespace {
std::mt19937 rnd(3);
std::vector<int16_t> tone(float amp, float offset, float hiss, int n = 512, double hz = 300) {
  static double t = 0;
  std::normal_distribution<float> h(0, hiss > 0 ? hiss : 1e-6f);
  std::vector<int16_t> b(n);
  for (auto &x : b) { x = (int16_t)lrintf(offset + amp * sinf(2 * M_PI * hz * t / 16000) + h(rnd)); t++; }
  return b;
}
float level(const std::vector<int16_t> &b) { return soundLevel(b.data(), (int)b.size()); }
int peakOf(const std::vector<int16_t> &b) { int p = 0; for (int x : b) p = abs(x) > p ? abs(x) : p; return p; }
struct Rec { std::vector<uint8_t> a, b; TalkRecorder t; Rec(size_t cap, bool two) : a(cap), b(cap) { t.cap = cap; t.buf[0] = a.data(); if (two) t.buf[1] = b.data(); } };
}

TEST(a_distant_voice_is_turned_up_from_its_first_word) {
  MicLevel m;
  for (int i = 0; i < 600; i++) { auto b = tone(0, 1500, 8); m.process(b.data(), 512, true); }   // a quiet room
  auto b = tone(57, 1500, 8);                                // rms 40
  m.process(b.data(), 512, true);
  CHECK(level(b) > 1000);                                    // (the old gain stayed at 4 here: 160)
}

TEST(the_gain_recovers_after_a_near_voice) {
  MicLevel m;
  for (int i = 0; i < 60; i++) { auto b = tone(4000, 0, 8); m.process(b.data(), 512, true); }
  CHECK(m.gain < 4);
  for (int i = 0; i < 160; i++) { auto b = tone(0, 0, 8); m.process(b.data(), 512, true); }      // 5 s of quiet
  CHECK(m.gain > 25);
}

TEST(nothing_is_distorted_by_the_gain) {
  MicLevel m;
  for (int i = 0; i < 600; i++) { auto b = tone(0, -1500, 8); m.process(b.data(), 512, true); }
  for (int i = 0; i < 40; i++) {                             // suddenly near and loud, at full gain
    auto b = tone(6000, -1500, 8); m.process(b.data(), 512, true);
    if (i) CHECK(peakOf(b) <= 30500);
  }
}

TEST(the_offset_is_gone_and_voices_are_kept) {
  for (float off : {-3000.f, 0.f, 3000.f}) {
    MicLevel m; m.gain = 1;
    std::vector<int16_t> b;
    for (int i = 0; i < 20; i++) { b = tone(3000, off, 0); m.process(b.data(), 512, false); }
    int64_t sum = 0; for (int x : b) sum += x;
    CHECK(llabs(sum / 512) < 150);
    CHECK(level(b) > 2000 && level(b) < 2150);               // 3000 / sqrt(2) = 2121
  }
}

TEST(a_recording_leaves_the_gain_alone) {
  MicLevel m; m.gain = 10;
  for (int i = 0; i < 6; i++) { auto b = tone(9000, 0, 10); m.process(b.data(), 512, false); }   // the clip's own beep
  for (int i = 0; i < 100; i++) { auto b = tone(0, 0, 10); m.process(b.data(), 512, false); }
  CHECK(m.gain == 10);
}

TEST(an_answer_stops_when_you_stop_speaking) {
  Rec r(16000 * 12, true);
  CHECK(r.t.begin(FROM_VOICE, 1, 5000, true, 300, 20, 16, 0));
  std::vector<int16_t> b(512, 0); int blocks = 0;
  while (r.t.phase == TALK_RECORDING) { int ms = blocks * 32; r.t.feed(FROM_VOICE, b.data(), 512, ms > 600 && ms < 1000 ? 200 : 20, -1); blocks++; }
  CHECK(blocks * 32 > 1900 && blocks * 32 < 2200);           // "yes" ends at 1 s, then 1 s of quiet
}

TEST(an_answer_ignores_the_beep_at_its_start_and_still_gives_up_at_its_limit) {
  Rec r(16000 * 12, true);
  CHECK(r.t.begin(FROM_LOOP, 1, 5000, true, 300, 20, 16, 0));
  std::vector<int16_t> b(512, 0); int blocks = 0;
  while (r.t.phase == TALK_RECORDING) { r.t.feed(FROM_LOOP, b.data(), 512, blocks < 9 ? 500 : 20, -1); blocks++; }
  CHECK(blocks * 32 >= 5000 && blocks * 32 < 5100);
}

TEST(talk_runs_to_its_limit_or_until_stopped) {
  Rec r(16000 * 12, true); std::vector<int16_t> b(512, 0); TalkResult res;
  CHECK(r.t.begin(FROM_LOOP, 1, 8000, false, 300, 20, 16, 0));
  for (int i = 0; i < 100; i++) r.t.feed(FROM_LOOP, b.data(), 512, 0, -1);
  CHECK(r.t.phase == TALK_RECORDING);
  CHECK(r.t.take(&res)); CHECK(res.len == 51200); CHECK(res.purpose == 1);
  CHECK(!r.t.take(&res));
}

TEST(a_new_recording_never_touches_the_one_being_sent) {
  Rec r(1000, true); TalkResult res;
  std::vector<int16_t> one(400, 1000), two(400, -1000);
  CHECK(r.t.begin(FROM_VOICE, 2, 10500, true, 0, 20, 16, 0));
  CHECK(!r.t.begin(FROM_LOOP, 1, 8000, false, 0, 20, 16, 0));      // only one at a time
  r.t.feed(FROM_LOOP, two.data(), 400, 0, -1);                     // the wrong reader adds nothing
  r.t.feed(FROM_VOICE, one.data(), 400, 0, -1);
  CHECK(r.t.take(&res)); CHECK(res.len == 400);
  CHECK(r.t.begin(FROM_VOICE, 2, 10500, true, 0, 20, 16, 0));      // while the first is being sent
  r.t.feed(FROM_VOICE, two.data(), 400, 0, -1);
  for (size_t i = 0; i < res.len; i++) CHECK(res.data[i] == muLawEncode(1000));
  r.t.sent(); CHECK(r.t.active());
}

TEST(with_one_buffer_a_new_recording_waits) {
  Rec r(1000, false); TalkResult res;
  CHECK(r.t.begin(FROM_VOICE, 2, 10500, true, 0, 20, 16, 0));
  CHECK(r.t.take(&res));
  CHECK(!r.t.begin(FROM_VOICE, 2, 10500, true, 0, 20, 16, 0));
  r.t.sent();
  CHECK(r.t.begin(FROM_VOICE, 2, 10500, true, 0, 20, 16, 0));
}

TEST(a_recording_whose_sound_stops_coming_still_ends) {
  Rec r(1000, true);
  CHECK(r.t.begin(FROM_VOICE, 1, 5000, true, 300, 20, 16, 0xFFFFFF00u));   // (the clock wraps meanwhile)
  CHECK(!r.t.due(0xFFFFFF00u + 5900)); CHECK(r.t.due(0xFFFFFF00u + 6000));
}

TEST(two_tasks_cannot_mix_recordings) {
  Rec r(600, true); std::mutex lock; std::atomic<bool> quit{false}; std::atomic<int> bad{0}, sent{0};
  std::thread voice([&] {
    int16_t v = 100; std::vector<int16_t> b(100);
    while (!quit) {
      v = v == 100 ? 8000 : 100;
      { std::lock_guard<std::mutex> g(lock); if (!r.t.begin(FROM_VOICE, 2, 10500, false, 0, 20, 16, 0)) continue; }
      for (auto &x : b) x = v;
      for (int i = 0; i < 7; i++) { std::lock_guard<std::mutex> g(lock); r.t.feed(FROM_VOICE, b.data(), 100, 0, -1); }
    }
  });
  while (sent < 3000) {
    TalkResult res; bool got = false;
    { std::lock_guard<std::mutex> g(lock); if (r.t.due(0)) got = r.t.take(&res); }
    if (!got) { std::this_thread::yield(); continue; }
    for (size_t i = 1; i < res.len; i++) if (res.data[i] != res.data[0]) { bad++; break; }
    std::lock_guard<std::mutex> g(lock); r.t.sent(); sent++;
  }
  quit = true; voice.join();
  CHECK(bad == 0);
}

TEST(voice_goes_through_its_life) {
  VoiceLife v;
  CHECK(!v.on()); CHECK(!v.stop()); CHECK(!v.listen()); CHECK(!v.clear());
  CHECK(v.start()); CHECK(!v.start()); CHECK(!v.listen()); CHECK(v.on() && v.working());
  CHECK(v.ready()); CHECK(v.listen()); CHECK(!v.parked());
  CHECK(v.pause()); CHECK(!v.listen());                    // not before the task has let go of the microphone
  CHECK(v.parked()); CHECK(v.on() && !v.working());
  CHECK(v.listen()); CHECK(v.stop()); CHECK(!v.on() && !v.over()); CHECK(!v.start());
  v.exited(); CHECK(v.now() == VOICE_ENDED); CHECK(v.clear()); CHECK(v.start());
}

TEST(voice_stopped_while_starting_or_paused) {
  VoiceLife v;
  v.start(); CHECK(v.stop()); CHECK(!v.ready()); v.exited(); CHECK(v.now() == VOICE_ENDED); v.clear();
  v.start(); v.ready(); v.listen(); v.pause(); CHECK(v.stop()); CHECK(!v.parked()); v.exited(); CHECK(v.clear());
  v.start(); v.exited(); CHECK(v.now() == VOICE_FAILED); CHECK(v.over()); CHECK(v.clear()); CHECK(!v.on());
}
