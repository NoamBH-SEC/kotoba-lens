// clip_stream.h: requests, and what is sent of a recording that is being watched.
#include "test.h"
#include <strings.h>
#include <string>
#include <vector>
#include "../KotobaLens/clip_stream.h"

TEST(request_arguments) {
  const char *r = "GET /play?k=ab12&p=%2Fvideo%2FV_1.avi&s=125&n=3 HTTP/1.1\r\nHost: x\r\nrange: bytes=5-9\r\n\r\n";
  char o[32];
  CHECK(askIs(r, "/play")); CHECK(!askIs(r, "/file")); CHECK(!askIs(r, "/pla"));
  CHECK(askArg(r, "k", o, sizeof o)); CHECK(std::string(o) == "ab12");
  CHECK(askArg(r, "p", o, sizeof o)); CHECK(std::string(o) == "%2Fvideo%2FV_1.avi");
  CHECK(askArg(r, "n", o, sizeof o)); CHECK(std::string(o) == "3");
  CHECK(!askArg(r, "x", o, sizeof o)); CHECK(!askArg(r, "p", o, 5)); CHECK(!askArg("GET /file HTTP/1.1\r\nA: ?k=1", "k", o, sizeof o));
  CHECK(askRange(r, o, sizeof o)); CHECK(std::string(o) == "bytes=5-9");
  CHECK(!askRange("GET / HTTP/1.1\r\nHost: Range: x\r\n\r\n", o, sizeof o));
}

namespace {
// A recording like the clip's: [n] pictures at 25 a second (every 10th missing), sound in 4096-byte pieces
struct File { std::vector<uint8_t> b; };
File make(int n) {
  std::vector<uint8_t> movi, idx; uint32_t slots = 0, sound = 0, count = 0;
  auto add = [&](bool video, const std::vector<uint8_t> &d) {
    uint8_t h[8], e[16];
    memcpy(h, video ? "00dc" : "01wb", 4); aviPut32(h + 4, d.size());
    aviIndexEntry(e, video, 4 + movi.size(), d.size());
    movi.insert(movi.end(), h, h + 8); movi.insert(movi.end(), d.begin(), d.end()); if (d.size() & 1) movi.push_back(0);
    idx.insert(idx.end(), e, e + 16); count++;
  };
  for (int i = 0; i < n; i++) {
    add(true, i % 10 == 9 ? std::vector<uint8_t>() : std::vector<uint8_t>(301 + i % 7, (uint8_t)i)); slots++;
    while (sound + 4096 <= (uint32_t)(i + 1) * 1280) {
      std::vector<uint8_t> s(4096); for (int k = 0; k < 2048; k++) { uint16_t v = (uint16_t)((sound / 2 + k) & 0x7FFF); s[2 * k] = v; s[2 * k + 1] = v >> 8; }
      add(false, s); sound += 4096;
    }
  }
  AviInfo a = {}; a.width = 960; a.height = 540; a.videoSlots = slots; a.rate = 25; a.scale = 1; a.audioBytes = sound; a.moviBytes = movi.size(); a.indexEntries = count;
  File f; f.b.resize(AVI_HDR_LEN); aviBuildHeader(f.b.data(), a);
  f.b.insert(f.b.end(), movi.begin(), movi.end());
  uint8_t t[8]; memcpy(t, "idx1", 4); aviPut32(t + 4, idx.size()); f.b.insert(f.b.end(), t, t + 8); f.b.insert(f.b.end(), idx.begin(), idx.end());
  return f;
}
struct Got { int slots = 0, pictures = 0; int first = -1; std::vector<int> which; std::vector<uint8_t> sound; };
Got watch(const File &f, uint32_t from, int step, uint32_t count = 0, WatchPlan::Mark *mark = nullptr) {
  WatchPlan p; Got g;
  CHECK(p.begin(f.b.data(), f.b.size(), from, count, step));
  uint32_t i = 0;
  if (mark && p.canSkipTo(*mark)) { p.skipTo(*mark); i = mark->entry; }
  for (; i < p.entries && !p.done(); i++) {
    WatchPlan::Send s;
    CHECK(p.next(f.b.data() + p.idxPos + i * 16, &s));
    if (!s.any) continue;
    if (!memcmp(s.head, "00dc", 4)) { if (s.len) { g.pictures++; g.which.push_back(f.b[s.at]); if (g.first < 0) g.first = f.b[s.at]; } g.slots++; }
    else g.sound.insert(g.sound.end(), f.b.begin() + s.at, f.b.begin() + s.at + s.len);
  }
  if (mark && p.marked) *mark = p.mark;
  return g;
}
}

