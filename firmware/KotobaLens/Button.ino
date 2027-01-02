// Kotoba Lens clip firmware: the button.
// Part of the KotobaLens sketch: the Arduino tools join every .ino here into one file, KotobaLens.ino
// first and then the rest in name order, so shared state and types live in KotobaLens.ino.

// ---------------------------------------------------------------------
//  Button: 1, 2 or 3 presses, hold 2 s, hold 6 s
// ---------------------------------------------------------------------
ButtonEvent readButton() {
  static bool down = false, longSent = false;
  static uint32_t downAt = 0, lastUp = 0;
  static int clicks = 0;
  bool pressed = digitalRead(PIN_BUTTON) == LOW || digitalRead(0) == LOW;
  uint32_t now = millis();
  if (pressed && !down) { down = true; downAt = now; longSent = false; }
  if (pressed && down && !longSent && now - downAt > 6000) { longSent = true; clicks = 0; return BTN_HOLD_LONG; }
  if (!pressed && down) {
    down = false;
    uint32_t held = now - downAt;
    if (longSent) return BTN_NONE;
    if (held > 2000) { clicks = 0; return BTN_HOLD_SHORT; }
    if (held > 30) {
      if (talking()) { clicks = 0; return BTN_SINGLE; }   // stop talking right away
      clicks++;
      lastUp = now;
    }
  }
  if (!down && clicks > 0 && now - lastUp > 450) {
    int c = clicks;
    clicks = 0;
    return c >= 4 ? BTN_QUAD : (c == 3 ? BTN_TRIPLE : (c == 2 ? BTN_DOUBLE : BTN_SINGLE));
  }
  return BTN_NONE;
}

// Pause or resume taking photos from the clip itself (button hold, voice). Video isn't affected.
// The app hears about it (EV_PAUSE), so its screens, the watch and the location privacy pause follow.
// Remembers a pause or resume made while the phone is away (kept through a restart), so the app follows it later.
void setPauseAway(uint8_t k) {
  if (pauseAway == k) return;
  pauseAway = k;
  prefs.putUChar("pawy", k);
}

void setPausedFromClip(bool p) {
  if (!secured) setPauseAway(p ? 1 : 2);
  if (paused == p) { beepKind(p ? 2 : 1); sendEvent(EV_PAUSE, p ? 1 : 0); return; }   // already so: just confirm
  paused = p;
  prefs.putBool("paused", paused);
  if (paused) cameraStop();
  sendEvent(EV_PAUSE, paused ? 1 : 0);
  beepKind(paused ? 2 : 1);
  if (secured) sendStatus();
}

void handleButton(ButtonEvent e) {
  if (e == BTN_NONE) return;
  if (e == BTN_HOLD_LONG) { openPairing(); return; }
  if (e == BTN_QUAD) {                         // video works without the phone too
    if (vidRec) videoStopRecording("stopped with the button"); else videoStartRecording(true);
    return;
  }
  if (!secured) {                              // no phone: of the rest, only pausing works
    if (e == BTN_HOLD_SHORT) {
      bool p = awayHoldPauses(paused, pauseAway);
      setPausedFromClip(p);
      sendLog(p ? "Paused with the button" : "Resumed with the button");   // (kept for the app's log until the phone is back)
    } else beepKind(3);
    return;
  }
  switch (e) {
    case BTN_SINGLE:
      if (talking()) { stopRecording(); break; }
      sendEvent(EV_PRESS_1, 0);
      captureNow(REASON_BUTTON);
      lastChangeMs = millis();                 // you're wearing it: stop resting
      if (resting) { resting = false; sendStatus(); }
      break;
    case BTN_DOUBLE: sendEvent(EV_PRESS_2, 0); break;
    case BTN_TRIPLE:
      if (micOk && !vidRec) { sendEvent(EV_TALK_START, 1); startRecording(8000, 1); }
      else beepKind(3);
      break;
    case BTN_HOLD_SHORT:
      setPausedFromClip(!paused);
      break;
    default: break;
  }
}
