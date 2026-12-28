// Kotoba Lens clip firmware: the clip's web server (lists, downloads, deleting, live view, the speech model).
// The faster way to fetch files is in VideoFiles.ino.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// ---------------------------------------------------------------------
//  Over Wi-Fi, for the app only (no browser page)
//    port 81: the file list, downloads, delete
//    port 82: live video (MJPEG) and single snapshots
//    port 83: fast downloads and watching recordings (VideoFiles.ino)
//  Every request needs ?k=<key>, a password the clip sends the app over encrypted Bluetooth.
// ---------------------------------------------------------------------
static httpd_handle_t httpFiles = nullptr, httpLive = nullptr;

static bool keyOk(httpd_req_t *r) {
  char q[96], k[24];
  if (httpd_req_get_url_query_str(r, q, sizeof q) != ESP_OK) return false;
  if (httpd_query_key_value(q, "k", k, sizeof k) != ESP_OK) return false;
  if (!pageKey[0] || strcmp(k, pageKey)) return false;
  webAskedAt = millis() | 1;
  return true;
}

static esp_err_t deny(httpd_req_t *r) {
  httpd_resp_set_status(r, "403 Forbidden");
  httpd_resp_set_type(r, "text/plain");
  return httpd_resp_sendstr(r, "no");
}

static bool goodName(const char *n) {
  size_t len = strlen(n);
  if (len < 5 || len > 30 || strcmp(n + len - 4, ".avi")) return false;
  for (size_t i = 0; i < len; i++) if (!(isalnum((int)n[i]) || n[i] == '_' || n[i] == '.' || n[i] == '-')) return false;
  return n[0] != '.';
}

// Looks after the card before a list: 0 no card, 1 busy (its free space is being counted), 2 ready.
// The web server never mounts or unmounts it: it asks the main loop and waits a moment.
static int cardForList() {
  if (sdMounted && !recFileBusy() && !cardFreeBusy && !sdAnswers()) {   // taken out
    sdGone = 1;
    for (int i = 0; i < 60 && sdGone; i++) delay(50);
    uint8_t asked = 1;
    if (sdGone.compare_exchange_strong(asked, 0)) return 1;   // the main loop was busy all along: take it back, ask again later
    while (sdGone) delay(20);                                 // (it had just begun)
  }
  if (!sdMounted && !vidRec) {                 // look for the card now (the main loop mounts it), not in 3 hours
    sdMountRequest = true;
    for (int i = 0; i < 80 && sdMountRequest; i++) delay(50);
  }
  if (!sdMounted) return 0;
  // The card's free space is being counted (once, after the card is mounted): it holds the card, so answer
  // at once instead of waiting behind it; the app asks again in a few seconds
  if (!cardFreeBusy && !vidRec && cardFreeMb < 0) cardFreeRefresh();   // unknown (the count failed): count again
  return cardFreeBusy ? 1 : 2;
}
static long cardFreeNowMb() {
  return vidRec && !recFreeGuess ? (long)((recFreeStart - recFileBytes) / 1048576ULL) : (vidRec ? -1L : (long)cardFreeMb);
}

// A video's length, frame rate and size from its header (h: room for it), as the end of its line in either list.
static int videoInfo(File &f, uint8_t *h, char *e, size_t size) {
  uint16_t w = 0, hh = 0; uint32_t slots = 0, rate = 0, scale = 1;
  size_t got = f.read(h, AVI_HDR_LEN);
  aviReadHeader(h, got, &w, &hh, &slots, &rate, &scale);
  float fps = scale ? (float)rate / scale : 0;
  bool busy = recFileBusy() && strcmp(recPath + 7, f.name()) == 0;
  return snprintf(e, size, ",\"s\":%.1f,\"f\":%.1f,\"w\":%u,\"h\":%u,\"busy\":%s", fps > 0 ? slots / fps : 0.0f, fps, w, hh, busy ? "true" : "false");
}

