// helpers.h and avi.h: checksums, audio codec, and the AVI header (including damaged headers).
#include "test.h"
#include <string>
#include "../KotobaLens/helpers.h"
#include "../KotobaLens/avi.h"

TEST(crc32_matches_java_crc32) {
  CHECK_EQ(crc32Update(0, (const uint8_t *)"123456789", 9), 0xCBF43926u);
  // in pieces, as the clip sends photos
  uint32_t c = crc32Update(0, (const uint8_t *)"1234", 4);
  CHECK_EQ(crc32Update(c, (const uint8_t *)"56789", 5), 0xCBF43926u);
  CHECK_EQ(crc32Update(0, nullptr, 0), 0u);
}

TEST(time_limits_end_and_stay_ended) {
  CHECK(!limitActive(0, 0));
  CHECK(!limitActive(0x90000000u, 0));                 // no limit set, after 24.8 days: still none
  CHECK(limitActive(1000, 121001));
  CHECK(!limitActive(121001, 121001));
  CHECK(limitActive(0xFFFFFF00u, 0x00000101u));        // across millis() wrapping round
}

// Holding the button while the phone is away: pausing always works, and nothing but your own pause is undone by it.
TEST(a_hold_without_the_phone_pauses) {
  CHECK(awayHoldPauses(false, 0));      // taking photos: pause
  CHECK(awayHoldPauses(false, 2));      // resumed on the clip before: pause again
  CHECK(!awayHoldPauses(true, 1));      // paused on the clip: resume
  CHECK(awayHoldPauses(true, 0));       // paused by the phone, or not capturing: stays paused
}

TEST(an_unconfirmed_card_photo_is_sent_again_less_and_less_often) {
  CHECK_EQ(cardAckWaitMs(0), 60000u);
  CHECK_EQ(cardAckWaitMs(1), 120000u);
  CHECK_EQ(cardAckWaitMs(2), 240000u);
  CHECK_EQ(cardAckWaitMs(3), 300000u);
  CHECK_EQ(cardAckWaitMs(255), 300000u);
}

static std::string hex(const uint8_t *h) { char s[65]; for (int i = 0; i < 32; i++) sprintf(s + 2 * i, "%02x", h[i]); return s; }

TEST(only_the_owner_or_an_open_pairing_window_gets_in) {
  CHECK(pairingAccepts(true, true, false));    // the owner's phone reconnecting
  CHECK(pairingAccepts(true, false, true));    // a new phone while pairing is open
  CHECK(!pairingAccepts(true, false, false));  // a stranger
  CHECK(!pairingAccepts(false, false, false)); // a pairing that stores no bond
  CHECK(!pairingAccepts(false, false, true));
}

