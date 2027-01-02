// Kotoba Lens clip firmware: the fast file server (port 83), for downloading and watching what's on the card.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.
//
// Why not the web server on port 81: the network library lets each connection have under 6 KB on its way at a time,
// so one connection is slow however good the Wi-Fi is, and that server handles only one request at once. Here one
// task feeds several connections side by side (the app fetches a file in parts), reads the card in big pieces, and
// never waits for a slow one. tcp_push.h keeps each moving when packets get lost. The list on port 81 keeps answering meanwhile.
//
//   GET /file?k=KEY&p=PATH            a file, or the part in the Range header
//   GET /play?k=KEY&p=PATH&s=S&c=C&n=N   C pictures of a recording from picture S on: every Nth one, and all the sound.
//                                     It is an AVI file by itself, ending with an empty 'idx1' when complete
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>
#include "lwip/sockets.h"
#include "tcp_push.h"

#define FAST_CONNS 5
#define FAST_BUF 32768
#define FAST_READ 16384
#define FAST_IDLE_MS 120000        // (someone who pauses while watching keeps the connection this long)

struct FastConn {
  int fd = -1;                     // the phone
  int file = -1, idx = -1;         // the file on the card, and the same file again for reading its index
  char path[CARD_PATH_MAX + 1] = "";
  char ask[900]; int askLen = 0; bool asked = false;
  uint8_t *buf = nullptr; uint32_t have = 0, sent = 0;    // what is waiting to go out
  uint32_t pos = 0;                // where the next read of the file starts
  uint32_t left = 0;               // of the file (or of the current chunk, when watching)
  uint32_t lastAt = 0;
  bool watching = false, pad = false, ended = false;
  bool closing = false;            // all handed over: only waiting for the phone to have it
  TcpPush push;
  WatchPlan plan;
  uint32_t size = 0, idxPos = 0, entry = 0, idxHave = 0, idxUsed = 0;
  uint8_t idxBuf[4096];
};
struct FastMark { char path[CARD_PATH_MAX + 1]; uint32_t size; WatchPlan::Mark at; };
#define FAST_MARKS 8
static FastMark *fastMarks = nullptr;        // where the last pieces that were watched begin (in PSRAM too)
static int fastMarkNext = 0;
static FastConn *fast = nullptr;             // FAST_CONNS of them, in PSRAM
static uint8_t *fastDma = nullptr;           // the card reads straight into this (it can't into PSRAM without crawling)
static volatile size_t fastDmaLen = 0;       // 0: not held
static TaskHandle_t fastTask = nullptr;
static volatile bool fastQuit = false, fastDone = true, fastLetGo = false;
static volatile uint32_t fastBusyAt = 0;
static SemaphoreHandle_t fastMux = nullptr;  // held while a file is opened, or checked and deleted
// What was sent since the last quiet moment, for the log.
static uint64_t fastBytes = 0;
static uint32_t fastAgain = 0, fastFrom = 0, fastRtt = 0;
static size_t fastLowest = 0;
static int fastMostAll = 0;                  // the most packets on their way at once

// Files on the card open right now. The card is only let go of when there are none (fastFilesRelease).
static std::atomic<int> fastOpen{0};

// The ordinary memory the server needs is only held while files are being sent, and little of it during a recording:
// there is not much of it, and the camera, the recording, Bluetooth and Wi-Fi all need some. (Server's task only.)
static void fastDmaFree() {
  if (fastDma) heap_caps_free(fastDma);
  fastDma = nullptr; fastDmaLen = 0;
}
static bool fastDmaGet() {
  bool small = recFileBusy();
  if (fastDma && !(small && fastDmaLen > 4096)) return true;
  fastDmaFree();
  size_t free = heap_caps_get_free_size(MALLOC_CAP_INTERNAL);
  size_t len = small || free < 36000 ? 4096 : free < 70000 ? 8192 : FAST_READ;   // (what is left goes to packets on their way)
  for (; !fastDma && len >= 2048; len /= 2) {
    fastDma = (uint8_t *)heap_caps_aligned_alloc(64, len, MALLOC_CAP_DMA | MALLOC_CAP_INTERNAL);
    if (fastDma) { fastDmaLen = len; break; }
  }
  return fastDma != nullptr;
}
// Main loop, when a recording is starting (recFileBusy() is true by now): waits until the big piece is given back.
void fastFilesMakeRoom() {
  for (int i = 0; fastTask && !fastDone && i < 200 && fastDmaLen > 4096; i++) delay(5);
}

bool fastFilesBusy() { return fastBusyAt && millis() - fastBusyAt < 3000; }

