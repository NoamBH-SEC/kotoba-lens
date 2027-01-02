// Strict reading of the settings JSON the phone sends (CMD_SET_CONFIG). No hardware code, so it is tested on a
// PC (firmware/tests). The whole text is checked before anything is applied: a document that is too long, not
// valid JSON, has a value of the wrong type or a number outside what the clip supports is rejected as a whole,
// with a message for the app's log, and the clip's settings stay exactly as they were.
#pragma once
#include <stdint.h>
#include <stddef.h>
#include <string.h>
#include <stdio.h>

#define CFG_MAX_FIELDS 48
#define CFG_KEY_MAX 24

enum CfgType : uint8_t { CFG_T_NUM, CFG_T_BOOL, CFG_T_STR, CFG_T_NULL, CFG_T_NESTED };

struct CfgField {
  char key[CFG_KEY_MAX];
  CfgType type;
  double num;      // CFG_T_NUM
  bool isInt;      // the number had no fraction or exponent
  bool b;          // CFG_T_BOOL
};

struct CfgDoc {
  CfgField f[CFG_MAX_FIELDS];
  int n;
  const CfgField *find(const char *k) const {
    for (int i = 0; i < n; i++) if (strcmp(f[i].key, k) == 0) return &f[i];
    return nullptr;
  }
  bool has(const char *k) const { return find(k) != nullptr; }
};

// ---- A small, strict JSON reader -----------------------------------------------------------------
struct CfgLexer {
  const char *p, *end;
  int depth;
};

static void cfgWs(CfgLexer &L) {
  while (L.p < L.end && (*L.p == ' ' || *L.p == '\t' || *L.p == '\n' || *L.p == '\r')) L.p++;
}

// A string: copies up to outN-1 characters into out (if given); escapes are checked, \u must have 4 hex digits.
static bool cfgString(CfgLexer &L, char *out, size_t outN, bool *truncated) {
  if (L.p >= L.end || *L.p != '"') return false;
  L.p++;
  size_t o = 0;
  if (truncated) *truncated = false;
  while (L.p < L.end) {
    char c = *L.p++;
    if (c == '"') { if (out) out[o] = 0; return true; }
    if ((unsigned char)c < 0x20) return false;
    if (c == '\\') {
      if (L.p >= L.end) return false;
      char e = *L.p++;
      if (e == 'u') {
        for (int i = 0; i < 4; i++) {
          if (L.p >= L.end) return false;
          char h = *L.p++;
          if (!((h >= '0' && h <= '9') || (h >= 'a' && h <= 'f') || (h >= 'A' && h <= 'F'))) return false;
        }
        c = '?';
      } else if (e == '"' || e == '\\' || e == '/') c = e;
      else if (e == 'b' || e == 'f' || e == 'n' || e == 'r' || e == 't') c = ' ';
      else return false;
    }
    if (out) { if (o + 1 < outN) out[o++] = c; else if (truncated) *truncated = true; }
  }
  return false;
}

static bool cfgNumber(CfgLexer &L, double *v, bool *isInt) {
  bool neg = false;
  if (L.p < L.end && *L.p == '-') { neg = true; L.p++; }
  if (L.p >= L.end || *L.p < '0' || *L.p > '9') return false;
  if (*L.p == '0' && L.p + 1 < L.end && L.p[1] >= '0' && L.p[1] <= '9') return false;   // no leading zeros
  double x = 0;
  int digits = 0;
  while (L.p < L.end && *L.p >= '0' && *L.p <= '9') { x = x * 10 + (*L.p - '0'); L.p++; if (++digits > 15) return false; }
  *isInt = true;
  if (L.p < L.end && *L.p == '.') {
    L.p++;
    *isInt = false;
    if (L.p >= L.end || *L.p < '0' || *L.p > '9') return false;
    double scale = 1;
    int frac = 0;
    // (A float sent as a double has up to 17 decimals, like 0.30000001192092896; digits past 15 add nothing)
    while (L.p < L.end && *L.p >= '0' && *L.p <= '9') {
      if (++frac > 24) return false;
      if (frac <= 15) { scale /= 10; x += (*L.p - '0') * scale; }
      L.p++;
    }
  }
  if (L.p < L.end && (*L.p == 'e' || *L.p == 'E')) {
    L.p++;
    *isInt = false;
    bool eneg = false;
    if (L.p < L.end && (*L.p == '+' || *L.p == '-')) { eneg = *L.p == '-'; L.p++; }
    if (L.p >= L.end || *L.p < '0' || *L.p > '9') return false;
    int e = 0;
    while (L.p < L.end && *L.p >= '0' && *L.p <= '9') { e = e * 10 + (*L.p - '0'); L.p++; if (e > 30) return false; }
    while (e--) x = eneg ? x / 10 : x * 10;
  }
  *v = neg ? -x : x;
  return true;
}