static esp_err_t hList(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  httpd_resp_set_type(r, "application/json");
  httpd_resp_set_hdr(r, "Cache-Control", "no-store");
  int state = cardForList();
  if (state == 0) return httpd_resp_sendstr(r, "{\"rec\":false,\"free\":-1,\"files\":[],\"card\":false}");
  if (state == 1) return httpd_resp_sendstr(r, "{\"rec\":false,\"free\":-1,\"files\":[],\"card\":true,\"busy\":true}");
  CardUse use;
  if (!use.ok) return httpd_resp_sendstr(r, "{\"rec\":false,\"free\":-1,\"files\":[],\"card\":true,\"busy\":true}");
  uint32_t t0 = millis();
  String js = String("{\"rec\":") + (vidRec ? "true" : "false") + ",\"free\":" +
              cardFreeNowMb() + ",\"files\":[";
  File dir = card().open("/video");
  int count = 0;
  uint8_t h[AVI_HDR_LEN];
  for (File f = dir ? dir.openNextFile() : File(); f && count < 300 && !cardLetGo; f = dir.openNextFile()) {
    String n = f.name();
    if (!f.isDirectory() && goodName(n.c_str())) {
      char e[160];
      int k = snprintf(e, sizeof e, "%s{\"n\":\"%s\",\"b\":%lu", count ? "," : "", n.c_str(), (unsigned long)f.size());
      videoInfo(f, h, e + k, sizeof e - k);
      js += e;
      js += "}";
      count++;
    }
    f.close();
  }
  if (dir) dir.close();
  if (millis() - t0 > 3000) {                    // slow card: say so in the activity log
    char m[80];
    snprintf(m, sizeof m, "Video list took %lu s (%d files)", (unsigned long)((millis() - t0) / 1000), count);
    sendLog(m);
  }
  js += "],\"card\":true}";
  return httpd_resp_send(r, js.c_str(), js.length());
}

static bool sendAll(httpd_req_t *r, const uint8_t *d, size_t n) {
  while (n) {
    int s = httpd_send(r, (const char *)d, n);
    if (s <= 0) return false;
    d += s; n -= s;
  }
  return true;
}

// Work space for the card explorer: one, because this server handles one request at a time, and in PSRAM, because
// ordinary memory gets tight with video, voice and Wi-Fi together. Made at the first request and kept.
struct ExplorerBuf {
  char q[513], enc[513], path[CARD_PATH_MAX + 1], name[300], e[480], head[110];
  uint8_t h[AVI_HDR_LEN];
};
static ExplorerBuf *xb = nullptr;

// The path in ?p=, decoded and checked, into xb->path.
static bool reqPath(httpd_req_t *r) {
  if (!xb) xb = (ExplorerBuf *)ps_malloc(sizeof(ExplorerBuf));
  if (!xb) return false;
  if (httpd_req_get_url_query_str(r, xb->q, sizeof xb->q) != ESP_OK ||
      httpd_query_key_value(xb->q, "p", xb->enc, sizeof xb->enc) != ESP_OK) return false;
  return cardPath(xb->enc, xb->path, sizeof xb->path);
}

// The card explorer: what's in one folder (?p=/video). Sub-folders have "d":1; the clip's own videos also have their
// length, frame rate and size. At most 300 entries ("more" says there are others).
static esp_err_t hDir(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  httpd_resp_set_type(r, "application/json");
  httpd_resp_set_hdr(r, "Cache-Control", "no-store");
  if (!reqPath(r)) { httpd_resp_set_status(r, "400 Bad Request"); return httpd_resp_sendstr(r, "{}"); }
  const char *path = xb->path;
  char *name = xb->name, *e = xb->e, *head = xb->head;
  const size_t eSize = sizeof xb->e;
  int state = cardForList();
  if (state == 0) return httpd_resp_sendstr(r, "{\"card\":false,\"files\":[]}");
  if (state == 1) return httpd_resp_sendstr(r, "{\"card\":true,\"busy\":true,\"files\":[]}");
  CardUse use;
  if (!use.ok) return httpd_resp_sendstr(r, "{\"card\":true,\"busy\":true,\"files\":[]}");
  File dir = card().open(path);
  if (!dir || !dir.isDirectory()) {
    if (dir) dir.close();
    return httpd_resp_sendstr(r, "{\"card\":true,\"gone\":true,\"files\":[]}");
  }
  uint32_t t0 = millis();
  bool videos = strcmp(path, "/video") == 0, more = false;
  int count = 0;
  String js;
  js.reserve(8192);
  for (File f = dir.openNextFile(); f; f = dir.openNextFile()) {
    if (count >= 300 || cardLetGo) { more = true; f.close(); break; }
    if (jsonName(f.name(), name, sizeof xb->name)) {
      int k;
      if (f.isDirectory()) k = snprintf(e, eSize, "%s{\"n\":\"%s\",\"d\":1}", count ? "," : "", name);
      else {
        k = snprintf(e, eSize, "%s{\"n\":\"%s\",\"b\":%lu,\"t\":%ld", count ? "," : "", name, (unsigned long)f.size(), (long)f.getLastWrite());
        if (videos && goodName(f.name())) k += videoInfo(f, xb->h, e + k, eSize - k);
        k += snprintf(e + k, eSize - k, "}");
      }
      if (k > 0 && k < (int)eSize) { js += e; count++; }
    }
    f.close();
  }
  dir.close();
  if (millis() - t0 > 3000) {
    char m[90];
    snprintf(m, sizeof m, "Card folder list took %lu s (%d entries)", (unsigned long)((millis() - t0) / 1000), count);
    sendLog(m);
  }
  snprintf(head, sizeof xb->head, "{\"card\":true,\"rec\":%s,\"free\":%ld,\"more\":%s,\"files\":[", vidRec ? "true" : "false", cardFreeNowMb(),
           more ? "true" : "false");
  if (httpd_resp_send_chunk(r, head, strlen(head)) != ESP_OK) return ESP_FAIL;
  if (js.length() && httpd_resp_send_chunk(r, js.c_str(), js.length()) != ESP_OK) return ESP_FAIL;
  if (httpd_resp_send_chunk(r, "]}", 2) != ESP_OK) return ESP_FAIL;
  return httpd_resp_send_chunk(r, nullptr, 0);
}

