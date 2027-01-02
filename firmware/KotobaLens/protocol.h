// Bluetooth messages between the clip and the phone app.
// The app has the same numbers in Protocol.kt - change both together.
#pragma once

#define SERVICE_UUID   "7d1a0001-5b3c-4e2a-9f10-6a1c2b3d4e5f"
#define TX_CHAR_UUID   "7d1a0002-5b3c-4e2a-9f10-6a1c2b3d4e5f"  // clip -> phone (notify)
#define RX_CHAR_UUID   "7d1a0003-5b3c-4e2a-9f10-6a1c2b3d4e5f"  // phone -> clip (write)

// Clip -> phone (first byte of each notification)
#define MSG_PHOTO_BEGIN  0x01  // [id][len u32][reason u8][diff u8][taken at, unix time u32]
#define MSG_PHOTO_CHUNK  0x02  // [id][offset u32][bytes...]
#define MSG_PHOTO_END    0x03  // [id][crc32 u32]
#define MSG_MIC_BEGIN    0x04  // [id][len u32][rate u16][codec u8][purpose u8]
#define MSG_MIC_CHUNK    0x05  // [id][offset u32][bytes...]
#define MSG_MIC_END      0x06  // [id][crc32 u32]
#define MSG_EVENT        0x07  // [event u8][arg u8]
#define MSG_STATUS       0x08  // [json text]
#define MSG_OTA_ACK      0x09  // [offset u32][state u8]
#define MSG_LOG          0x0A  // [text]
#define MSG_PHOTO_READY  0x0B  // Wi-Fi photo mode: [id][len u32][reason u8][diff u8][taken at u32]
                               // the phone fetches it from http://<ip>/photo?id=<id>&t=<token>

// Phone -> clip
#define CMD_SET_CONFIG   0x10  // [json text]
#define CMD_CAPTURE      0x11  // take and send a photo now
#define CMD_PAUSE        0x12  // [on u8]
#define CMD_RECORD       0x13  // [max ms u16][purpose u8][flags u8, may be missing: RECORD_UNTIL_QUIET]
#define CMD_SPK_BEGIN    0x14  // [len u32][rate u16][codec u8]
#define CMD_SPK_CHUNK    0x15  // [offset u32][bytes...]
#define CMD_SPK_END      0x16  // play it
#define CMD_BEEP         0x17  // [kind u8]
#define CMD_OTA_BEGIN    0x18  // [size u32][sha256 32 bytes]
#define CMD_OTA_CHUNK    0x19  // [offset u32][bytes...]
#define CMD_OTA_END      0x1A
#define CMD_OTA_ABORT    0x1B
#define CMD_GET_STATUS   0x1C
#define CMD_STOP_RECORD  0x1D
#define CMD_SLEEP        0x1E
#define CMD_SD_CHECK     0x1F  // look for a microSD card now
#define CMD_WIFI_SET     0x20  // [ssid length u8][ssid][password length u8][password]
#define CMD_WIFI         0x21  // [on u8] use Wi-Fi for photos (only while the phone is connected)
#define CMD_PHOTO_DONE   0x22  // [id] the phone has the photo (Wi-Fi, or a queued one over Bluetooth); a queued one is deleted from the card
#define CMD_VIDEO        0x23  // [action u8]: VIDEO_STOP, VIDEO_START, VIDEO_NEW_KEY or VIDEO_WIFI_ONLY

#define CMD_SPK_STOP     0x24  // stop the speech that is playing or waiting (firmware before 2.0.160 ignores it)

// CMD_RECORD flags
#define RECORD_UNTIL_QUIET 1   // stop when the person stops speaking (at max ms at the latest)

// CMD_VIDEO actions
#define VIDEO_STOP       0
#define VIDEO_START      1     // record to the microSD card
#define VIDEO_NEW_KEY    2     // new password for the clip's video page (old links stop working)
#define VIDEO_WIFI_ONLY  3     // restart with only Wi-Fi on, to send files fast; answered with EV_WIFI_ONLY

// Events (MSG_EVENT)
#define EV_PRESS_1       1   // one press
#define EV_PRESS_2       2   // two presses
#define EV_TALK_START    3   // three presses: recording started
#define EV_PAUSE         4   // arg: 1 paused, 0 resumed
#define EV_PAIRING       5   // pairing mode opened
#define EV_TALK_END      6   // recording finished, audio follows
#define EV_SLEEPING      7   // going to deep sleep
#define EV_VIDEO         8   // arg: 1 recording started, 0 stopped, 2 stopped because the card is full,
                             //      3 couldn't start (no card / camera), 4 card error while recording
#define EV_CAPTURE       9   // voice command: arg 1 = start or resume capturing in Japanese mode (0 from 2.0.98 only: pause)
#define EV_WIFI_ONLY     10  // arg: 1 restarting now with only Wi-Fi on, 0 not now (the log says why)

// Photo reasons
#define REASON_AUTO      0
#define REASON_BUTTON    1
#define REASON_REQUEST   2
#define REASON_QUEUED    3   // taken while the phone was away, kept on the microSD card

// Audio codecs
#define CODEC_PCM16      0
#define CODEC_MULAW      1

// OTA states (MSG_OTA_ACK)
#define OTA_RECEIVING    0
#define OTA_VERIFIED     1   // checksum matched, restarting into new firmware
#define OTA_BAD_CHECKSUM 2
#define OTA_TOO_BIG      3
#define OTA_FLASH_ERROR  4
#define OTA_RESEND       5   // offset = where to continue from
