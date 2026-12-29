#include "test.h"
#include "../KotobaLens/push_room.h"

TEST(push_room_grows_slowly_and_shrinks_at_once) {
  PushRoom r;
  int first = r.each(60000, 4, false);
  CHECK(first <= 5);                                             // (no burst before the memory it takes has been seen)
  int n = 0;
  for (int i = 0; i < 100; i++) n = r.each(60000, 4, false);
  CHECK_EQ(n, PushRoom::MOST / 4);
  CHECK(r.each(25000, 4, false) < n);
  CHECK(r.each(10000, 4, false) * 4 <= 8);
}

TEST(push_room_is_no_more_than_usual_during_a_recording) {
  PushRoom r;
  for (int i = 0; i < 100; i++) r.each(90000, 4, false);
  for (int i = 0; i < 100; i++) CHECK(r.each(90000, 4, true) * 4 <= PushRoom::USUAL);
}

TEST(push_room_always_lets_a_connection_go_on) {
  PushRoom r;
  for (int c = 0; c < 6; c++) for (size_t f = 0; f < 90000; f += 1000) CHECK(r.each(f, c, false) >= 2);
}

TEST(push_room_takes_more_with_bluetooth_off_but_still_gives_way) {
  PushRoom r;
  for (int i = 0; i < 100; i++) r.each(100000, 4, false, true);
  CHECK_EQ(r.all, PushRoom::ALONE);
  PushRoom s;
  for (int i = 0; i < 100; i++) s.each(50000, 4, false, true);
  CHECK_EQ(s.all, PushRoom::MOST);                               // (not much to spare: no more than with Bluetooth on)
  CHECK(r.each(25000, 4, false, true) * 4 < PushRoom::ALONE);
  CHECK(r.each(10000, 4, false, true) * 4 <= 8);
  PushRoom n;
  for (int i = 0; i < 100; i++) n.each(100000, 4, false);
  CHECK_EQ(n.all, PushRoom::MOST);
}