static void fastCloseFiles(FastConn &c) {
  if (c.file >= 0) { close(c.file); c.file = -1; fastOpen--; }
  if (c.idx >= 0) { close(c.idx); c.idx = -1; fastOpen--; }
}
static void fastClose(FastConn &c) {
  fastCloseFiles(c);
  if (c.fd >= 0) { close(c.fd); c.fd = -1; }
  c.path[0] = 0;
}

// Main loop, before the card is unmounted: every file is closed first.
void fastFilesRelease() {
  if (!fastTask) return;
  fastLetGo = true;
  for (int i = 0; i < 300 && fastOpen > 0; i++) delay(10);
  if (fastOpen > 0) sendLog("Card: a file was still open when the card went away");
}
void fastFilesResume() { fastLetGo = false; }

// Deletes a file unless it is being sent. 1 deleted, 0 not there, -1 in use.
int fastFilesDelete(const char *path) {
  if (!fastMux) return card().remove(path) ? 1 : 0;
  xSemaphoreTake(fastMux, portMAX_DELAY);
  bool used = false;
  for (int i = 0; fast && i < FAST_CONNS; i++) if (fast[i].file >= 0 && !strcasecmp(fast[i].path, path)) used = true;
  int r = used ? -1 : (card().remove(path) ? 1 : 0);
  if (r > 0 && fastMarks) for (int i = 0; i < FAST_MARKS; i++) if (!strcasecmp(fastMarks[i].path, path)) fastMarks[i].size = 0;
  xSemaphoreGive(fastMux);
  return r;
}

static int fastOpenFile(const char *path) {
  char full[CARD_PATH_MAX + 12];
  snprintf(full, sizeof full, "%s%s", sdIsMmc ? "/sdcard" : "/sd", path);
  fastOpen++;                                // first, so an unmount that starts now waits for it
  int f = (sdMounted && !fastLetGo) ? open(full, O_RDONLY) : -1;
  if (f < 0) fastOpen--;
  return f;
}

static void fastSay(FastConn &c, const char *status) {
  c.have = snprintf((char *)c.buf, FAST_BUF, "HTTP/1.1 %s\r\nContent-Length: 0\r\nConnection: close\r\n\r\n", status);
  c.sent = 0; c.left = 0; c.watching = false; c.asked = true;
}

// To any place in a file of up to 4 GB (one seek reaches only 2 GB)
static bool fastSeek(int f, uint32_t to) {
  uint32_t first = to > 0x7FFFFFFF ? 0x7FFFFFFF : to;
  if (lseek(f, (off_t)first, SEEK_SET) == (off_t)-1) return false;
  return to == first || lseek(f, (off_t)(to - first), SEEK_CUR) != (off_t)-1;
}

// Reads from the card ([at]: where in the file, kept up to date). The first piece goes only to the end of its card
// block: after that whole blocks go straight from the card into fastDma, which is several times faster.
// False: the card gave nothing (taken out, or damaged there).
static bool fastRead(int f, uint32_t &at, uint8_t *to, uint32_t n) {
  while (n) {
    uint32_t piece = at % 512 ? 512 - at % 512 : fastDmaLen;
    int got = read(f, fastDma, n < piece ? n : piece);
    if (got <= 0) return false;
    memcpy(to, fastDma, got);
    to += got; n -= got; at += got;
  }
  return true;
}

