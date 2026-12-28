#include "test.h"
#include "../KotobaLens/only_mode.h"

TEST(only_mode_stays_while_used_and_ends_when_idle) {
  OnlyMode m; m.begin(1000);
  CHECK_EQ(m.step(1500, false, false, false, false), OnlyMode::STAY);
  CHECK_EQ(m.step(3000, true, false, false, false), OnlyMode::JOINED);
  uint32_t t = 3000;
  for (int i = 0; i < 1000; i++) { t += 5000; CHECK_EQ(m.step(t, true, true, false, false), OnlyMode::STAY); }   // (an hour and more)
  CHECK_EQ(m.step(t + OnlyMode::IDLE_MS, true, false, false, false), OnlyMode::STAY);
  CHECK_EQ(m.step(t + OnlyMode::IDLE_MS + 1, true, false, false, false), OnlyMode::IDLE);
}

TEST(only_mode_gives_up_joining) {
  OnlyMode m; m.begin(0);
  CHECK_EQ(m.step(OnlyMode::ANY_WAY_MS + 1, false, false, false, false), OnlyMode::TRY_ANY);
  CHECK_EQ(m.step(OnlyMode::ANY_WAY_MS + 2, false, false, false, false), OnlyMode::STAY);      // (tried once)
  CHECK_EQ(m.step(OnlyMode::JOIN_MS + 1, false, false, false, false), OnlyMode::NO_WIFI);
}

TEST(only_mode_outlives_a_short_drop_but_not_a_long_one) {
  OnlyMode m; m.begin(0);
  m.step(2000, true, false, false, false);
  CHECK_EQ(m.step(10000, false, false, false, false), OnlyMode::STAY);
  CHECK_EQ(m.step(20000, true, true, false, false), OnlyMode::STAY);
  CHECK_EQ(m.step(21000, false, true, false, false), OnlyMode::STAY);
  CHECK_EQ(m.step(21000 + OnlyMode::LOST_MS + 1, false, true, false, false), OnlyMode::LOST);
}

TEST(only_mode_ends_when_told_even_before_joining_and_across_the_clock_wrap) {
  OnlyMode m; m.begin(0);
  CHECK_EQ(m.step(10, false, false, false, true), OnlyMode::BUTTON);
  CHECK_EQ(m.step(10, false, false, true, false), OnlyMode::DONE);
  uint32_t t = 0xFFFFFF00u;
  m.begin(t);
  CHECK_EQ(m.step(t + 0x50, true, false, false, false), OnlyMode::JOINED);
  CHECK_EQ(m.step(t + 0x200, true, false, false, false), OnlyMode::STAY);
}