// Sends one file from the card, or the part of it asked for (Range). saveAs: the name a browser saves it under, or null.
static esp_err_t sendCardFile(httpd_req_t *r, const char *path, const char *type, const char *saveAs) {
  if (recFileBusy() && strcasecmp(path, recPath) == 0) {
    httpd_resp_set_status(r, "409 Conflict");
    return httpd_resp_sendstr(r, "Still recording: stop the video first");
  }
  CardUse use;
  if (!use.ok) { httpd_resp_set_status(r, "503 Busy"); return httpd_resp_sendstr(r, "busy"); }
  File f = card().open(path);
  if (!f || f.isDirectory()) { if (f) f.close(); httpd_resp_send_404(r); return ESP_OK; }
  uint32_t size = f.size(), start = 0, end = size ? size - 1 : 0;
  char range[48];
  bool partial = httpd_req_get_hdr_value_str(r, "Range", range, sizeof range) == ESP_OK && byteRange(range, size, &start, &end);
  uint32_t left = size ? end - start + 1 : 0;
  char hdr[320];
  int hl = snprintf(hdr, sizeof hdr, "HTTP/1.1 %s\r\nContent-Type: %s\r\nContent-Length: %lu\r\nAccept-Ranges: bytes\r\nConnection: close\r\n",
                    partial ? "206 Partial Content" : "200 OK", type, (unsigned long)left);
  if (partial) hl += snprintf(hdr + hl, sizeof hdr - hl, "Content-Range: bytes %lu-%lu/%lu\r\n", (unsigned long)start, (unsigned long)end, (unsigned long)size);
  if (saveAs) hl += snprintf(hdr + hl, sizeof hdr - hl, "Content-Disposition: attachment; filename=\"%s\"\r\n", saveAs);
  hl += snprintf(hdr + hl, sizeof hdr - hl, "\r\n");
  const size_t B = 16384;
  uint8_t *buf = (uint8_t *)heap_caps_malloc(B, MALLOC_CAP_DMA | MALLOC_CAP_INTERNAL);
  if (!buf) buf = (uint8_t *)ps_malloc(B);
  bool ok = buf && sendAll(r, (const uint8_t *)hdr, hl) && f.seek(start);
  while (ok && left && !webQuit && !cardLetGo) {
    size_t n = f.read(buf, left < B ? left : B);
    if (n == 0) break;                         // (the card was taken out: the phone sees the file end early)
    ok = sendAll(r, buf, n);
    left -= n;
  }
  free(buf);
  f.close();
  httpd_sess_trigger_close(r->handle, httpd_req_to_sockfd(r));
  return ESP_OK;
}

static esp_err_t hFile(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  if (!reqPath(r) || !sdMounted) { httpd_resp_send_404(r); return ESP_OK; }
  if (recFileBusy() && strcasecmp(xb->path, recPath) == 0) return sendCardFile(r, xb->path, "", nullptr);      // (says it's still recording)
  if (cardFreeBusy) { httpd_resp_set_status(r, "503 Busy"); return httpd_resp_sendstr(r, "busy"); }
  return sendCardFile(r, xb->path, "application/octet-stream", nullptr);
}