TEST(watching_everything_sends_everything) {
  File f = make(200); Got g = watch(f, 0, 1);
  CHECK_EQ(g.slots, 200); CHECK_EQ(g.pictures, 180); CHECK_EQ(g.first, 0); CHECK_EQ(g.sound.size() / 4096, (size_t)62);
}

TEST(skipping_pictures_keeps_the_time_and_the_sound) {
  File f = make(200); Got a = watch(f, 0, 1), g = watch(f, 0, 3);
  CHECK_EQ(g.slots, 200); CHECK(g.pictures >= 60 && g.pictures <= 67); CHECK(g.sound == a.sound);
  for (size_t i = 1; i < g.which.size(); i++) CHECK(g.which[i] - g.which[i - 1] >= 3 && g.which[i] - g.which[i - 1] <= 4);
}

TEST(starting_in_the_middle_starts_sound_and_picture_together) {
  File f = make(250); Got g = watch(f, 100, 2);                 // picture 100 = 4 s = sound sample 64000
  CHECK_EQ(g.first, 100); CHECK_EQ(g.slots, 150);
  CHECK(g.sound.size() > 4); CHECK_EQ(g.sound[0] | g.sound[1] << 8, 64000 & 0x7FFF);
  CHECK_EQ(watch(f, 1000000, 1).slots, 0); CHECK_EQ(watch(f, 0xFFFFFFFF, 1, 48).slots, 0);
}

TEST(pieces_fetched_separately_join_up) {
  File f = make(250); Got all = watch(f, 0, 1); Got sum;
  for (uint32_t from = 0; from < 250; from += 48) {
    Got g = watch(f, from, 1, 48);
    CHECK_EQ(g.slots, from + 48 <= 250 ? 48 : 250 - (int)from);
    if (from + 96 <= 250) CHECK_EQ(g.sound.size(), (size_t)48 * 1280);
    sum.which.insert(sum.which.end(), g.which.begin(), g.which.end()); sum.sound.insert(sum.sound.end(), g.sound.begin(), g.sound.end());
  }
  CHECK(sum.which == all.which); CHECK(sum.sound == all.sound);
  // The same from where the last piece began, instead of from the start of the index; and jumping back
  WatchPlan::Mark m; Got again;
  for (uint32_t from = 0; from < 250; from += 48) {
    Got g = watch(f, from, 1, 48, &m);
    if (from) CHECK(m.entry > from / 2);
    again.which.insert(again.which.end(), g.which.begin(), g.which.end()); again.sound.insert(again.sound.end(), g.sound.begin(), g.sound.end());
  }
  CHECK(again.which == all.which); CHECK(again.sound == all.sound);
  CHECK(watch(f, 48, 1, 48, &m).which == watch(f, 48, 1, 48).which);
}

TEST(files_without_a_good_index_are_refused) {
  File f = make(50); WatchPlan p; WatchPlan::Send s;
  CHECK(!p.begin(f.b.data(), AVI_HDR_LEN + 100, 0, 48, 1));
  std::vector<uint8_t> z(AVI_HDR_LEN, 0); CHECK(!p.begin(z.data(), 100000, 0, 48, 1));
  CHECK(p.begin(f.b.data(), f.b.size(), 0, 48, 1));
  uint8_t e[16]; aviIndexEntry(e, true, 0xFFFFFF00u, 500); CHECK(!p.next(e, &s));
  aviIndexEntry(e, true, 4, 0x7FFFFFFF); CHECK(!p.next(e, &s));
  memcpy(e, "junk", 4); CHECK(!p.next(e, &s));
}
