// Small helper functions with no hardware code, so they can be tested on a PC.
#pragma once
#include <stdint.h>
#include <stddef.h>
#include <string.h>
#include <stdio.h>
#include <stdlib.h>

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

// Like meanAbsDiff, but first scales b to a's average brightness, so the camera's exposure or white balance
// drifting (common in dim light, where it keeps adjusting) doesn't count as a change; something moving or a
// different view still does. The scale is limited to 4x either way, so a very dark frame isn't blown up into noise.
static uint32_t meanAbsDiffLevel(const uint8_t *a, const uint8_t *b, size_t n) {
  if (n == 0) return 0;
  uint64_t sa = 0, sb = 0;
  for (size_t i = 0; i < n; i++) { sa += a[i]; sb += b[i]; }
  if (sb == 0) return meanAbsDiff(a, b, n);
  uint32_t k = (uint32_t)((sa * 256 + sb / 2) / sb);    // a's brightness / b's, in 1/256ths
  if (k < 64) k = 64;
  if (k > 1024) k = 1024;
  uint64_t s = 0;
  for (size_t i = 0; i < n; i++) {
    int32_t bb = (int32_t)((b[i] * k + 128) >> 8);
    if (bb > 255) bb = 255;
    int32_t d = (int32_t)a[i] - bb;
    s += d < 0 ? -d : d;
  }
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
// Whole numbers too big for a float (such as the time in seconds).
static uint32_t jsonU32(const char *js, const char *key, uint32_t def) {
  char pat[40];
  snprintf(pat, sizeof pat, "\"%s\"", key);
  const char *p = strstr(js, pat);
  if (!p) return def;
  p += strlen(pat);
  while (*p == ' ' || *p == ':') p++;
  if (*p < '0' || *p > '9') return def;
  return (uint32_t)strtoul(p, nullptr, 10);
}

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

// ---------------------------------------------------------------------
//  SHA-256 (FIPS 180-4), used to check wireless updates.
//  Written out here so it works on every version of the ESP32 core.
// ---------------------------------------------------------------------
static inline uint32_t shaRotr(uint32_t x, int n) { return (x >> n) | (x << (32 - n)); }

static void sha256Block(uint32_t h[8], const uint8_t *p) {
  static const uint32_t k[64] = {
    0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
    0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
    0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
    0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
    0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
    0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
    0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
    0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2};
  uint32_t w[64];
  for (int i = 0; i < 16; i++)
    w[i] = ((uint32_t)p[i*4] << 24) | ((uint32_t)p[i*4+1] << 16) | ((uint32_t)p[i*4+2] << 8) | p[i*4+3];
  for (int i = 16; i < 64; i++) {
    uint32_t s0 = shaRotr(w[i-15], 7) ^ shaRotr(w[i-15], 18) ^ (w[i-15] >> 3);
    uint32_t s1 = shaRotr(w[i-2], 17) ^ shaRotr(w[i-2], 19) ^ (w[i-2] >> 10);
    w[i] = w[i-16] + s0 + w[i-7] + s1;
  }
  uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], hh = h[7];
  for (int i = 0; i < 64; i++) {
    uint32_t t1 = hh + (shaRotr(e, 6) ^ shaRotr(e, 11) ^ shaRotr(e, 25)) + ((e & f) ^ (~e & g)) + k[i] + w[i];
    uint32_t t2 = (shaRotr(a, 2) ^ shaRotr(a, 13) ^ shaRotr(a, 22)) + ((a & b) ^ (a & c) ^ (b & c));
    hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2;
  }
  h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
}

// SHA-256 in pieces (for data too big to hold at once): every piece but the last a multiple of 64 bytes.
struct Sha256Run { uint32_t h[8]; uint64_t len; };
static void sha256Begin(Sha256Run *s) {
  static const uint32_t iv[8] = {0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19};
  memcpy(s->h, iv, sizeof iv); s->len = 0;
}
static void sha256Part(Sha256Run *s, const uint8_t *data, size_t len, bool last, uint8_t out[32]) {
  size_t full = len / 64;
  for (size_t i = 0; i < full; i++) sha256Block(s->h, data + i * 64);
  s->len += len;
  if (!last) return;
  uint8_t tail[128] = {0};
  size_t rest = len - full * 64;
  memcpy(tail, data + full * 64, rest);
  tail[rest] = 0x80;
  size_t tailLen = (rest < 56) ? 64 : 128;
  uint64_t bits = s->len * 8;
  for (int i = 0; i < 8; i++) tail[tailLen - 1 - i] = (uint8_t)(bits >> (8 * i));
  sha256Block(s->h, tail);
  if (tailLen == 128) sha256Block(s->h, tail + 64);
  for (int i = 0; i < 8; i++) {
    out[i*4] = s->h[i] >> 24; out[i*4+1] = s->h[i] >> 16; out[i*4+2] = s->h[i] >> 8; out[i*4+3] = s->h[i];
  }
}

static void sha256(const uint8_t *data, size_t len, uint8_t out[32]) {
  uint32_t h[8] = {0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19};
  size_t full = len / 64;
  for (size_t i = 0; i < full; i++) sha256Block(h, data + i * 64);
  uint8_t tail[128] = {0};
  size_t rest = len - full * 64;
  memcpy(tail, data + full * 64, rest);
  tail[rest] = 0x80;
  size_t tailLen = (rest < 56) ? 64 : 128;
  uint64_t bits = (uint64_t)len * 8;
  for (int i = 0; i < 8; i++) tail[tailLen - 1 - i] = (uint8_t)(bits >> (8 * i));
  sha256Block(h, tail);
  if (tailLen == 128) sha256Block(h, tail + 64);
  for (int i = 0; i < 8; i++) {
    out[i*4] = h[i] >> 24; out[i*4+1] = h[i] >> 16; out[i*4+2] = h[i] >> 8; out[i*4+3] = h[i];
  }
}