// Deletes one file. Never a folder, the video being recorded, or a photo waiting to be sent: the main loop may be
// reading that one, and it goes by itself once the phone has it.
static esp_err_t hFileDelete(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  if (!reqPath(r) || !sdMounted) { httpd_resp_send_404(r); return ESP_OK; }
  const char *path = xb->path;
  if ((recFileBusy() && strcasecmp(path, recPath) == 0) || strncasecmp(path, "/kotoba/", 8) == 0) {
    httpd_resp_set_status(r, "409 Conflict");
    return httpd_resp_sendstr(r, "in use");
  }
  if (cardFreeBusy) { httpd_resp_set_status(r, "503 Busy"); return httpd_resp_sendstr(r, "busy"); }
  CardUse use;
  if (!use.ok) { httpd_resp_set_status(r, "503 Busy"); return httpd_resp_sendstr(r, "busy"); }
  File f = card().open(path);
  bool file = f && !f.isDirectory();
  uint32_t size = file ? (uint32_t)f.size() : 0;
  if (f) f.close();
  int gone = file ? fastFilesDelete(path) : 0;
  if (gone < 0) { httpd_resp_set_status(r, "409 Conflict"); return httpd_resp_sendstr(r, "in use"); }
  if (!gone) { httpd_resp_send_404(r); return ESP_OK; }
  if (cardFreeMb >= 0) cardFreeMb += (int32_t)(size / 1048576UL);
  return httpd_resp_sendstr(r, "deleted");
}

static esp_err_t hDownload(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  char name[40];
  const char *p = r->uri + 3;                  // after "/v/"
  size_t i = 0;
  while (p[i] && p[i] != '?' && i < sizeof(name) - 1) { name[i] = p[i]; i++; }
  name[i] = 0;
  if (!goodName(name) || !sdMounted) { httpd_resp_send_404(r); return ESP_OK; }
  String path = String("/video/") + name;
  return sendCardFile(r, path.c_str(), "video/x-msvideo", name);
}

static esp_err_t hDelete(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  char q[96], n[40];
  if (httpd_req_get_url_query_str(r, q, sizeof q) != ESP_OK || httpd_query_key_value(q, "n", n, sizeof n) != ESP_OK ||
      !goodName(n) || !sdMounted) { httpd_resp_send_404(r); return ESP_OK; }
  String path = String("/video/") + n;
  if (recFileBusy() && path == recPath) { httpd_resp_set_status(r, "409 Conflict"); return httpd_resp_sendstr(r, "recording"); }
  if (cardFreeBusy) { httpd_resp_set_status(r, "503 Busy"); return httpd_resp_sendstr(r, "busy"); }
  CardUse use;
  if (!use.ok) { httpd_resp_set_status(r, "503 Busy"); return httpd_resp_sendstr(r, "busy"); }
  File f = card().open(path);
  uint32_t size = f ? (uint32_t)f.size() : 0;
  if (f) f.close();
  int gone = fastFilesDelete(path.c_str());
  if (gone < 0) { httpd_resp_set_status(r, "409 Conflict"); return httpd_resp_sendstr(r, "in use"); }
  bool ok = gone > 0;
  if (ok && cardFreeMb >= 0) cardFreeMb += (int32_t)(size / 1048576UL);   // kept up to date, not counted again
  return httpd_resp_sendstr(r, ok ? "deleted" : "not found");
}

