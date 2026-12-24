// card_path.h: what the card explorer may ask for.
#include "test.h"
#include <string>
#include "../KotobaLens/card_path.h"

static std::string path(const char *enc) { char o[CARD_PATH_MAX + 1]; return cardPath(enc, o, sizeof o) ? o : "refused"; }

TEST(ordinary_card_paths_are_decoded) {
  CHECK(path("/") == "/");
  CHECK(path("%2F") == "/");
  CHECK(path("%2Fvideo%2FV_1766.avi") == "/video/V_1766.avi");
  CHECK(path("/My%20Files/caf%C3%A9.txt") == "/My Files/caf\xC3\xA9.txt");
  CHECK(path("/a..b/.hidden") == "/a..b/.hidden");
}

TEST(paths_that_leave_the_card_or_are_malformed_are_refused) {
  for (const char *p : {"", "video", "/..", "/video/..", "/video/../kotoba", "/%2e%2e/x", "/./x", "//x", "/x/", "/x//y",
                        "/x%", "/x%2", "/x%zz", "/x%00y", "/x%0Ay", "/a%5Cb", "/a:b", "/a%22b", "/kotoba./x", "/x%20"}) CHECK(path(p) == "refused");
  CHECK(path(("/" + std::string(CARD_PATH_MAX - 1, 'a')).c_str()) != "refused");
  CHECK(path(("/" + std::string(CARD_PATH_MAX, 'a')).c_str()) == "refused");
}

TEST(names_are_safe_in_json) {
  char o[16];
  CHECK(jsonName("a\"b\\c\n", o, sizeof o)); CHECK(std::string(o) == "a\\\"b\\\\c?");
  CHECK(!jsonName("aaaaaaaaaaaaaaaa", o, sizeof o));
  CHECK(jsonName("aaaaaaaaaaaaaaa", o, sizeof o));
  CHECK(!jsonName("aaaaaaaaaaaaaa\"", o, sizeof o));
}

TEST(byte_ranges) {
  uint32_t a = 9, b = 9;
  CHECK(byteRange("bytes=0-", 100, &a, &b)); CHECK(a == 0 && b == 99);
  CHECK(byteRange("bytes=10-19", 100, &a, &b)); CHECK(a == 10 && b == 19);
  CHECK(byteRange("bytes=10-500", 100, &a, &b)); CHECK(a == 10 && b == 99);
  CHECK(byteRange("bytes=4000000000-", 4294967295u, &a, &b)); CHECK(a == 4000000000u && b == 4294967294u);
  for (const char *h : {"", "bytes=", "bytes=-5", "bytes=100-", "bytes=20-10", "bytes=1-2,4-5", "bytes=x-", "bytes=99999999999-", "items=1-"})
    CHECK(!byteRange(h, 100, &a, &b));
  CHECK(!byteRange("bytes=0-", 0, &a, &b));
}