static bool cfgLiteral(CfgLexer &L, const char *word) {
  size_t n = strlen(word);
  if ((size_t)(L.end - L.p) < n || strncmp(L.p, word, n) != 0) return false;
  L.p += n;
  return true;
}

// Any value (checked and skipped). Nested objects and arrays are allowed (a newer app may send them) but not used.
static bool cfgSkipValue(CfgLexer &L);

static bool cfgSkipContainer(CfgLexer &L, char open, char close) {
  if (++L.depth > 3) return false;   // nested at most 3 deep inside the settings object
  L.p++;   // the opening bracket
  cfgWs(L);
  if (L.p < L.end && *L.p == close) { L.p++; L.depth--; return true; }
  while (true) {
    cfgWs(L);
    if (open == '{') {
      if (!cfgString(L, nullptr, 0, nullptr)) return false;
      cfgWs(L);
      if (L.p >= L.end || *L.p != ':') return false;
      L.p++;
      cfgWs(L);
    }
    if (!cfgSkipValue(L)) return false;
    cfgWs(L);
    if (L.p >= L.end) return false;
    if (*L.p == ',') { L.p++; continue; }
    if (*L.p == close) { L.p++; L.depth--; return true; }
    return false;
  }
}

static bool cfgSkipValue(CfgLexer &L) {
  if (L.p >= L.end) return false;
  char c = *L.p;
  if (c == '{') return cfgSkipContainer(L, '{', '}');
  if (c == '[') return cfgSkipContainer(L, '[', ']');
  if (c == '"') return cfgString(L, nullptr, 0, nullptr);
  if (c == 't') return cfgLiteral(L, "true");
  if (c == 'f') return cfgLiteral(L, "false");
  if (c == 'n') return cfgLiteral(L, "null");
  double v; bool i;
  return cfgNumber(L, &v, &i);
}

// Parses a complete JSON object (and nothing after it but white space). Returns false with a message in err.
static bool cfgParse(const char *s, size_t len, CfgDoc *doc, char *err, size_t errN) {
  doc->n = 0;
  if (len == 0) { snprintf(err, errN, "empty settings"); return false; }
  CfgLexer L = {s, s + len, 0};
  cfgWs(L);
  if (L.p >= L.end || *L.p != '{') { snprintf(err, errN, "settings are not a JSON object"); return false; }
  L.p++;
  cfgWs(L);
  if (L.p < L.end && *L.p == '}') { L.p++; }
  else while (true) {
    cfgWs(L);
    CfgField f = {};
    bool cut = false;
    if (!cfgString(L, f.key, sizeof f.key, &cut)) { snprintf(err, errN, "bad JSON: expected a name in quotes"); return false; }
    cfgWs(L);
    if (L.p >= L.end || *L.p != ':') { snprintf(err, errN, "bad JSON after \"%s\"", f.key); return false; }
    L.p++;
    cfgWs(L);
    if (L.p >= L.end) { snprintf(err, errN, "bad JSON: \"%s\" has no value", f.key); return false; }
    char c = *L.p;
    bool ok;
    if (c == 't' || c == 'f') { f.type = CFG_T_BOOL; f.b = c == 't'; ok = cfgLiteral(L, c == 't' ? "true" : "false"); }
    else if (c == 'n') { f.type = CFG_T_NULL; ok = cfgLiteral(L, "null"); }
    else if (c == '"') { f.type = CFG_T_STR; ok = cfgString(L, nullptr, 0, nullptr); }
    else if (c == '{' || c == '[') { f.type = CFG_T_NESTED; ok = cfgSkipValue(L); }
    else { f.type = CFG_T_NUM; ok = cfgNumber(L, &f.num, &f.isInt); }
    if (!ok) { snprintf(err, errN, "bad JSON value for \"%s\"", f.key); return false; }
    if (!cut) {                                   // a name longer than any the clip knows: not one of ours
      if (doc->find(f.key)) { snprintf(err, errN, "\"%s\" appears twice", f.key); return false; }
      if (doc->n >= CFG_MAX_FIELDS) { snprintf(err, errN, "too many settings"); return false; }
      doc->f[doc->n++] = f;
    }
    cfgWs(L);
    if (L.p >= L.end) { snprintf(err, errN, "bad JSON: the settings text ends early"); return false; }
    if (*L.p == ',') { L.p++; continue; }
    if (*L.p == '}') { L.p++; break; }
    snprintf(err, errN, "bad JSON after \"%s\"", f.key);
    return false;
  }
  cfgWs(L);
  if (L.p != L.end) { snprintf(err, errN, "bad JSON: text after the settings"); return false; }
  return true;
}

