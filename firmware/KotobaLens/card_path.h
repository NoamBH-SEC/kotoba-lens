// The card explorer's paths ("/video/V_1.avi"), sent by the app percent-encoded, and names written into JSON.
// Plain C++, tested on a computer (firmware/tests).
#pragma once
#include <stdint.h>
#include <stddef.h>
#include <string.h>

#define CARD_PATH_MAX 200      // with every byte percent-encoded it would still have to fit in a 512-byte address

static inline int hexDigit(char c) {
  if (c >= '0' && c <= '9') return c - '0';
  if (c >= 'a' && c <= 'f') return c - 'a' + 10;
  if (c >= 'A' && c <= 'F') return c - 'A' + 10;
  return -1;
}

// Decodes and checks a path. Only a plain path from the card's top folder is accepted: no "." or ".." parts, no
// empty parts, nothing FAT forbids or changes. False if it isn't one.
static inline bool cardPath(const char *enc, char *out, size_t n) {
  size_t o = 0;
  for (size_t i = 0; enc[i]; i++) {
    int c = (unsigned char)enc[i];
    if (c == '%') {
      int a = hexDigit(enc[i + 1]);
      int b = a < 0 ? -1 : hexDigit(enc[i + 2]);
      if (b < 0) return false;
      c = a * 16 + b;
      i += 2;
    }
    if (c < 32 || c == 127 || strchr("\\:*?\"<>|", c)) return false;
    if (o + 1 >= n || o >= CARD_PATH_MAX) return false;
    out[o++] = (char)c;
  }
  out[o] = 0;
  if (out[0] != '/') return false;
  if (o == 1) return true;                                  // the top folder
  for (const char *p = out; *p; ) {                         // each part after a '/'
    const char *s = ++p;
    while (*p && *p != '/') p++;
    size_t len = p - s;
    if (len == 0 || (len == 1 && s[0] == '.') || (len == 2 && s[0] == '.' && s[1] == '.')) return false;
    if (s[len - 1] == '.' || s[len - 1] == ' ') return false;   // FAT drops these: a second name for another file
  }
  return true;
}

// A file name as the inside of a JSON string. False if it doesn't fit (nothing half-written is used then).
static inline bool jsonName(const char *s, char *out, size_t n) {
  size_t o = 0;
  for (; *s; s++) {
    unsigned char c = (unsigned char)*s;
    if (c < 32) c = '?';
    bool esc = c == '"' || c == '\\';
    if (o + (esc ? 2 : 1) >= n) return false;
    if (esc) out[o++] = '\\';
    out[o++] = (char)c;
  }
  out[o] = 0;
  return true;
}

// "bytes=100-" or "bytes=100-199" for a file of [size] bytes. False: not a range that can be given (send it all).
static inline bool byteRange(const char *h, uint32_t size, uint32_t *start, uint32_t *end) {
  if (strncmp(h, "bytes=", 6) != 0) return false;
  h += 6;
  uint64_t v[2] = {0, 0};
  bool given[2] = {false, false};
  for (int k = 0; k < 2; k++) {
    for (; *h >= '0' && *h <= '9'; h++) {
      v[k] = v[k] * 10 + (*h - '0');
      given[k] = true;
      if (v[k] > 0xFFFFFFFFull) return false;
    }
    if (k == 0 && *h++ != '-') return false;
  }
  if (*h || !given[0] || v[0] >= size) return false;
  *start = (uint32_t)v[0];
  *end = given[1] && v[1] < size ? (uint32_t)v[1] : size - 1;
  return *end >= *start;
}