static void fastAnswer(FastConn &c) {
  char k[24], enc[600], range[48], num[16];
  bool play = askIs(c.ask, "/play");
  if ((!play && !askIs(c.ask, "/file")) || !askArg(c.ask, "k", k, sizeof k) || !pageKey[0] || strcmp(k, pageKey)) return fastSay(c, "403 Forbidden");
  char path[CARD_PATH_MAX + 1];
  if (!askArg(c.ask, "p", enc, sizeof enc) || !cardPath(enc, path, sizeof path)) return fastSay(c, "400 Bad Request");
  if (!sdMounted || fastLetGo || cardFreeBusy || otaActive || modelBusy) return fastSay(c, "503 Busy");
  if (recFileBusy() && !strcasecmp(path, recPath)) return fastSay(c, "409 Conflict");
  xSemaphoreTake(fastMux, portMAX_DELAY);
  c.file = fastOpenFile(path);
  if (c.file >= 0) strcpy(c.path, path);
  xSemaphoreGive(fastMux);
  struct stat st;
  if (c.file < 0 || fstat(c.file, &st) || !S_ISREG(st.st_mode)) return fastSay(c, "404 Not Found");
  uint32_t size = (uint32_t)st.st_size;
  c.asked = true; c.sent = 0; c.pad = false; c.watching = play;
  if (!play) {
    uint32_t start = 0, end = size ? size - 1 : 0;
    bool part = askRange(c.ask, range, sizeof range) && byteRange(range, size, &start, &end);
    c.left = size ? end - start + 1 : 0;
    c.pos = start;
    if (part && !fastSeek(c.file, start)) return fastSay(c, "500 Error");
    c.have = snprintf((char *)c.buf, FAST_BUF, "HTTP/1.1 %s\r\nContent-Type: application/octet-stream\r\nContent-Length: %lu\r\nConnection: close\r\n",
                      part ? "206 Partial Content" : "200 OK", (unsigned long)c.left);
    if (part) c.have += snprintf((char *)c.buf + c.have, FAST_BUF - c.have, "Content-Range: bytes %lu-%lu/%lu\r\n",
                                 (unsigned long)start, (unsigned long)end, (unsigned long)size);
    c.have += snprintf((char *)c.buf + c.have, FAST_BUF - c.have, "\r\n");
    return;
  }
  uint32_t from = askArg(c.ask, "s", num, sizeof num) ? strtoul(num, nullptr, 10) : 0;
  uint32_t count = askArg(c.ask, "c", num, sizeof num) ? strtoul(num, nullptr, 10) : 0;
  int nth = askArg(c.ask, "n", num, sizeof num) ? atoi(num) : 1;
  uint8_t *head = c.buf + 512;                // the file's own header goes out first, so it reads as an ordinary AVI
  if (size < AVI_HDR_LEN || !fastRead(c.file, c.pos = 0, head, AVI_HDR_LEN) || !c.plan.begin(head, size, from, count, nth < 1 ? 1 : nth > 30 ? 30 : nth))
    return fastSay(c, "422 No index");
  c.idx = fastOpenFile(path);
  WatchPlan::Mark best;
  for (int i = 0; i < FAST_MARKS; i++)
    if (fastMarks[i].size == size && !strcmp(fastMarks[i].path, path) && c.plan.canSkipTo(fastMarks[i].at) && fastMarks[i].at.entry > best.entry) best = fastMarks[i].at;
  c.plan.skipTo(best);
  c.size = size; c.entry = best.entry; c.idxPos = c.plan.idxPos + best.entry * 16;
  if (c.idx < 0 || !fastSeek(c.idx, c.idxPos)) return fastSay(c, "503 Busy");
   c.idxHave = c.idxUsed = 0; c.left = 0; c.ended = false;
  int hl = snprintf((char *)c.buf, 512, "HTTP/1.1 200 OK\r\nContent-Type: video/x-msvideo\r\nConnection: close\r\n\r\n");
  memmove(c.buf + hl, head, AVI_HDR_LEN);
  c.have = hl + AVI_HDR_LEN;
}

// Fills the empty buffer with what comes next. False: everything has been sent (or the card failed).
static bool fastFill(FastConn &c) {
  c.have = c.sent = 0;
  if (!c.watching) {
    if (!c.left) return false;
    uint32_t n = c.left < FAST_BUF ? c.left : FAST_BUF;
    if (!fastRead(c.file, c.pos, c.buf, n)) return false;
    c.have = n; c.left -= n;
    return true;
  }
  if (c.ended) return false;
  auto end = [&]() {                                          // the mark that says it's all there
    memcpy(c.buf + c.have, "idx1\0\0\0", 8); c.have += 8;
    return c.ended = true;
  };
  for (int i = 0; i < 2000 && c.have < FAST_BUF - 16; i++) {    // (a bounded look through the index, so the others get a turn)
    if (c.left) {                                             // the rest of a picture or a piece of sound
      uint32_t room = FAST_BUF - c.have - 1, n = c.left < room ? c.left : room;
      if (!fastRead(c.file, c.pos, c.buf + c.have, n)) return false;
      c.have += n; c.left -= n;
      if (!c.left && c.pad) c.buf[c.have++] = 0;
      continue;
    }
    if (c.plan.done()) return end();
    if (c.idxUsed >= c.idxHave) {
      uint32_t n = c.plan.entries - c.entry;
      if (!n) return end();
      if (n > sizeof c.idxBuf / 16) n = sizeof c.idxBuf / 16;
      if (!fastRead(c.idx, c.idxPos, c.idxBuf, n * 16)) return false;
      c.entry += n; c.idxHave = n * 16; c.idxUsed = 0;
    }
    WatchPlan::Send s;
    bool first = !c.plan.marked;
    if (!c.plan.next(c.idxBuf + c.idxUsed, &s)) return end();      // (a damaged index: what came before it plays)
    c.idxUsed += 16;
    if (!s.any) continue;
    if (first) {
      FastMark &m = fastMarks[fastMarkNext++ % FAST_MARKS];
      strcpy(m.path, c.path); m.size = c.size; m.at = c.plan.mark;
    }
    memcpy(c.buf + c.have, s.head, 8); c.have += 8;
    if (s.len) {
      if (!fastSeek(c.file, s.at)) return false;
      c.pos = s.at;
      c.left = s.len; c.pad = s.len & 1;
    }
  }
  return true;
}

