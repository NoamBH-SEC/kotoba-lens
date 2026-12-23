package com.kotobalens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The app must keep every setting it sends inside the range the clip accepts, or the clip rejects them all. */
class ClipConfigLimitsTest {
    private fun firmwareRules(): Map<String, Pair<Double, Double>> {
        val f = listOf("../../firmware/KotobaLens/config_parse.h", "../firmware/KotobaLens/config_parse.h").map(::File).first { it.exists() }
        val re = Regex("""\{"(\w+)",\s*CK_INT,\s*([\d.]+),\s*([\d.]+)\}""")
        return re.findAll(f.readText()).associate { it.groupValues[1] to (it.groupValues[2].toDouble() to it.groupValues[3].toDouble()) }
    }

    @Test fun appRangesMatchFirmware() {
        val fw = firmwareRules()
        assertTrue("found the firmware's rules", fw.size >= 10)
        for ((k, r) in Settings.ClipLimits.all) {
            val (lo, hi) = fw[k] ?: error("$k is not checked by the firmware")
            assertTrue("$k: app range $r must lie inside the clip's $lo..$hi", r.first >= lo && r.last <= hi)
        }
        // Every whole-number setting the firmware checks (except the clock) has an app-side range
        assertEquals(fw.keys - "epoch", Settings.ClipLimits.all.keys)
    }

    /** The wake words are sent by position: the app, the firmware and the packed speech model must agree. */
    @Test fun wakeWordsMatchFirmwareAndModel() {
        fun read(p: String) = listOf("../../$p", "../$p").map(::File).first { it.exists() }.readText()
        val table = read("firmware/KotobaLens/Voice.ino").substringAfter("WAKE_WORDS[] = {").substringBefore("};")
        val fw = Regex("""\{"(\w+)",\s*"([^"]+)"\}""").findAll(table).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertEquals(fw.map { it.second }, WakeWords.names)
        assertEquals(WakeWords.names.lastIndex, Settings.ClipLimits.ww.last)
        val packed = read(".github/workflows/build.yml").substringAfter("for w in ").substringBefore(";").split(' ')
        assertEquals(fw.map { it.first }, packed)
    }
}
