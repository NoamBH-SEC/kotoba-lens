package com.kotobalens

import com.kotobalens.ble.Protocol
import com.kotobalens.ble.get16
import com.kotobalens.ble.get32
import com.kotobalens.ble.put16
import com.kotobalens.ble.put32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The app and the clip must agree on every message number (firmware/KotobaLens/protocol.h). */
class ProtocolTest {
    private val numbers = Regex("(MSG|CMD|EV|REASON|CODEC|OTA|VIDEO)_[A-Z0-9_]+")
    private fun firmwareDefines(): Map<String, Int> {
        val f = listOf("../../firmware/KotobaLens/protocol.h", "../firmware/KotobaLens/protocol.h").map(::File).first { it.exists() }
        val re = Regex("""^#define\s+((?:MSG|CMD|EV|REASON|CODEC|OTA|VIDEO)_[A-Z0-9_]+)\s+(0x[0-9A-Fa-f]+|\d+)""")
        return f.readLines().mapNotNull { re.find(it.trim()) }.associate { m ->
            val v = m.groupValues[2]
            m.groupValues[1] to (if (v.startsWith("0x")) v.substring(2).toInt(16) else v.toInt())
        }
    }

    @Test fun everyFirmwareNumberMatchesTheApp() {
        val fw = firmwareDefines()
        assertTrue("protocol.h wasn't read", fw.size > 40)
        for ((name, value) in fw) {
            val field = Protocol::class.java.getDeclaredField(name)
            assertEquals("$name differs between protocol.h and Protocol.kt", value, field.getInt(null))
        }
    }

    /** And the other way round: the app has no number the clip doesn't know. */
    @Test fun theAppHasNoNumberTheFirmwareLacks() {
        val fw = firmwareDefines()
        val app = Protocol::class.java.declaredFields.map { it.name }.filter { numbers.matches(it) }
        assertTrue("Protocol.kt wasn't read", app.size > 40)
        assertEquals("only in Protocol.kt", emptyList<String>(), app.filter { it !in fw })
    }

    @Test fun littleEndianRoundTrip() {
        val b = ByteArray(6)
        put32(b, 1, 0xDEADBEEFL)
        assertEquals(0xDEADBEEFL, get32(b, 1))
        assertEquals(0xEF.toByte(), b[1])                // lowest byte first, like the ESP32
        val c = ByteArray(2); put16(c, 0, 0xABCD)
        assertEquals(0xABCD, get16(c, 0))
        assertEquals(0xCD.toByte(), c[0])
    }
}