// The voice commands speech model, sent by the app over Wi-Fi into the "model" flash partition (so it
// needs no USB install). Body: the srmodels.bin file; header X-Sha256: its SHA-256. Written block by
// block, read back and checked, then the clip restarts to use it.
static esp_err_t hModel(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  const esp_partition_t *p = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_ANY, "model");
  char want[65] = "";
  httpd_req_get_hdr_value_str(r, "X-Sha256", want, sizeof want);
  size_t len = r->content_len;
  auto fail = [&](const char *status, const char *msg) {
    modelBusy = false;
    httpd_resp_set_status(r, status);
    sendLog(msg);
    return httpd_resp_sendstr(r, msg);
  };
  if (!p) return fail("500 Internal Server Error", "Speech model: this clip has no model partition (needs the USB install once)");
  if (len < 1024 || len > p->size || strlen(want) != 64) return fail("400 Bad Request", "Speech model: wrong size or no checksum");
  if (vidRec || otaActive) return fail("409 Conflict", "Speech model: busy (recording or updating), try again later");
  modelBusy = true;                              // voiceLoop stops voice commands (they read the old model)
  for (int i = 0; i < 300 && voiceUsingModel() && !webQuit; i++) delay(50);
  if (voiceUsingModel()) return fail("409 Conflict", "Speech model: voice commands didn't stop, try again");
  sendLog("Speech model: receiving from the phone");
  uint8_t *buf = (uint8_t *)heap_caps_malloc(4096, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
  if (!buf) return fail("500 Internal Server Error", "Speech model: out of memory");
  size_t got = 0, erased = 0;
  auto broke = [&]() {
    free(buf);
    return fail("400 Bad Request", erased ? "Speech model: the transfer broke off. The old model is already erased, so install it again"
                                          : "Speech model: the transfer broke off; nothing was changed");
  };
  uint32_t lastData = millis();
  // The first 4 bytes (how many models there are) are written last: until then the partition reads as empty, so a
  // transfer cut off by anything, a power cut included, is never loaded as a model
  uint8_t head[4] = {0xFF, 0xFF, 0xFF, 0xFF};
  while (got < len) {
    int n = httpd_req_recv(r, (char *)buf, len - got < 4096 ? len - got : 4096);
    // (the phone may be gone for good, and httpd_stop waits for this)
    if (n == HTTPD_SOCK_ERR_TIMEOUT && !webQuit && millis() - lastData < 30000) continue;
    if (n <= 0 || webQuit) return broke();
    lastData = millis();
    while (erased < got + n) {                  // erase 64 KB ahead of the writing
      size_t e = p->size - erased < 65536 ? p->size - erased : 65536;
      if (esp_partition_erase_range(p, erased, e) != ESP_OK) { free(buf); return fail("500 Internal Server Error", "Speech model: flash erase failed"); }
      erased += e;
    }
    for (size_t i = 0; got + i < 4 && i < (size_t)n; i++) { head[got + i] = buf[i]; buf[i] = 0xFF; }
    if (esp_partition_write(p, got, buf, n) != ESP_OK) { free(buf); return fail("500 Internal Server Error", "Speech model: flash write failed"); }
    got += n;
  }
  if (esp_partition_write(p, 0, head, 4) != ESP_OK) { free(buf); return fail("500 Internal Server Error", "Speech model: flash write failed"); }
  // Read it back and check it is exactly what the phone sent
  Sha256Run c;
  sha256Begin(&c);
  uint8_t h[32];
  for (size_t o = 0; o < len; o += 4096) {
    size_t n = len - o < 4096 ? len - o : 4096;
    esp_partition_read(p, o, buf, n);
    sha256Part(&c, buf, n, o + n >= len, h);
  }
  free(buf);
  char hex[65];
  for (int i = 0; i < 32; i++) sprintf(hex + i * 2, "%02x", h[i]);
  if (strcasecmp(hex, want) != 0) {
    uint32_t zero = 0;                           // spoil the header, so a half-good model is never loaded
    esp_partition_erase_range(p, 0, 4096);
    esp_partition_write(p, 0, &zero, 4);
    return fail("422 Unprocessable Entity", "Speech model: the check failed; send it again");
  }
  char m[96];
  snprintf(m, sizeof m, "Speech model: installed (%u KB) and checked; the clip restarts to use it", (unsigned)(len / 1024));
  sendLog(m);
  httpd_resp_sendstr(r, "ok");
  modelRestartAt = millis() + 1500;              // the main loop restarts the clip
  return ESP_OK;
}

// Which way the clip is running: the phone waits for "wifi" before it starts a big download.
static esp_err_t hMode(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  return httpd_resp_sendstr(r, wifiOnly ? "wifi" : "normal");
}
// The phone has everything: back to normal.
static esp_err_t hDone(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  httpd_resp_sendstr(r, "ok");
  if (wifiOnly) wifiOnlyDone = true;
  return ESP_OK;
}

