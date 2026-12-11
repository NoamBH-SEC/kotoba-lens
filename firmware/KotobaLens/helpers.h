// Small helper functions with no hardware code, so they can be tested on a PC.
#pragma once
#include <stdint.h>
#include <stddef.h>
#include <string.h>

// ---- Change detection --------------------------------------------------
// RGB565 pixels (2 bytes each, high byte first) -> 0-255 brightness.
static void rgb565ToGray(const uint8_t *px, size_t count, uint8_t *out) {
  for (size_t i = 0; i < count; i++) {
    uint16_t v = (px[2 * i] << 8) | px[2 * i + 1];
    uint32_t r = ((v >> 11) & 31) << 3, g = ((v >> 5) & 63) << 2, b = (v & 31) << 3;
    out[i] = (uint8_t)((r * 77 + g * 150 + b * 29) >> 8);
  }
}

// Average brightness difference between two small images (0 = identical).
static uint32_t meanAbsDiff(const uint8_t *a, const uint8_t *b, size_t n) {
  if (n == 0) return 0;
  uint64_t s = 0;
  for (size_t i = 0; i < n; i++) s += (a[i] > b[i]) ? a[i] - b[i] : b[i] - a[i];
  return (uint32_t)(s / n);
}

// ---- CRC-32 (the same as java.util.zip.CRC32 in the app) ----------------
static uint32_t crc32Update(uint32_t crc, const uint8_t *d, size_t n) {
  crc = ~crc;
  for (size_t i = 0; i < n; i++) {
    crc ^= d[i];
    for (int k = 0; k < 8; k++) crc = (crc >> 1) ^ (0xEDB88320u & (0u - (crc & 1u)));
  }
  return ~crc;
}

// ---- G.711 mu-law: halves the size of audio sent over Bluetooth ---------
static uint8_t muLawEncode(int16_t pcm) {
  const int BIAS = 0x84, CLIP = 32635;
  int sign = (pcm >> 8) & 0x80;
  int s = sign ? -(int)pcm : pcm;
  if (s > CLIP) s = CLIP;
  s += BIAS;
  int exponent = 7;
  for (int mask = 0x4000; (s & mask) == 0 && exponent > 0; mask >>= 1) exponent--;
  int mantissa = (s >> (exponent + 3)) & 0x0F;
  return (uint8_t)~(sign | (exponent << 4) | mantissa);
}

static int16_t muLawDecode(uint8_t u) {
  u = ~u;
  int sign = u & 0x80, exponent = (u >> 4) & 0x07, mantissa = u & 0x0F;
  int s = ((mantissa << 3) + 0x84) << exponent;
  s -= 0x84;
  return (int16_t)(sign ? -s : s);
}

// ---- Little-endian helpers ---------------------------------------------
static void put32(uint8_t *p, uint32_t v) { p[0] = v; p[1] = v >> 8; p[2] = v >> 16; p[3] = v >> 24; }
static void put16(uint8_t *p, uint16_t v) { p[0] = v; p[1] = v >> 8; }
static uint32_t get32(const uint8_t *p) { return p[0] | (p[1] << 8) | (p[2] << 16) | ((uint32_t)p[3] << 24); }
static uint16_t get16(const uint8_t *p) { return p[0] | (p[1] << 8); }

// ---- Battery: LiPo voltage (mV) -> rough percentage ----------------------
static uint8_t batteryPercent(uint32_t mv) {
  static const uint16_t v[] = {3300, 3500, 3600, 3700, 3750, 3800, 3850, 3900, 4000, 4100, 4200};
  static const uint8_t  p[] = {   0,    5,   10,   20,   30,   40,   50,   60,   75,   90,  100};
  if (mv <= v[0]) return 0;
  for (int i = 1; i < 11; i++)
    if (mv <= v[i]) return p[i - 1] + (uint8_t)((uint32_t)(p[i] - p[i - 1]) * (mv - v[i - 1]) / (v[i] - v[i - 1]));
  return 100;
}

// ---- Tiny JSON readers for the settings the phone sends ------------------
// Finds "key": and returns the number after it, or def if it isn't there.
static float jsonNum(const char *js, const char *key, float def) {
  char pat[40];
  size_t k = strlen(key);
  if (k + 3 > sizeof(pat)) return def;
  pat[0] = '"'; memcpy(pat + 1, key, k); pat[k + 1] = '"'; pat[k + 2] = 0;
  const char *p = strstr(js, pat);
  if (!p) return def;
  p += k + 2;
  while (*p == ' ' || *p == ':') p++;
  if (!((*p >= '0' && *p <= '9') || *p == '-' || *p == '.')) return def;
  // simple decimal parser (no libc locale surprises)
  float sign = 1, v = 0, scale = 0;
  if (*p == '-') { sign = -1; p++; }
  for (; (*p >= '0' && *p <= '9') || *p == '.'; p++) {
    if (*p == '.') { scale = 1; continue; }
    v = v * 10 + (*p - '0');
    if (scale) scale *= 10;
  }
  return sign * (scale ? v / scale : v);
}

static bool jsonBool(const char *js, const char *key, bool def) {
  char pat[40];
  size_t k = strlen(key);
  if (k + 3 > sizeof(pat)) return def;
  pat[0] = '"'; memcpy(pat + 1, key, k); pat[k + 1] = '"'; pat[k + 2] = 0;
  const char *p = strstr(js, pat);
  if (!p) return def;
  p += k + 2;
  while (*p == ' ' || *p == ':') p++;
  if (strncmp(p, "true", 4) == 0) return true;
  if (strncmp(p, "false", 5) == 0) return false;
  return def;
}
