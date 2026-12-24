// CMD_SET_CONFIG: the clip must reject bad settings as a whole and never apply part of them.
#include "test.h"
#include <string>
#include "../KotobaLens/config_parse.h"

static bool read(const char *js, CfgDoc &d, char *err = nullptr, size_t maxLen = 639) {
  static char e[160];
  return cfgReadSettings((const uint8_t *)js, strlen(js), maxLen, &d, err ? err : e, sizeof e);
}

// What the app sends today (Settings.clipConfigJson)
static const char *APP_JSON =
  "{\"checkSec\":4,\"minGapSec\":20,\"maxQuietSec\":180,\"threshold\":14,\"auto\":true,\"camSleep\":true,"
  "\"restMin\":5,\"restCheckMin\":10,\"volume\":0.30000001192092896,\"speaker\":false,\"divider\":false,"
  "\"burst\":false,\"sdQueue\":true,\"awayMin\":30,\"vq\":10,\"vdim\":true,\"vseg\":10,\"voice\":false,\"nvad\":false,\"ww\":0,"
  "\"vres\":7,\"vhz\":50,\"vexp\":1,\"vpic\":true,\"vflip\":false,\"hmirror\":false,\"epoch\":1765900000}";

TEST(config_valid_app_document) {
  static CfgDoc d;
  CHECK(read(APP_JSON, d));
  CHECK(strlen(APP_JSON) < 480);            // (it also has to fit one Bluetooth message)
  CHECK_EQ(cfgU8(d, "vexp", 0), 1); CHECK_EQ(cfgU8(d, "vhz", 0), 50); CHECK(cfgB(d, "vpic", false));
  CHECK_EQ(cfgU16(d, "checkSec", 0), 4);
  CHECK_EQ(cfgU8(d, "threshold", 0), 14);
  CHECK(cfgB(d, "auto", false));
  CHECK(cfgF(d, "volume", 0) > 0.29f && cfgF(d, "volume", 0) < 0.31f);
  CHECK_EQ(cfgU32(d, "epoch", 0), 1765900000u);
}

TEST(config_missing_fields_keep_current) {
  static CfgDoc d;
  CHECK(read("{\"checkSec\":9}", d));
  CHECK_EQ(cfgU16(d, "checkSec", 4), 9);
  CHECK_EQ(cfgU16(d, "minGapSec", 20), 20);       // not sent: current value kept
  CHECK(cfgB(d, "auto", true));
  CHECK(read("{}", d));
  CHECK(read("  { }  ", d));
}

TEST(config_empty_and_malformed) {
  static CfgDoc d;
  const char *bad[] = {"", " ", "[]", "null", "{", "}", "{\"a\"}", "{\"a\":}", "{\"a\":1,}", "{\"a\":1 \"b\":2}",
                       "{\"a\":01}", "{\"a\":1.}", "{\"a\":-}", "{\"a\":tru}", "{\"a\":\"x}", "{\"a\":1}x",
                       "{a:1}", "{\"a\":1}{\"b\":2}", "{\"a\":\"\\q\"}", "{\"a\":[1,2}", "{\"a\":{\"b\":{\"c\":{\"d\":{\"e\":1}}}}}"};
  for (const char *js : bad) {
    bool ok = read(js, d);
    if (ok) printf("  accepted: %s\n", js);
    CHECK(!ok);
  }
}

TEST(config_zero_byte_rejected) {
  static CfgDoc d;
  char e[160];
  const uint8_t js[] = {'{', '"', 'a', '"', ':', '1', 0, '}'};
  CHECK(!cfgReadSettings(js, sizeof js, 399, &d, e, sizeof e));
}

TEST(config_oversized_rejected_not_truncated) {
  static CfgDoc d;
  std::string js = "{\"checkSec\":5,\"pad\":\"" + std::string(400, 'x') + "\"}";
  char e[160];
  CHECK(!cfgReadSettings((const uint8_t *)js.data(), js.size(), 399, &d, e, sizeof e));
  CHECK(strstr(e, "too long") != nullptr);
  // A document that would have been "valid" if cut at 399 bytes is still rejected
  std::string cut = "{\"checkSec\":5" + std::string(390, ' ') + ",\"threshold\":999}";
  CHECK(!cfgReadSettings((const uint8_t *)cut.data(), cut.size(), 399, &d, e, sizeof e));
}

TEST(config_negative_values_rejected) {
  static CfgDoc d;
  CHECK(!read("{\"checkSec\":-1}", d));
  CHECK(!read("{\"threshold\":-5}", d));
  CHECK(!read("{\"volume\":-0.1}", d));
  CHECK(!read("{\"epoch\":-1}", d));
}

TEST(config_uint8_and_uint16_limits) {
  static CfgDoc d;
  CHECK(read("{\"threshold\":255}", d));
  CHECK(!read("{\"threshold\":256}", d));         // would wrap to 0 as uint8_t
  CHECK(read("{\"maxQuietSec\":65535}", d));
  CHECK(!read("{\"maxQuietSec\":65536}", d));     // would wrap to 0 as uint16_t
  CHECK(!read("{\"checkSec\":70000}", d));
  CHECK(!read("{\"checkSec\":0}", d));            // below the minimum
  CHECK(!read("{\"vq\":5}", d));
  CHECK(!read("{\"vq\":31}", d));
  CHECK(!read("{\"vres\":9}", d));
  CHECK(!read("{\"vseg\":0}", d));
  CHECK(!read("{\"volume\":1.5}", d));
  CHECK(read("{\"epoch\":4294967295}", d));
  CHECK(!read("{\"epoch\":4294967296}", d));
  CHECK(!read("{\"checkSec\":1e300}", d));
  CHECK(!read("{\"checkSec\":12345678901234567890}", d));
}

TEST(config_wrong_types_rejected) {
  static CfgDoc d;
  CHECK(!read("{\"checkSec\":\"5\"}", d));
  CHECK(!read("{\"checkSec\":true}", d));
  CHECK(!read("{\"checkSec\":null}", d));
  CHECK(!read("{\"checkSec\":2.5}", d));          // whole numbers only
  CHECK(read("{\"checkSec\":2.0}", d));
  CHECK(!read("{\"auto\":1}", d));
  CHECK(!read("{\"auto\":\"true\"}", d));
  CHECK(!read("{\"voice\":null}", d));
}

TEST(config_duplicate_key_rejected) {
  static CfgDoc d;
  CHECK(!read("{\"checkSec\":5,\"checkSec\":6}", d));
}

TEST(config_unknown_and_nested_fields_ignored) {
  static CfgDoc d;
  CHECK(read("{\"checkSec\":5,\"futureSetting\":{\"a\":[1,2,{\"b\":null}]},\"name\":\"\\u00e9\\n\"}", d));
  CHECK_EQ(cfgU16(d, "checkSec", 0), 5);
  CHECK(read("{\"aVeryLongSettingNameThatTheClipDoesNotKnowAbout\":1,\"checkSec\":7}", d));
  CHECK_EQ(cfgU16(d, "checkSec", 0), 7);
}

TEST(config_error_message_names_the_field) {
  static CfgDoc d;
  char e[160];
  CHECK(!read("{\"threshold\":300}", d, e));
  CHECK(strstr(e, "threshold") != nullptr);
}
