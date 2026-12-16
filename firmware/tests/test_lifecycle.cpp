// The video recording's state machine (rec_lifecycle.h) and microphone ownership (mic_owners.h), with the
// tasks simulated: every startup failure, a normal stop, and workers that don't exit in time.
#include "test.h"
#include "../KotobaLens/rec_lifecycle.h"
#include "../KotobaLens/mic_owners.h"

// A model of Video.ino's start/stop around the state machine, with switches to make each step fail.
struct SimRecorder {
  RecLifecycle lc;
  MicOwners mic;
  bool micHardwareOn = false;
  bool ringAllocated = false;
  bool freedUnderTask = false;     // the bug this protects against
  bool writerRunning = false, audioRunning = false;
  // failures to inject
  bool failAlloc = false, failMic = false, failWriter = false, failAudio = false;
  bool audioStuck = false, writerStuck = false;
  bool hasMic = true;

  bool micAcquire(uint8_t who) {
    if (mic.has(who)) return true;
    if (mic.needsStart(who)) { if (failMic) return false; micHardwareOn = true; }
    mic.add(who);
    return true;
  }
  void micRelease(uint8_t who) { if (mic.remove(who)) micHardwareOn = false; }

  void releaseMicIfDone() { if (lc.micReleasable()) { micRelease(MIC_VIDEO); lc.micReleased(); } }
  bool finishCleanup(bool keep) {
    releaseMicIfDone();
    if (!keep && lc.buffers) {
      if (lc.mayFreeBuffers()) { ringAllocated = false; lc.buffersFreed(); }
      else if (writerRunning || audioRunning) { /* correctly kept */ }
    }
    if (!ringAllocated && (writerRunning || audioRunning) && lc.buffers == false) freedUnderTask = true;
    return lc.finish();
  }
  bool stopCore(bool keep) {
    lc.beginStop();
    if (lc.alive & RW_AUDIO) { if (!audioStuck) { audioRunning = false; lc.workerExited(RW_AUDIO); } }
    lc.closeRing();
    releaseMicIfDone();
    if (lc.alive & RW_WRITER) { if (!writerStuck) { lc.writerFinalizing(); writerRunning = false; lc.workerExited(RW_WRITER); } }
    lc.settle();
    return finishCleanup(keep);
  }
  bool start() {
    if (!lc.begin()) return false;
    if (failAlloc) { stopCore(false); return false; }
    ringAllocated = true; lc.buffersAllocated();
    if (hasMic) { if (!micAcquire(MIC_VIDEO)) { stopCore(false); return false; } lc.micAcquired(); }
    lc.openRing();
    if (failWriter) { stopCore(false); return false; }
    writerRunning = true; lc.workerStarted(RW_WRITER);
    if (lc.micHeld) {
      if (failAudio) { stopCore(false); return false; }
      audioRunning = true; lc.workerStarted(RW_AUDIO);
    }
    return lc.commit();
  }
  // videoLoop's check while STALLED
  void lateExit() {
    if (audioRunning && audioStuck) { audioRunning = false; audioStuck = false; lc.workerExited(RW_AUDIO); }
    if (writerRunning && writerStuck) { writerRunning = false; writerStuck = false; lc.workerExited(RW_WRITER); }
    if (lc.state == REC_STALLED) finishCleanup(false);
  }
  bool clean() const { return lc.state == REC_IDLE && !micHardwareOn && mic.none() && !writerRunning && !audioRunning; }
};

TEST(rec_normal_start_and_stop) {
  SimRecorder r;
  CHECK(r.start());
  CHECK_EQ(r.lc.state, REC_RECORDING);
  CHECK(r.micHardwareOn);
  CHECK(r.stopCore(false));
  CHECK(r.clean());
  CHECK(!r.ringAllocated);
  CHECK(!r.freedUnderTask);
}

TEST(rec_without_microphone_records_silently) {
  SimRecorder r; r.hasMic = false;
  CHECK(r.start());
  CHECK(!(r.lc.alive & RW_AUDIO));
  CHECK(r.stopCore(false));
  CHECK(r.clean());
}

TEST(rec_startup_failures_roll_back) {
  for (int which = 0; which < 4; which++) {
    SimRecorder r;
    r.failAlloc = which == 0; r.failMic = which == 1; r.failWriter = which == 2; r.failAudio = which == 3;
    CHECK(!r.start());
    CHECK(!r.lc.recordingActive());
    CHECK(r.clean());                   // microphone off, no task, IDLE
    CHECK(!r.ringAllocated);
    CHECK(!r.lc.ringOpen);
    // and a later start works
    r.failAlloc = r.failMic = r.failWriter = r.failAudio = false;
    CHECK(r.start());
    CHECK(r.stopCore(false));
    CHECK(r.clean());
  }
}

TEST(rec_audio_task_failure_releases_microphone_at_once) {
  SimRecorder r; r.failAudio = true;
  CHECK(!r.start());
  CHECK(!r.micHardwareOn);
  CHECK(r.mic.none());
}

