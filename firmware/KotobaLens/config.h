// =====================================================================
//  Kotoba Lens clip - hardware settings.
//  Everything else (level, voices, modes, timing) is set in the phone app.
// =====================================================================
#pragma once

// Name your phone sees when it looks for the clip.
#define DEVICE_NAME "Kotoba Lens"

// ---- Optional parts -----------------------------------------------------
// You don't need to change these: turn them on in the app instead
// (Settings > Clip hardware). The app's choice is saved on the clip.
// These are only the starting values before the app has connected.
// Amplifier + speaker on D1/D2/D3 (guide Step 8).
#define SPEAKER_FITTED          false
// Two 100 kOhm resistors from BAT+ to D4 to GND (guide Step 10).
#define BATTERY_DIVIDER_FITTED  false
// The camera board's built-in microphone. No soldering needed.
#define MIC_ENABLED             true

// ---- Pins (change only if you wired differently) ------------------------
#define PIN_BUTTON      D0   // push button to GND (the BOOT button also works)
#define PIN_I2S_BCLK    D1   // amplifier BCLK
#define PIN_I2S_LRC     D2   // amplifier LRC
#define PIN_I2S_DOUT    D3   // amplifier DIN
#define PIN_BATTERY     D4   // middle of the battery resistor divider
#define PIN_LED         21   // the XIAO's small orange LED (on when LOW). Also the microSD card's
                             // chip select, so the LED stays off while a card is in use.
#define PIN_MIC_CLK     42   // built into the camera board
#define PIN_MIC_DATA    41   // built into the camera board
#define PIN_SD_SCK      7    // microSD slot on the camera board (D8)
#define PIN_SD_MISO     8    // (D9)
#define PIN_SD_MOSI     9    // (D10)
#define PIN_SD_CS       21

// ---- Camera ---------------------------------------------------------------
#define CAMERA_UPSIDE_DOWN false   // only the starting value: the app's "Flip the picture" changes it

// ---- Power saving (explained in the guide) --------------------------------
// The Bluetooth protocol's version, in the status ("proto"). Raise it when messages change, so the app can
// tell an older clip to update. 2: pause kept on the clip, speech model over Wi-Fi.
#define PROTOCOL_VERSION          2
// A new firmware is kept only after it has run this long with the phone connected; before that, a crash
// or restart rolls it back to the previous one.
#define CONFIRM_AFTER_MS          (3UL * 60 * 1000)
// ---- Limits (named so a change in one place can't quietly break another) ----
// The settings text the app sends (CMD_SET_CONFIG), including its end byte. The app's is about 330 bytes; a
// longer one is rejected as a whole (nothing applied, the app's log says why), so raise this before adding
// many more settings.
#define CONFIG_JSON_MAX           400
// Room for the status text the clip sends. The text itself must fit one Bluetooth packet (MTU 517 - 3 =
// 514 bytes; it's about 450 today): the clip logs a warning if it doesn't.
#define STATUS_JSON_MAX           700
#define LOG_LINE_MAX              290        // one activity log line sent to the phone
#define LOG_KEEP                  30         // log lines kept while the phone is away
#define LOG_KEEP_LEN              120        // ...each cut to this length
#define NOTIFY_RETRIES            200        // a full Bluetooth buffer is retried this many times...
#define NOTIFY_RETRY_MS           3          // ...this far apart (600 ms at most)
#define PAIRING_WINDOW_MS         120000UL   // holding the button 6 s opens pairing for this long
#define SD_QUEUE_MAX              400        // photos kept on the card while the phone is away
#define SD_PHOTO_MAX              400000     // a queued photo bigger than this is treated as damaged
#define OTA_ACK_EVERY             16384      // the clip confirms an update's progress every this many bytes
#define WIFI_JOIN_TIMEOUT_MS      15000UL    // joining a network takes longer than this: try again later
#define WIFI_PHOTO_FETCH_MS       20000UL    // the phone must fetch a Wi-Fi photo within this time

#define CPU_MHZ                   80   // 80 saves power; 160 or 240 if anything feels slow
#define SLEEP_AFTER_DISCONNECT_MIN 10  // deep sleep if no phone for this long; button wakes it

// ---- Test firmware only ---------------------------------------------------
// 1 builds the offline voice command test (Voice.ino, "Milestone 1"): after "Hi ESP" the clip's own MultiNet
// listens for 5 s and logs what it heard; nothing is done and nothing goes to the phone. Releases keep 0; the
// GitHub build sets it with the "probe" option of a manual run.
#ifndef OFFLINE_CMD_PROBE
#define OFFLINE_CMD_PROBE 0
#endif
