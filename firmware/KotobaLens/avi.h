// AVI file layout for the clip's video recordings: MJPEG video + 16 kHz mono PCM sound.
// Plays in VLC and most players; the phone app turns it into a 720p MP4.
//
//   RIFF 'AVI '
//     LIST 'hdrl'  avih, LIST 'strl' (video), LIST 'strl' (sound)
//     JUNK         (pads the header so the first chunk starts at AVI_HDR_LEN, on a card sector)
//     LIST 'movi'  '00dc' JPEG frames, '01wb' sound chunks. A '00dc' with no data = "show the
//                  previous frame again" (a frame the clip had to drop).
//     idx1         one 16-byte entry per chunk
//
// Pure functions, no Arduino calls, so the layout can be tested on a computer.
#pragma once
#include <stdint.h>
#include <string.h>

#define AVI_HDR_LEN 1024          // header + JUNK; the 'movi' list starts here
#define AVI_AUDIO_RATE 16000

struct AviInfo {
  uint16_t width, height;
  uint32_t videoSlots;      // '00dc' chunks, including the empty ones
  uint32_t rate, scale;     // frames per second = rate / scale
  uint32_t audioBytes;      // PCM bytes in '01wb' chunks
  uint32_t moviBytes;       // bytes of chunks after 'movi' (not counting the 'movi' tag)
  uint32_t indexEntries;    // 0 while recording (no idx1 yet)
  uint32_t maxChunk;        // biggest chunk, for players that preallocate
};

static inline void aviPut32(uint8_t *p, uint32_t v) { p[0] = v; p[1] = v >> 8; p[2] = v >> 16; p[3] = v >> 24; }
static inline void aviPut16(uint8_t *p, uint16_t v) { p[0] = v; p[1] = v >> 8; }
static inline void aviTag(uint8_t *p, const char *t) { memcpy(p, t, 4); }