TEST(rec_stuck_writer_keeps_memory_and_blocks_new_start) {
  SimRecorder r;
  CHECK(r.start());
  r.writerStuck = true;
  CHECK(!r.stopCore(false));
  CHECK_EQ(r.lc.state, REC_STALLED);
  CHECK(r.ringAllocated);              // never freed while the writer can reach it
  CHECK(!r.freedUnderTask);
  CHECK(!r.micHardwareOn);             // the sound task did exit: the microphone is back
  CHECK(!r.start());                   // no new recording on top of the old one
  r.lateExit();
  CHECK(r.clean());
  CHECK(!r.ringAllocated);
  CHECK(r.start());
}

TEST(rec_stuck_audio_keeps_microphone_until_it_exits) {
  SimRecorder r;
  CHECK(r.start());
  r.audioStuck = true;
  CHECK(!r.stopCore(false));
  CHECK_EQ(r.lc.state, REC_STALLED);
  CHECK(r.micHardwareOn);              // still read by the sound task: not switched off under it
  CHECK(r.ringAllocated);
  CHECK(!r.lc.ringOpen);               // but nothing more goes into the buffer
  r.lateExit();
  CHECK(r.clean());
}

TEST(rec_rolling_keeps_buffers) {
  SimRecorder r;
  CHECK(r.start());
  CHECK(r.stopCore(true));             // next file of the same recording
  CHECK(r.ringAllocated);
  CHECK_EQ(r.lc.state, REC_IDLE);
  CHECK(r.start());
  CHECK(r.stopCore(false));
  CHECK(r.clean());
  CHECK(!r.ringAllocated);
}

TEST(rec_stop_is_idempotent) {
  SimRecorder r;
  CHECK(r.start());
  CHECK(r.stopCore(false));
  CHECK(r.stopCore(false));
  CHECK(r.clean());
}

TEST(rec_commit_requires_writer_and_open_ring) {
  RecLifecycle lc;
  CHECK(lc.begin());
  CHECK(!lc.commit());
  lc.openRing();
  CHECK(!lc.commit());
  lc.workerStarted(RW_WRITER);
  CHECK(lc.commit());
  CHECK(!lc.begin());
}

TEST(mic_owner_release_exactly_once) {
  MicOwners m;
  CHECK(m.needsStart(MIC_TALK));
  m.add(MIC_TALK);
  CHECK(!m.needsStart(MIC_VIDEO));
  m.add(MIC_VIDEO);
  CHECK(!m.remove(MIC_TALK));          // video still uses it
  CHECK(!m.remove(MIC_TALK));          // a second release is a no-op, not a lost reference
  CHECK(m.has(MIC_VIDEO));
  CHECK(m.remove(MIC_VIDEO));          // last owner: switch off
  CHECK(!m.remove(MIC_VIDEO));
  CHECK(m.none());
}

TEST(mic_failed_acquire_leaves_nothing_held) {
  SimRecorder r; r.failMic = true;
  CHECK(!r.micAcquire(MIC_VOICE));
  CHECK(r.mic.none());
  r.micRelease(MIC_VOICE);             // releasing after a failed acquire does nothing
  CHECK(r.mic.none());
  CHECK(!r.micHardwareOn);
}

// The phone disconnects (Ble.ino only sets a flag; loop() calls abortRecording): only the talk recording's
// microphone reference goes; a video and "Hi ESP" that share the microphone keep it.
TEST(ble_disconnect_during_each_state) {
  struct Clip { MicOwners mic; bool talking = false; bool pending = false; bool micOn = false;
    void acquire(uint8_t w) { if (mic.needsStart(w)) micOn = true; mic.add(w); }
    void release(uint8_t w) { if (mic.remove(w)) micOn = false; }
    void onDisconnect() { pending = true; }                         // the callback (may run more than once)
    void loop() { if (pending) { pending = false; if (talking) { talking = false; release(MIC_TALK); } } }
  };
  { Clip c; c.acquire(MIC_TALK); c.talking = true;                 // talking
    c.onDisconnect(); c.onDisconnect(); c.loop(); c.loop();
    CHECK(!c.talking); CHECK(!c.micOn); CHECK(c.mic.none()); }
  { Clip c; c.acquire(MIC_VIDEO); c.acquire(MIC_TALK); c.talking = true;   // talking during a video (not allowed
    c.onDisconnect(); c.loop();                                    // today, but must not break the video's mic)
    CHECK(c.micOn); CHECK(c.mic.has(MIC_VIDEO)); CHECK(!c.mic.has(MIC_TALK)); }
  { Clip c; c.acquire(MIC_VOICE);                                  // "Hi ESP" listening, not recording
    c.onDisconnect(); c.loop();
    CHECK(c.micOn); CHECK(c.mic.has(MIC_VOICE)); }
  { Clip c; c.onDisconnect(); c.loop(); CHECK(c.mic.none()); CHECK(!c.micOn); }   // idle
}
