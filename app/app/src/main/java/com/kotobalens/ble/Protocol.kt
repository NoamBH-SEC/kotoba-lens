package com.kotobalens.ble

import java.util.UUID

/** Bluetooth messages between the clip and the phone. Must match firmware/KotobaLens/protocol.h. */
object Protocol {
    val SERVICE: UUID = UUID.fromString("7d1a0001-5b3c-4e2a-9f10-6a1c2b3d4e5f")
    val TX: UUID = UUID.fromString("7d1a0002-5b3c-4e2a-9f10-6a1c2b3d4e5f")   // clip -> phone (notify)
    val RX: UUID = UUID.fromString("7d1a0003-5b3c-4e2a-9f10-6a1c2b3d4e5f")   // phone -> clip (write)

    val BATTERY_SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    val BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
    val DEVICE_INFO: UUID = UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")
    val FIRMWARE_REV: UUID = UUID.fromString("00002a26-0000-1000-8000-00805f9b34fb")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    // Clip -> phone
    const val MSG_PHOTO_BEGIN = 0x01
    const val MSG_PHOTO_CHUNK = 0x02
    const val MSG_PHOTO_END = 0x03
    const val MSG_MIC_BEGIN = 0x04
    const val MSG_MIC_CHUNK = 0x05
    const val MSG_MIC_END = 0x06
    const val MSG_EVENT = 0x07
    const val MSG_STATUS = 0x08
    const val MSG_OTA_ACK = 0x09
    const val MSG_LOG = 0x0A
    const val MSG_PHOTO_READY = 0x0B   // Wi-Fi photo mode: fetch the photo from the clip over Wi-Fi

    // Phone -> clip
    const val CMD_SET_CONFIG = 0x10
    const val CMD_CAPTURE = 0x11
    const val CMD_PAUSE = 0x12
    const val CMD_RECORD = 0x13
    const val RECORD_UNTIL_QUIET = 1      // CMD_RECORD flag: stop when you stop speaking
    const val CMD_SPK_BEGIN = 0x14
    const val CMD_SPK_CHUNK = 0x15
    const val CMD_SPK_END = 0x16
    const val CMD_BEEP = 0x17
    const val CMD_OTA_BEGIN = 0x18
    const val CMD_OTA_CHUNK = 0x19
    const val CMD_OTA_END = 0x1A
    const val CMD_OTA_ABORT = 0x1B
    const val CMD_GET_STATUS = 0x1C
    const val CMD_STOP_RECORD = 0x1D
    const val CMD_SLEEP = 0x1E
    const val CMD_SD_CHECK = 0x1F      // look for a microSD card now
    const val CMD_WIFI_SET = 0x20      // [ssid length][ssid][password length][password]
    const val CMD_WIFI = 0x21          // [on]
    const val CMD_PHOTO_DONE = 0x22    // [id] got the photo (Wi-Fi, or one from the card): the clip may forget it
    const val CMD_VIDEO = 0x23         // [action]: VIDEO_STOP, VIDEO_START, VIDEO_NEW_KEY, VIDEO_WIFI_ONLY
    const val CMD_SPK_STOP = 0x24      // stop the speech on the clip's speaker (older firmware ignores it)
    const val VIDEO_STOP = 0
    const val VIDEO_START = 1
    const val VIDEO_NEW_KEY = 2
    const val VIDEO_WIFI_ONLY = 3    // restart with only Wi-Fi on, for a download; answered with EV_WIFI_ONLY

    // Events
    const val EV_PRESS_1 = 1
    const val EV_PRESS_2 = 2
    const val EV_TALK_START = 3
    const val EV_PAUSE = 4
    const val EV_PAIRING = 5
    const val EV_TALK_END = 6
    const val EV_SLEEPING = 7
    const val EV_CAPTURE = 9         // voice "Kotoba start capturing Japanese": arg 1 (also after a resume made while the phone was away)
    const val EV_WIFI_ONLY = 10      // 1 restarting now with only Wi-Fi on, 0 not now
    const val EV_VIDEO = 8           // 1 started, 0 stopped, 2 card full, 3 couldn't start, 4 card error

    // Photo reasons
    const val REASON_AUTO = 0
    const val REASON_BUTTON = 1
    const val REASON_REQUEST = 2
    const val REASON_QUEUED = 3      // taken while the phone was away, kept on the clip's microSD card

    // Audio codecs
    const val CODEC_PCM16 = 0
    const val CODEC_MULAW = 1

    // Beeps
    const val BEEP_READY = 1
    const val BEEP_PAUSED = 2
    const val BEEP_ERROR = 3
    const val BEEP_QUIZ = 4

    // Update states
    const val OTA_RECEIVING = 0
    const val OTA_VERIFIED = 1
    const val OTA_BAD_CHECKSUM = 2
    const val OTA_TOO_BIG = 3
    const val OTA_FLASH_ERROR = 4
    const val OTA_RESEND = 5
}

fun get32(b: ByteArray, o: Int): Long =
    ((b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
        ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24))

fun get16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

fun put32(b: ByteArray, o: Int, v: Long) {
    b[o] = (v and 0xFF).toByte(); b[o + 1] = ((v shr 8) and 0xFF).toByte()
    b[o + 2] = ((v shr 16) and 0xFF).toByte(); b[o + 3] = ((v shr 24) and 0xFF).toByte()
}

fun put16(b: ByteArray, o: Int, v: Int) {
    b[o] = (v and 0xFF).toByte(); b[o + 1] = ((v shr 8) and 0xFF).toByte()
}