// Writes the AVI_HDR_LEN-byte header into h. Call again with final numbers when the file closes.
static inline void aviBuildHeader(uint8_t *h, const AviInfo &a) {
  memset(h, 0, AVI_HDR_LEN);
  uint32_t idxBytes = a.indexEntries ? 8 + a.indexEntries * 16 : 0;
  uint32_t usPerFrame = a.rate ? (uint32_t)((uint64_t)a.scale * 1000000ULL / a.rate) : 33333;
  uint32_t fpsInt = a.scale ? (a.rate + a.scale / 2) / a.scale : 30;
  uint8_t *p = h;
  aviTag(p, "RIFF"); aviPut32(p + 4, AVI_HDR_LEN - 8 + a.moviBytes + idxBytes); aviTag(p + 8, "AVI ");
  p += 12;
  // LIST hdrl: 4 + avih(8+56) + strl video(12 + 8+56 + 8+40) + strl audio(12 + 8+56 + 8+18)
  const uint32_t strlV = 4 + (8 + 56) + (8 + 40), strlA = 4 + (8 + 56) + (8 + 18);
  const uint32_t hdrl = 4 + (8 + 56) + (8 + strlV) + (8 + strlA);
  aviTag(p, "LIST"); aviPut32(p + 4, hdrl); aviTag(p + 8, "hdrl"); p += 12;
  aviTag(p, "avih"); aviPut32(p + 4, 56); p += 8;
  aviPut32(p + 0, usPerFrame);
  aviPut32(p + 4, a.maxChunk * fpsInt + AVI_AUDIO_RATE * 2);   // max bytes per second
  aviPut32(p + 12, a.indexEntries ? 0x10 : 0);                 // AVIF_HASINDEX
  aviPut32(p + 16, a.videoSlots);
  aviPut32(p + 24, 2);                                         // streams
  aviPut32(p + 28, a.maxChunk);
  aviPut32(p + 32, a.width); aviPut32(p + 36, a.height);
  p += 56;
  // Video stream
  aviTag(p, "LIST"); aviPut32(p + 4, strlV); aviTag(p + 8, "strl"); p += 12;
  aviTag(p, "strh"); aviPut32(p + 4, 56); p += 8;
  aviTag(p + 0, "vids"); aviTag(p + 4, "MJPG");
  aviPut32(p + 20, a.scale); aviPut32(p + 24, a.rate);
  aviPut32(p + 32, a.videoSlots); aviPut32(p + 36, a.maxChunk);
  aviPut32(p + 40, 0xFFFFFFFF);                                // quality: default
  aviPut16(p + 52, a.width); aviPut16(p + 54, a.height);
  p += 56;
  aviTag(p, "strf"); aviPut32(p + 4, 40); p += 8;
  aviPut32(p + 0, 40); aviPut32(p + 4, a.width); aviPut32(p + 8, a.height);
  aviPut16(p + 12, 1); aviPut16(p + 14, 24); aviTag(p + 16, "MJPG");
  aviPut32(p + 20, (uint32_t)a.width * a.height * 3);
  p += 40;
  // Sound stream: PCM 16-bit mono
  aviTag(p, "LIST"); aviPut32(p + 4, strlA); aviTag(p + 8, "strl"); p += 12;
  aviTag(p, "strh"); aviPut32(p + 4, 56); p += 8;
  aviTag(p + 0, "auds");
  aviPut32(p + 20, 2);                                         // scale = block align
  aviPut32(p + 24, AVI_AUDIO_RATE * 2);                        // rate = bytes per second
  aviPut32(p + 32, a.audioBytes / 2);                          // length in blocks
  aviPut32(p + 36, 4096);
  aviPut32(p + 40, 0xFFFFFFFF);
  aviPut32(p + 44, 2);                                         // sample size
  p += 56;
  aviTag(p, "strf"); aviPut32(p + 4, 18); p += 8;
  aviPut16(p + 0, 1); aviPut16(p + 2, 1); aviPut32(p + 4, AVI_AUDIO_RATE); aviPut32(p + 8, AVI_AUDIO_RATE * 2);
  aviPut16(p + 12, 2); aviPut16(p + 14, 16); aviPut16(p + 16, 0);
  p += 18;
  // JUNK up to the movi list, which ends the header so the first chunk starts at AVI_HDR_LEN
  uint32_t used = p - h;
  aviTag(p, "JUNK"); aviPut32(p + 4, AVI_HDR_LEN - 12 - used - 8);
  p = h + AVI_HDR_LEN - 12;
  aviTag(p, "LIST"); aviPut32(p + 4, 4 + a.moviBytes); aviTag(p + 8, "movi");
}

// One idx1 entry. offset = where the chunk header starts, counted from the 'movi' tag.
static inline void aviIndexEntry(uint8_t *e, bool video, uint32_t offset, uint32_t size) {
  aviTag(e, video ? "00dc" : "01wb");
  aviPut32(e + 4, video && size ? 0x10 : 0);   // every JPEG is a key frame
  aviPut32(e + 8, offset);
  aviPut32(e + 12, size);
}

// Reads width, height, frames and frame rate back from a header (for the clip's file list).
static inline bool aviReadHeader(const uint8_t *h, size_t n, uint16_t *w, uint16_t *hh, uint32_t *slots, uint32_t *rate, uint32_t *scale) {
  if (n < 200 || memcmp(h, "RIFF", 4) || memcmp(h + 8, "AVI ", 4)) return false;
  const uint8_t *avih = h + 32;                 // RIFF(12) LIST hdrl(12) 'avih' size(8)
  const uint8_t *strh = avih + 56 + 12 + 8;     // LIST strl(12) 'strh' size(8)
  auto g32 = [](const uint8_t *p) { return (uint32_t)p[0] | (uint32_t)p[1] << 8 | (uint32_t)p[2] << 16 | (uint32_t)p[3] << 24; };
  *w = g32(avih + 32); *hh = g32(avih + 36); *slots = g32(avih + 16);
  *scale = g32(strh + 20); *rate = g32(strh + 24);
  return true;
}