// Sends what the connection takes without waiting. False: finished, or gone.
static bool fastPump(FastConn &c) {
  for (int i = 0; i < 4; i++) {
    if (c.sent >= c.have) {
      if (c.file < 0 || !fastFill(c)) return false;
      if (!c.have) return true;                               // still looking for the start: go on next time
    }
    int n = send(c.fd, c.buf + c.sent, c.have - c.sent, MSG_DONTWAIT);
    if (n < 0) return errno == EAGAIN || errno == EWOULDBLOCK;
    c.sent += n; fastBytes += n;
    c.lastAt = millis(); fastBusyAt = c.lastAt | 1;
    if (c.sent < c.have) return true;
  }
  return true;
}

// Every 10 ms while something is being sent: sends lost packets again, and ends the connections that are finished.
static void fastPush() {
  size_t free = heap_caps_get_free_size(MALLOC_CAP_INTERNAL);
  if (free < fastLowest) fastLowest = free;
  static PushRoom room;
  int busy = 0;
  for (int i = 0; i < FAST_CONNS; i++) if (fast[i].fd >= 0 && fast[i].asked) busy++;
  int packets = room.each(free, busy, recFileBusy(), wifiOnly);
  if (room.all > fastMostAll) fastMostAll = room.all;
  bool done[FAST_CONNS] = {};
  uint32_t now = millis();
  LOCK_TCPIP_CORE();
  for (int i = 0; i < FAST_CONNS; i++) if (fast[i].fd >= 0) done[i] = fast[i].push.step(83, now, packets);
  UNLOCK_TCPIP_CORE();
  for (int i = 0; i < FAST_CONNS; i++) {
    FastConn &c = fast[i];
    if (c.fd < 0) continue;
    fastAgain += c.push.again; c.push.again = 0;
    if (c.push.rtt) fastRtt = c.push.rtt;
    if (c.closing && (done[i] || now - c.lastAt > 5000)) fastClose(c);
  }
}

static void fastTell() {
  uint32_t ms = fastBusyAt - fastFrom;
  if (fastBytes > 3000000 && ms) {
    char m[200];
    snprintf(m, sizeof m, "Files: sent %.1f MB in %lu s (%.2f MB/s), %lu packets sent again, up to %d at once, answers in %lu ms, memory at least %u KB, signal %d dBm",
             fastBytes / 1e6, (unsigned long)(ms / 1000), fastBytes / 1e3 / ms, (unsigned long)fastAgain, fastMostAll, (unsigned long)fastRtt,
             (unsigned)(fastLowest / 1024), (int)WiFi.RSSI());
    sendLog(m);
  }
  fastBytes = 0; fastAgain = 0; fastFrom = 0; fastMostAll = 0;
}