// ---- What the clip accepts ----------------------------------------------------------------------
enum CfgKind : uint8_t { CK_INT, CK_FLOAT, CK_BOOL };
struct CfgRule { const char *key; CfgKind kind; double lo, hi; };

// Every setting the clip reads, its type and the range it supports. Settings not listed are ignored (newer apps).
static const CfgRule CFG_RULES[] = {
  {"checkSec", CK_INT, 1, 3600},       {"minGapSec", CK_INT, 0, 3600},     {"maxQuietSec", CK_INT, 0, 65535},
  {"threshold", CK_INT, 0, 255},       {"auto", CK_BOOL, 0, 0},            {"camSleep", CK_BOOL, 0, 0},
  {"restMin", CK_INT, 0, 1440},        {"restCheckMin", CK_INT, 1, 1440},  {"volume", CK_FLOAT, 0, 1},
  {"speaker", CK_BOOL, 0, 0},          {"divider", CK_BOOL, 0, 0},         {"burst", CK_BOOL, 0, 0},
  {"sdQueue", CK_BOOL, 0, 0},          {"awayMin", CK_INT, 0, 1440},       {"vq", CK_INT, 6, 30},
  {"vdim", CK_BOOL, 0, 0},             {"vseg", CK_INT, 1, 20},            {"voice", CK_BOOL, 0, 0},
  {"nvad", CK_BOOL, 0, 0},             {"ww", CK_INT, 0, 6},
  {"vres", CK_INT, 0, 8},              {"vflip", CK_BOOL, 0, 0},           {"hmirror", CK_BOOL, 0, 0},
  {"vhz", CK_INT, 50, 60},             {"vexp", CK_INT, 0, 2},             {"vpic", CK_BOOL, 0, 0},
  {"flip", CK_BOOL, 0, 0},             {"epoch", CK_INT, 0, 4294967295.0}, {"ack", CK_BOOL, 0, 0},
};

// Checks every known setting in an already parsed document. False with a message in err.
static bool cfgValidate(const CfgDoc &doc, char *err, size_t errN) {
  for (const CfgRule &r : CFG_RULES) {
    const CfgField *f = doc.find(r.key);
    if (!f) continue;                                    // missing: the clip keeps its current value
    if (r.kind == CK_BOOL) {
      if (f->type != CFG_T_BOOL) { snprintf(err, errN, "\"%s\" must be true or false", r.key); return false; }
      continue;
    }
    if (f->type != CFG_T_NUM) { snprintf(err, errN, "\"%s\" must be a number", r.key); return false; }
    if (r.kind == CK_INT && !f->isInt) {
      // 5.0 is fine; 5.5 is not a whole number
      double t = f->num - (double)(int64_t)f->num;
      if (t != 0) { snprintf(err, errN, "\"%s\" must be a whole number", r.key); return false; }
    }
    if (!(f->num >= r.lo && f->num <= r.hi)) {          // (also rejects NaN)
      snprintf(err, errN, "\"%s\" is %.10g, outside %.10g to %.10g", r.key, f->num, r.lo, r.hi);
      return false;
    }
  }
  return true;
}

// Reading values from a validated document: the current value when the setting wasn't sent.
static inline uint32_t cfgU32(const CfgDoc &d, const char *k, uint32_t cur) { const CfgField *f = d.find(k); return f && f->type == CFG_T_NUM ? (uint32_t)f->num : cur; }
static inline uint16_t cfgU16(const CfgDoc &d, const char *k, uint16_t cur) { return (uint16_t)cfgU32(d, k, cur); }
static inline uint8_t cfgU8(const CfgDoc &d, const char *k, uint8_t cur) { return (uint8_t)cfgU32(d, k, cur); }
static inline float cfgF(const CfgDoc &d, const char *k, float cur) { const CfgField *f = d.find(k); return f && f->type == CFG_T_NUM ? (float)f->num : cur; }
static inline bool cfgB(const CfgDoc &d, const char *k, bool cur) { const CfgField *f = d.find(k); return f && f->type == CFG_T_BOOL ? f->b : cur; }

// The whole check, as applyConfig uses it: size first, then JSON, then the values.
static bool cfgReadSettings(const uint8_t *data, size_t n, size_t maxLen, CfgDoc *doc, char *err, size_t errN) {
  if (n == 0) { snprintf(err, errN, "empty settings"); return false; }
  if (n > maxLen) { snprintf(err, errN, "settings text too long (%u bytes, at most %u)", (unsigned)n, (unsigned)maxLen); return false; }
  for (size_t i = 0; i < n; i++) if (data[i] == 0) { snprintf(err, errN, "settings text contains a zero byte"); return false; }
  return cfgParse((const char *)data, n, doc, err, errN) && cfgValidate(*doc, err, errN);
}
