// Kotoba Lens clip firmware: keeps Espressif's English text-to-phoneme converter out of the firmware.
//
// MultiNet's library links "flite_g2p" (about 610 KB of code and dictionary) because esp_mn_commands_add() can
// turn plain text into phonemes on the clip. With it the firmware is about 2.56 MB, which doesn't fit the
// 2.375 MB update slots (partitions.csv). The clip gives every command its phonemes itself
// (esp_mn_commands_phoneme_add, Voice.ino), and so do the model's own default commands (fst/commands_en.txt),
// so the converter is never needed. Defining the one function the library asks for here means the linker
// never pulls in the real one. If anything does call it, it gets an empty string, which MultiNet rejects as a
// command (it is logged), instead of crashing on a null pointer.
#include <stdlib.h>
#include <string.h>

extern "C" char *flite_g2p(const char *graphemes, int map_phonemes) {
  (void)graphemes; (void)map_phonemes;
  char *s = (char *)malloc(1);
  if (s) s[0] = 0;
  return s;
}