// Live video: one JPEG after another (MJPEG), each with the time it was taken (X-Timestamp, µs).
static esp_err_t hStream(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  uint8_t *buf = (uint8_t *)ps_malloc(LATEST_MAX);
  if (!buf) { httpd_resp_send_500(r); return ESP_OK; }
  httpd_resp_set_type(r, "multipart/x-mixed-replace;boundary=kotobaframe");
  httpd_resp_set_hdr(r, "Cache-Control", "no-store");
  char vs[24];
  snprintf(vs, sizeof vs, "%ux%u", vidW, vidH);
  vidStreamers = vidStreamers + 1;
  uint32_t seq = latestSeq, waited = 0;
  while (!webQuit) {
    int64_t ts = 0;
    size_t n = latestMux ? copyLatest(buf, &seq, &ts) : 0;
    if (!n) {
      vTaskDelay(pdMS_TO_TICKS(4));
      if ((waited += 4) > 8000) break;          // the camera stopped
      continue;
    }
    waited = 0;
    char part[160];
    int pl = snprintf(part, sizeof part, "--kotobaframe\r\nContent-Type: image/jpeg\r\nContent-Length: %u\r\nX-Timestamp: %lld\r\n\r\n",
                      (unsigned)n, (long long)ts);
    if (httpd_resp_send_chunk(r, part, pl) != ESP_OK || httpd_resp_send_chunk(r, (const char *)buf, n) != ESP_OK ||
        httpd_resp_send_chunk(r, "\r\n", 2) != ESP_OK) break;
  }
  vidStreamers = vidStreamers - 1;
  free(buf);
  httpd_sess_trigger_close(r->handle, httpd_req_to_sockfd(r));
  return ESP_OK;
}

static esp_err_t hSnap(httpd_req_t *r) {
  if (!keyOk(r)) return deny(r);
  uint8_t *buf = (uint8_t *)ps_malloc(LATEST_MAX);
  if (!buf) { httpd_resp_send_500(r); return ESP_OK; }
  vidStreamers = vidStreamers + 1;
  uint32_t seq = latestSeq;
  size_t n = 0;
  for (int i = 0; i < 1500 && !n && !webQuit; i++) { n = latestMux ? copyLatest(buf, &seq, nullptr) : 0; if (!n) vTaskDelay(pdMS_TO_TICKS(4)); }
  vidStreamers = vidStreamers - 1;
  esp_err_t e;
  if (n) { httpd_resp_set_type(r, "image/jpeg"); e = httpd_resp_send(r, (const char *)buf, n); }
  else { httpd_resp_send_500(r); e = ESP_OK; }
  free(buf);
  return e;
}

void videoServersStart() {
  fastFilesStart();
  if (!httpFiles) {
    httpd_config_t c = HTTPD_DEFAULT_CONFIG();
    c.server_port = 81;
    c.ctrl_port = 32781;
    c.stack_size = 8192;
    c.max_open_sockets = 4;
    c.lru_purge_enable = true;
    c.uri_match_fn = httpd_uri_match_wildcard;
    c.max_uri_handlers = 10;
    c.send_wait_timeout = 15;
    if (httpd_start(&httpFiles, &c) == ESP_OK) {
      httpd_uri_t u[] = {
        {"/api/list", HTTP_GET, hList, nullptr},
        {"/v/*", HTTP_GET, hDownload, nullptr}, {"/del", HTTP_POST, hDelete, nullptr},
        {"/api/mode", HTTP_GET, hMode, nullptr}, {"/api/done", HTTP_POST, hDone, nullptr},
        {"/api/dir", HTTP_GET, hDir, nullptr}, {"/api/file", HTTP_GET, hFile, nullptr},
        {"/api/remove", HTTP_POST, hFileDelete, nullptr},
      };
      for (auto &x : u) httpd_register_uri_handler(httpFiles, &x);
      httpd_uri_t model = {"/model", HTTP_POST, hModel, nullptr};
      if (!wifiOnly) httpd_register_uri_handler(httpFiles, &model);
    } else httpFiles = nullptr;
  }
  if (!httpLive && !wifiOnly) {                  // (no camera then)
    httpd_config_t c = HTTPD_DEFAULT_CONFIG();
    c.server_port = 82;
    c.ctrl_port = 32782;
    c.stack_size = 6144;
    c.max_open_sockets = 3;
    c.lru_purge_enable = true;
    c.send_wait_timeout = 5;
    if (httpd_start(&httpLive, &c) == ESP_OK) {
      httpd_uri_t u[] = { {"/stream", HTTP_GET, hStream, nullptr}, {"/snap", HTTP_GET, hSnap, nullptr} };
      for (auto &x : u) httpd_register_uri_handler(httpLive, &x);
    } else httpLive = nullptr;
  }
}

void videoServersStop() {
  webQuit = true;
  fastFilesStop();
  if (httpLive) { httpd_stop(httpLive); httpLive = nullptr; }
  if (httpFiles) { httpd_stop(httpFiles); httpFiles = nullptr; }
  webQuit = false;
  vidStreamers = 0;
}
