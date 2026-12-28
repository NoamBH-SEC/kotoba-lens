// The status text the clip sends the phone. No hardware code, so its longest possible length is tested on a computer
// (firmware/tests): it has to fit one Bluetooth packet, or the phone gets none of it.
#pragma once
#include <stdint.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>

#define STATUS_JSON_MAX 700
#define STATUS_PACKET_MAX 513                // one packet at the usual size (517, minus 3 of overhead and the type byte)

struct StatusInfo {
  int proto; const char *fw; int bat; unsigned long mv;
  bool paused, speaker, mic, divider, ota, autoMode, sd;
  unsigned queued; const char *wifi, *ip, *tok; bool resting;
  // video
  const char *vid; unsigned long vs; int vf; unsigned long vd; unsigned vw, vh, vq; bool vdim;
  unsigned vseg; long vfree; const char *vcam; bool vmmc; const char *pk;
  // voice (vv: only if not 0; ww: only if not 0)
  unsigned vc, vv, ww;
};

static int statusJson(char *out, size_t n, const StatusInfo &s) {
  auto b = [](bool v) { return v ? "true" : "false"; };
  int k = snprintf(out, n,
      "{\"proto\":%d,\"fw\":\"%s\",\"bat\":%d,\"mv\":%lu,\"paused\":%s,\"speaker\":%s,\"mic\":%s,"
      "\"divider\":%s,\"ota\":%s,\"auto\":%s,\"sd\":%s,\"queued\":%u,"
      "\"wifi\":\"%s\",\"ip\":\"%s\",\"tok\":\"%s\",\"rest\":%s",
      s.proto, s.fw, s.bat, s.mv, b(s.paused), b(s.speaker), b(s.mic), b(s.divider), b(s.ota), b(s.autoMode), b(s.sd), s.queued,
      s.wifi, s.ip, s.tok, b(s.resting));
  if (k > 0 && k < (int)n) k += snprintf(out + k, n - k,
      ",\"vid\":\"%s\",\"vs\":%lu,\"vf\":%d,\"vd\":%lu,\"vw\":%u,\"vh\":%u,\"vq\":%u,\"vdim\":%s,"
      "\"vseg\":%u,\"vfree\":%ld,\"vcam\":\"%s\",\"vmmc\":%s,\"pk\":\"%s\"",
      s.vid, s.vs, s.vf, s.vd, s.vw, s.vh, s.vq, b(s.vdim), s.vseg, s.vfree, s.vcam, b(s.vmmc), s.pk);
  if (k > 0 && k < (int)n) k += snprintf(out + k, n - k, ",\"vc\":%u", s.vc);
  if (s.vv && k > 0 && k < (int)n) k += snprintf(out + k, n - k, ",\"vv\":%u", s.vv);
  if (s.ww && k > 0 && k < (int)n) k += snprintf(out + k, n - k, ",\"ww\":%u", s.ww);
  if (k > 0 && k < (int)n) k += snprintf(out + k, n - k, "}");
  return k;
}
