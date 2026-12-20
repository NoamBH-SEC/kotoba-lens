// When an unfinished wireless update is given up (ota_guard.h).
#include "test.h"
#include "../KotobaLens/ota_guard.h"

TEST(ota_nothing_to_do_when_no_update) {
  CHECK_EQ(otaShouldGiveUp(false, true, 1000000, 0), OTA_KEEP);
}

TEST(ota_given_up_when_phone_disconnects) {
  CHECK_EQ(otaShouldGiveUp(true, true, 1000, 999), OTA_GIVE_UP_DISCONNECTED);
}

TEST(ota_kept_while_chunks_arrive) {
  CHECK_EQ(otaShouldGiveUp(true, false, 70000, 20000), OTA_KEEP);
  CHECK_EQ(otaShouldGiveUp(true, false, 20000 + OTA_IDLE_MS, 20000), OTA_KEEP);   // exactly the limit: still kept
}

TEST(ota_given_up_when_idle) {
  CHECK_EQ(otaShouldGiveUp(true, false, 20001 + OTA_IDLE_MS, 20000), OTA_GIVE_UP_IDLE);
}

TEST(ota_idle_check_survives_millis_wrap) {
  uint32_t last = 0xFFFFFF00u;                 // just before millis() wraps
  CHECK_EQ(otaShouldGiveUp(true, false, 0x00000100u, last), OTA_KEEP);                  // 512 ms later
  CHECK_EQ(otaShouldGiveUp(true, false, last + OTA_IDLE_MS + 1, last), OTA_GIVE_UP_IDLE);
}
