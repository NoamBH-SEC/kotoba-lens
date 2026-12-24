// cam_timing.h: lamp flicker, exposure limits, and quality while the card is behind.
#include "test.h"
#include "../KotobaLens/cam_timing.h"

TEST(a_lamp_flash_in_rows) {
  // From the datasheet's formula (rows a second / 100 or / 120) at 50 MHz
  CHECK_EQ(camRowsPerFlash(2172, 50), 230); CHECK_EQ(camRowsPerFlash(2172, 60), 192);
  CHECK_EQ(camRowsPerFlash(2300, 50), 217); CHECK_EQ(camRowsPerFlash(2300, 60), 181);
  CHECK_EQ(camRowsPerFlash(1604, 50), 312); CHECK_EQ(camRowsPerFlash(1604, 60), 260);
}

TEST(the_exposure_stays_in_whole_flashes_inside_a_picture) {
  CamExposure e = camExposure(2172, 662, 50, LIGHT_NORMAL, true);
  CHECK_EQ(e.vts, 662); CHECK_EQ(e.maxRows, 656); CHECK_EQ(e.bands50, 2); CHECK_EQ(e.bands60, 3);
  for (uint16_t hts : {1604, 2172, 2300}) for (uint16_t vts : {662, 783, 932, 1039, 1129, 1322}) for (int hz : {50, 60}) for (uint8_t l = 0; l <= LIGHT_MAX; l++) for (bool keep : {false, true}) {
    CamExposure x = camExposure(hts, vts, hz, l, keep);
    CHECK(x.vts >= vts); CHECK(x.bands50 >= 1 && x.bands60 >= 1);
    CHECK((hz == 60 ? x.bands60 * x.step60 : x.bands50 * x.step50) <= x.maxRows);
    if (keep || l != LIGHT_NORMAL) CHECK(x.maxRows < x.vts);
    CHECK(x.maxRows < 4096 && x.step50 < 1024 && x.step60 < 1024);     // what the registers hold
  }
}

TEST(the_light_choice) {
  CamExposure in = camExposure(2172, 662, 50, LIGHT_INDOOR, true);
  CHECK_EQ(in.bands50, 4); CHECK(camFps(2172, in.vts) > 24.5f && camFps(2172, in.vts) < 25.5f);
  in = camExposure(2172, 662, 60, LIGHT_INDOOR, true);
  CHECK_EQ(in.bands60, 4); CHECK(camFps(2172, in.vts) > 29);
  CamExposure a = camExposure(2172, 662, 60, LIGHT_ACTION, true);
  CHECK_EQ(a.maxRows, 192); CHECK_EQ(a.bands60, 1); CHECK_EQ(a.vts, 662);
  CHECK_EQ(camExposure(2172, 662, 50, LIGHT_NORMAL, false).maxRows, 2352);
}

TEST(quality_gives_way_and_comes_back) {
  uint8_t calm = 0, q = 8;
  q = camQuality(q, 8, 50, &calm); CHECK_EQ(q, 11);
  for (int i = 0; i < 20; i++) q = camQuality(q, 8, 90, &calm);
  CHECK_EQ(q, 22);
  int n = 0; while (q > 8 && n < 1000) { q = camQuality(q, 8, 2, &calm); n++; }
  CHECK_EQ(q, 8); CHECK_EQ(n, 14 * 8);
  CHECK_EQ(camQuality(8, 8, 20, &calm), 8);
  CHECK_EQ(camQuality(12, 16, 20, &calm), 16);                          // you chose smaller files meanwhile
  CHECK_EQ(camQuality(28, 28, 80, &calm), 30);
}
