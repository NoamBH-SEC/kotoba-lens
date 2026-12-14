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
#define CPU_MHZ                   80   // 80 saves power; 160 or 240 if anything feels slow
#define SLEEP_AFTER_DISCONNECT_MIN 10  // deep sleep if no phone for this long; button wakes it
