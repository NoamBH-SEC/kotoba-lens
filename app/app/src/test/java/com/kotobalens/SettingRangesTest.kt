package com.kotobalens

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.reflect.KMutableProperty0

/** What you can type for a setting, what is kept and what the clip is sent are the same (the clip's own ranges: ClipConfigLimitsTest). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingRangesTest {
    @Test fun everyValueTheClipAcceptsIsKeptAndSent() {
        val s = Settings.get(RuntimeEnvironment.getApplication())
        val all: Map<String, KMutableProperty0<Int>> = mapOf("checkSec" to s::checkSec, "minGapSec" to s::minGapSec, "maxQuietSec" to s::maxQuietSec,
            "threshold" to s::threshold, "restMin" to s::restMin, "restCheckMin" to s::restCheckMin, "awayMin" to s::awayMin)
        for ((name, p) in all) {
            val was = p.get()
            val range = Settings.ClipLimits.all[name]!!
            for (v in listOf(range.first, range.last)) {
                p.set(v)
                assertEquals(name, v, p.get())
                assertEquals("$name as sent", v, JSONObject(s.clipConfigJson()).getInt(name))
            }
            p.set(range.last + 1); assertEquals("$name, too much", range.last, p.get())
            p.set(range.first - 1); assertEquals("$name, too little", range.first, p.get())
            p.set(was)
        }
    }
}
