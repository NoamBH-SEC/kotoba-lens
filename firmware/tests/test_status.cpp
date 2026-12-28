#include "test.h"
#include "../KotobaLens/status_json.h"

static StatusInfo longest() {
  StatusInfo s = {};
  s.proto = 99; s.fw = "255.255.65535-test99"; s.bat = 100; s.mv = 4294; s.queued = 65535;
  s.wifi = "no network saved"; s.ip = "255.255.255.255"; s.tok = "0123456789abcdef";   // (they can't all be this long at once)
  s.vid = "rec+live"; s.vs = 86400; s.vf = 9999; s.vd = 4294967; s.vw = 65535; s.vh = 65535; s.vq = 255; s.vseg = 65535;
  s.vfree = 99999999; s.vcam = "OV5640-ish"; s.pk = "0123456789abcdef"; s.vc = 255; s.vv = 255; s.ww = 255;
  return s;                                                                          // (all bools "false", the longer word)
}

TEST(longest_status_fits_one_packet) {
  char js[STATUS_JSON_MAX];
  int k = statusJson(js, sizeof js, longest());
  printf("  longest status: %d of %d bytes\n", k, STATUS_PACKET_MAX - 1);
  CHECK(k > 0 && k < STATUS_PACKET_MAX);
  CHECK_EQ((int)strlen(js), k);
  CHECK(js[0] == '{' && js[k - 1] == '}');
}

TEST(status_leaves_out_what_is_off) {
  char js[STATUS_JSON_MAX];
  StatusInfo s = longest(); s.vv = 0; s.ww = 0;
  statusJson(js, sizeof js, s);
  CHECK(!strstr(js, "\"vv\"") && !strstr(js, "\"ww\"") && strstr(js, "\"vc\":255}"));
}

TEST(status_never_overruns) {
  char js[64];
  for (int i = 0; i < 64; i++) js[i] = 0x55;
  statusJson(js, 40, longest());
  CHECK(js[39] == 0); CHECK(js[40] == 0x55);
}