static void fastLoop(void *) {
  int ls = socket(AF_INET, SOCK_STREAM, 0);
  int one = 1;
  sockaddr_in a = {};
  a.sin_family = AF_INET; a.sin_port = htons(83); a.sin_addr.s_addr = htonl(INADDR_ANY);
  if (ls >= 0) setsockopt(ls, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
  if (ls < 0 || bind(ls, (sockaddr *)&a, sizeof a) || listen(ls, FAST_CONNS)) { sendLog("The fast file server didn't start; downloads use the slow one"); fastQuit = true; }
  while (!fastQuit) {
    if (fastLetGo) for (int i = 0; i < FAST_CONNS; i++) fastClose(fast[i]);
    bool sending = false;
    for (int i = 0; i < FAST_CONNS; i++) if (fast[i].fd >= 0) sending = true;
    static uint32_t pushAt = 0;
    if (sending && millis() - pushAt >= 10) { pushAt = millis(); fastPush(); }
    if (!sending && fastFrom && !fastFilesBusy()) fastTell();
    if (!sending) fastDmaFree();
    else if (!fastDmaGet()) {                                 // no memory for it at the moment: the phone tries again
      for (int i = 0; i < FAST_CONNS; i++) fastClose(fast[i]);
    }
    fd_set rd, wr;
    FD_ZERO(&rd); FD_ZERO(&wr);
    int top = ls, spare = -1;
    for (int i = 0; i < FAST_CONNS; i++) {
      FastConn &c = fast[i];
      if (c.fd < 0) { spare = i; continue; }
      if (millis() - c.lastAt > (c.asked ? FAST_IDLE_MS : 5000)) { fastClose(c); spare = i; continue; }
      if (c.closing) continue;                                // (fastPush ends it)
      if (c.asked) FD_SET(c.fd, &wr); else FD_SET(c.fd, &rd);
      if (c.fd > top) top = c.fd;
    }
    if (spare >= 0 && !fastLetGo) FD_SET(ls, &rd);
    timeval tv = {0, sending ? 10000 : 100000};
    int some = select(top + 1, &rd, &wr, nullptr, &tv);
    if (some < 0) vTaskDelay(pdMS_TO_TICKS(50));              // (never a loop without a pause: it would starve the rest)
    if (some <= 0) continue;
    if (spare >= 0 && FD_ISSET(ls, &rd)) {
      sockaddr_in who = {}; socklen_t len = sizeof who;
      int fd = accept(ls, (sockaddr *)&who, &len);
      if (fd >= 0) {
        FastConn &c = fast[spare];
        setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof one);
        if (!fastDmaGet()) { close(fd); continue; }
        c.fd = fd; c.askLen = 0; c.asked = false; c.have = c.sent = 0; c.lastAt = millis();
        c.closing = false; c.push.start(ntohs(who.sin_port));
        if (!fastFrom) { fastFrom = c.lastAt | 1; fastLowest = SIZE_MAX; }
      } else vTaskDelay(pdMS_TO_TICKS(sending ? 2 : 50));     // all network sockets are in use; the caller keeps waiting
    }
    for (int i = 0; i < FAST_CONNS; i++) {
      FastConn &c = fast[i];
      if (c.fd < 0 || c.closing) continue;
      if (!c.asked && FD_ISSET(c.fd, &rd)) {
        int n = recv(c.fd, c.ask + c.askLen, sizeof c.ask - 1 - c.askLen, MSG_DONTWAIT);
        if (n <= 0) { fastClose(c); continue; }
        c.askLen += n; c.ask[c.askLen] = 0;
        if (strstr(c.ask, "\r\n\r\n")) fastAnswer(c);
        else if (c.askLen >= (int)sizeof c.ask - 1) fastSay(c, "431 Too Large");
      } else if (c.asked && FD_ISSET(c.fd, &wr)) {
        if (!fastPump(c)) { fastCloseFiles(c); c.closing = true; }        // (the last packets may still need sending again)
        if (vidRec) vTaskDelay(pdMS_TO_TICKS(8));             // the recording's own writing comes first
      }
    }
  }
  for (int i = 0; i < FAST_CONNS; i++) fastClose(fast[i]);
  if (fastFrom) fastTell();
  if (ls >= 0) close(ls);
  fastDmaFree();
  fastDone = true;
  vTaskSuspend(nullptr);                                      // fastFilesStop deletes it (its stack is in PSRAM)
}

void fastFilesStop() {
  if (!fastTask) return;
  fastQuit = true;
  for (int i = 0; i < 500 && !fastDone; i++) delay(10);
  if (!fastDone) return;                                      // (still inside a card read: it ends by itself, tried again next time)
  delay(5);
  vTaskDeleteWithCaps(fastTask);
  fastTask = nullptr;
  fastBusyAt = 0;
}

void fastFilesStart() {
  if (fastTask && fastQuit) fastFilesStop();                  // the last one was still ending
  if (fastTask) return;
  if (!fastMux) fastMux = xSemaphoreCreateMutex();
  if (!fast) {
    fast = (FastConn *)heap_caps_calloc(FAST_CONNS, sizeof(FastConn), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (fast) for (int i = 0; i < FAST_CONNS; i++) {
      new (&fast[i]) FastConn();
      fast[i].buf = (uint8_t *)heap_caps_malloc(FAST_BUF, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    }
  }
  if (!fastMarks) fastMarks = (FastMark *)heap_caps_calloc(FAST_MARKS, sizeof(FastMark), MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
  bool ok = fastMux && fast && fastMarks;
  for (int i = 0; ok && i < FAST_CONNS; i++) ok = fast[i].buf != nullptr;
  if (!ok) { sendLog("The fast file server didn't start (memory); downloads use the slow one"); return; }
  fastQuit = false; fastDone = false; fastLetGo = false;
  if (xTaskCreatePinnedToCoreWithCaps(fastLoop, "files", 8192, nullptr, 2, &fastTask, 1, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT) != pdPASS) {
    fastTask = nullptr; fastDone = true;
  }
}
