// For the fast file server (VideoFiles.ino): reading a request, and choosing what to send of a video that is being
// watched. Plain C++, tested on a computer (firmware/tests).
#pragma once
#include <stdint.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>
#include "avi.h"

// "GET /play?k=ab&p=%2Fx HTTP/1.1": the value of one argument, still encoded. False if it isn't there or too long.
static inline bool askArg(const char *req, const char *name, char *out, size_t n) {
  const char *end = strpbrk(req, "\r\n");
  const char *q = strchr(req, '?');
  if (!q || (end && q > end)) return false;
  size_t nl = strlen(name);
  for (const char *p = q + 1;;) {
    size_t len = strcspn(p, "& \r\n");
    if (len > nl && p[nl] == '=' && !strncmp(p, name, nl)) {
      len -= nl + 1;
      if (len >= n) return false;
      memcpy(out, p + nl + 1, len); out[len] = 0;
      return true;
    }
    p += strcspn(p, "& \r\n");
    if (*p != '&') return false;
    p++;
  }
}

static inline bool askIs(const char *req, const char *path) {     // "GET " + path, then '?' or ' '
  size_t n = strlen(path);
  return !strncmp(req, "GET ", 4) && !strncmp(req + 4, path, n) && (req[4 + n] == '?' || req[4 + n] == ' ');
}

// The Range header's value ("bytes=0-99"), any case. False if there is none.
static inline bool askRange(const char *req, char *out, size_t n) {
  for (const char *l = strstr(req, "\r\n"); l; l = strstr(l + 2, "\r\n")) {
    if (strncasecmp(l + 2, "Range:", 6)) continue;
    const char *v = l + 8;
    while (*v == ' ') v++;
    size_t len = strcspn(v, "\r\n");
    if (len >= n) return false;
    memcpy(out, v, len); out[len] = 0;
    return true;
  }
  return false;
}

// Watching a recording: the phone asks for it in short pieces (pictures [from] to [from] + [count], with the sound
// that belongs to them), several at once. This goes through the file's index and says, entry by entry, what to send.
// With [step] 3 only every third picture is sent; the others become "show the last one again", so the timing and
// the sound stay as they are and far less has to go over Wi-Fi.
struct WatchPlan {
  uint32_t idxPos = 0, entries = 0;      // where the index is in the file, and how many entries it has
  struct Send { uint8_t head[8]; uint32_t at, len; bool any; };   // a chunk header, then [len] bytes from [at] (and a pad byte)

  // [h]: the file's first AVI_HDR_LEN bytes. False if this file has no index (a recording cut short) or is damaged.
  bool begin(const uint8_t *h, uint32_t fileSize, uint32_t from, uint32_t count, uint32_t everyNth) {
    uint16_t w, hh; uint32_t slots, rate, scale;
    if (!aviReadHeader(h, AVI_HDR_LEN, &w, &hh, &slots, &rate, &scale) || !rate || !scale) return false;
    const uint8_t *list = h + AVI_HDR_LEN - 12;
    if (memcmp(list, "LIST", 4) || memcmp(list + 8, "movi", 4)) return false;
    auto g32 = [](const uint8_t *p) { return (uint32_t)p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24; };
    uint32_t movi = g32(list + 4);
    uint64_t pos = (uint64_t)AVI_HDR_LEN - 4 + movi + 8;    // past 'idx1' and its size
    if (movi < 4 || pos + 16 > fileSize) return false;
    idxPos = (uint32_t)pos; entries = (fileSize - idxPos) / 16;
    size = fileSize; step = everyNth ? everyNth : 1;
    startSlot = from; endSlot = count && from + count > from ? from + count : 0xFFFFFFFF;
    // The sound of picture n starts at n * scale / rate seconds (the app works it out the same way)
    auto bytesAt = [&](uint32_t s) { uint64_t b = (uint64_t)s * scale * AVI_AUDIO_RATE / rate * 2; return b > 0xFFFFFFFF ? 0xFFFFFFFF : (uint32_t)b; };
    startByte = bytesAt(startSlot); endByte = endSlot == 0xFFFFFFFF ? 0xFFFFFFFF : bytesAt(endSlot);
    slack = rate / scale * 5 + 5;
    seen = 0; slot = 0; sound = 0; sinceSent = 0; sentOne = false; marked = false;
    return true;
  }

  // Everything asked for has been sent (sound can come a little after its pictures; it isn't waited for forever).
  bool done() const { return slot >= endSlot && (sound >= endByte || slot - endSlot > slack); }

  // Where a piece began: the next piece can start looking from there instead of from the start of the index.
  struct Mark { uint32_t entry = 0, slot = 0, sound = 0; };
  Mark mark; bool marked = false;
  bool canSkipTo(const Mark &m) const { return m.entry <= entries && m.slot <= startSlot && m.sound <= startByte; }
  void skipTo(const Mark &m) { seen = m.entry; slot = m.slot; sound = m.sound; }

  // The next index entry. s->any false: nothing to send for it. False: the index is damaged, stop here.
  bool next(const uint8_t *e, Send *s) {
    s->any = false;
    Mark before; before.entry = seen++; before.slot = slot; before.sound = sound;
    uint32_t off = (uint32_t)e[8] | (uint32_t)e[9] << 8 | (uint32_t)e[10] << 16 | (uint32_t)e[11] << 24;
    uint32_t len = (uint32_t)e[12] | (uint32_t)e[13] << 8 | (uint32_t)e[14] << 16 | (uint32_t)e[15] << 24;
    uint64_t at = (uint64_t)AVI_HDR_LEN - 4 + off + 8;      // offsets count from the 'movi' tag, to the chunk's header
    if (len > 4000000 || at + len > size) return false;
    s->at = (uint32_t)at; s->len = len;
    if (!memcmp(e, "00dc", 4)) {
      uint32_t n = slot++;
      if (n < startSlot || n >= endSlot) return true;
      bool send = len && (!sentOne || ++sinceSent >= step);
      if (send) { sentOne = true; sinceSent = 0; }
      else if (!len && sentOne) sinceSent++;
      if (!send) s->len = 0;
      memcpy(s->head, "00dc", 4);
    } else if (!memcmp(e, "01wb", 4)) {
      uint32_t from = sound;
      sound += len;
      if (sound <= startByte || from >= endByte) return true;
      if (sound > endByte) s->len -= sound - endByte;
      if (from < startByte) { s->at += startByte - from; s->len -= startByte - from; }   // begins inside this chunk
      memcpy(s->head, "01wb", 4);
    } else return false;
    aviPut32(s->head + 4, s->len);
    s->any = true;
    if (!marked) { mark = before; marked = true; }
    return true;
  }

 private:
  uint32_t size = 0, step = 1, startSlot = 0, endSlot = 0, startByte = 0, endByte = 0, slack = 0, seen = 0, slot = 0, sound = 0, sinceSent = 0;
  bool sentOne = false;
};