TEST(sha256_known_vectors_and_pieces) {
  uint8_t h[32];
  sha256((const uint8_t *)"abc", 3, h);
  CHECK(hex(h) == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  sha256((const uint8_t *)"", 0, h);
  CHECK(hex(h) == "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
  std::string big(1000, 'a');
  uint8_t one[32], parts[32];
  sha256((const uint8_t *)big.data(), big.size(), one);
  Sha256Run r; sha256Begin(&r);
  sha256Part(&r, (const uint8_t *)big.data(), 512, false, parts);
  sha256Part(&r, (const uint8_t *)big.data() + 512, big.size() - 512, true, parts);
  CHECK(memcmp(one, parts, 32) == 0);
}

TEST(mulaw_round_trip_is_close) {
  for (int v = -32768; v <= 32767; v += 97) {
    int16_t d = muLawDecode(muLawEncode((int16_t)v));
    int err = d - v; if (err < 0) err = -err;
    int allowed = (v < 0 ? -v : v) / 16 + 16;
    if (err > allowed) { printf("  %d -> %d\n", v, d); CHECK(err <= allowed); break; }
  }
}

TEST(little_endian_helpers) {
  uint8_t b[4];
  put32(b, 0xA1B2C3D4u); CHECK_EQ(get32(b), 0xA1B2C3D4u); CHECK_EQ(b[0], 0xD4);
  put16(b, 0xBEEF); CHECK_EQ(get16(b), 0xBEEF);
}

TEST(battery_percent_bounds) {
  CHECK_EQ(batteryPercent(0), 0);
  CHECK_EQ(batteryPercent(3300), 0);
  CHECK_EQ(batteryPercent(4200), 100);
  CHECK_EQ(batteryPercent(5000), 100);
  uint8_t last = 0;
  for (uint32_t mv = 3300; mv <= 4200; mv += 10) { uint8_t p = batteryPercent(mv); CHECK(p >= last); last = p; }
}

TEST(change_detection) {
  uint8_t a[100], b[100];
  memset(a, 100, 100); memset(b, 100, 100);
  CHECK_EQ(meanAbsDiff(a, b, 100), 0u);
  memset(b, 50, 100);
  CHECK_EQ(meanAbsDiff(a, b, 100), 50u);
  CHECK_EQ(meanAbsDiffLevel(a, b, 100), 0u);     // only the brightness changed
  CHECK_EQ(meanAbsDiff(a, b, 0), 0u);
  memset(b, 0, 100);
  CHECK(meanAbsDiffLevel(a, b, 100) > 0);        // black frame: no division by zero
}

TEST(avi_header_round_trip) {
  uint8_t h[AVI_HDR_LEN];
  AviInfo a = {};
  a.width = 960; a.height = 540; a.videoSlots = 350; a.rate = 35000; a.scale = 1000;
  a.audioBytes = 320000; a.moviBytes = 5000000; a.indexEntries = 400; a.maxChunk = 60000;
  aviBuildHeader(h, a);
  CHECK(memcmp(h, "RIFF", 4) == 0);
  CHECK(memcmp(h + AVI_HDR_LEN - 4, "movi", 4) == 0);
  CHECK_EQ(get32(h + 4), (uint32_t)(AVI_HDR_LEN - 8 + 5000000 + 8 + 400 * 16));
  uint16_t w, hh; uint32_t slots, rate, scale;
  CHECK(aviReadHeader(h, sizeof h, &w, &hh, &slots, &rate, &scale));
  CHECK_EQ(w, 960); CHECK_EQ(hh, 540); CHECK_EQ(slots, 350u); CHECK_EQ(rate, 35000u); CHECK_EQ(scale, 1000u);
  // JUNK fills exactly up to the movi list
  bool found = false;
  for (int i = 0; i + 8 <= AVI_HDR_LEN; i += 2) if (!memcmp(h + i, "JUNK", 4)) { CHECK_EQ(i + 8 + get32(h + i + 4), (uint32_t)(AVI_HDR_LEN - 12)); found = true; break; }
  CHECK(found);
}

TEST(avi_header_while_recording_has_no_index) {
  uint8_t h[AVI_HDR_LEN];
  AviInfo a = {};
  a.width = 640; a.height = 360; a.rate = 1000000; a.scale = 28700;
  aviBuildHeader(h, a);
  CHECK_EQ(get32(h + 32 + 12), 0u);              // AVIF_HASINDEX not set
}

TEST(avi_damaged_headers_rejected) {
  uint8_t h[AVI_HDR_LEN];
  AviInfo a = {}; a.width = 1; a.height = 1; a.rate = 1; a.scale = 1;
  aviBuildHeader(h, a);
  uint16_t w, hh; uint32_t slots, rate, scale;
  CHECK(!aviReadHeader(h, 0, &w, &hh, &slots, &rate, &scale));
  CHECK(!aviReadHeader(h, 199, &w, &hh, &slots, &rate, &scale));   // a cut-off file
  uint8_t bad[AVI_HDR_LEN]; memcpy(bad, h, sizeof h); memcpy(bad, "RIFX", 4);
  CHECK(!aviReadHeader(bad, sizeof bad, &w, &hh, &slots, &rate, &scale));
  memcpy(bad, h, sizeof h); memcpy(bad + 8, "WAVE", 4);
  CHECK(!aviReadHeader(bad, sizeof bad, &w, &hh, &slots, &rate, &scale));
  uint8_t zeros[AVI_HDR_LEN] = {0};
  CHECK(!aviReadHeader(zeros, sizeof zeros, &w, &hh, &slots, &rate, &scale));
}

TEST(avi_index_entry) {
  uint8_t e[16];
  aviIndexEntry(e, true, 4, 1234);
  CHECK(!memcmp(e, "00dc", 4)); CHECK_EQ(get32(e + 4), 0x10u); CHECK_EQ(get32(e + 8), 4u); CHECK_EQ(get32(e + 12), 1234u);
  aviIndexEntry(e, true, 8, 0);                  // a dropped frame: not a key frame
  CHECK_EQ(get32(e + 4), 0u);
  aviIndexEntry(e, false, 12, 4096);
  CHECK(!memcmp(e, "01wb", 4)); CHECK_EQ(get32(e + 4), 0u);
}
