package com.kotobalens

import android.content.Context
import com.kotobalens.data.SettingsBackup
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsBackupTest {
    private fun prefs(name: String) = RuntimeEnvironment.getApplication().getSharedPreferences(name, Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    /** A new setting has to be put in one of the lists: in a backup, or left out on purpose. */
    @Test fun everySettingIsListedWithItsKind() {
        val src = listOf("src/main/java/com/kotobalens/Settings.kt", "app/src/main/java/com/kotobalens/Settings.kt").map(::File).first { it.exists() }
            .readText().substringBefore("companion object {")
        val kinds = mapOf("s" to SettingsBackup.TEXTS, "i" to SettingsBackup.NUMBERS, "f" to SettingsBackup.DECIMALS, "b" to SettingsBackup.SWITCHES)
        val found = Regex("\\b([sifb])\\(\"(\\w+)\",").findAll(src).map { it.groupValues[2] to it.groupValues[1] }.toSet()
        assertTrue("Settings.kt wasn't read", found.size > 80)
        for ((key, kind) in found) assertTrue("\"$key\" ($kind) is in no list of SettingsBackup", key in kinds.getValue(kind) || key in SettingsBackup.LEFT_OUT)
        val other = Regex("(?:\\bsecret|setSecret|p\\.getLong|p\\.getString|p\\.getStringSet)\\(\"(\\w+)\"").findAll(src).map { it.groupValues[1] }.toSet()
        for (key in other) assertTrue("\"$key\" has to be left out", key in SettingsBackup.LEFT_OUT)
        val all = kinds.values.flatten()
        assertEquals("one kind each", all.size, all.toSet().size)
        assertEquals("in a backup and left out", emptySet<String>(), all.toSet() intersect SettingsBackup.LEFT_OUT)
    }

    @Test fun secretsNeverGoIntoABackup() {
        val p = prefs("a")
        p.edit().putString("apiKey", "SECRET").putString("githubToken", "SECRET").putString("clipNetworks", "SECRET").putString("homeWifiPass", "SECRET")
            .putString("theme", "light").putInt("level", 3).putFloat("androidRate", 1.1f).putBoolean("extras", true).commit()
        val o = SettingsBackup.write(p)
        assertFalse(o.toString().contains("SECRET"))
        assertEquals(setOf("theme", "level", "androidRate", "extras"), o.keys().asSequence().toSet())
        val q = prefs("b"); val e = q.edit()
        assertEquals(4, SettingsBackup.read(JSONObject(o.toString()), q, e)); e.commit()
        assertEquals("light", q.getString("theme", "")); assertEquals(3, q.getInt("level", 0))
        assertEquals(1.1f, q.getFloat("androidRate", 0f)); assertTrue(q.getBoolean("extras", false))
    }

    /** A value of the wrong kind would crash the app when it's read, and a file must not choose where updates come from. */
    @Test fun onlyKnownSettingsOfTheRightKind() {
        val q = prefs("c"); val e = q.edit()
        val n = SettingsBackup.read(JSONObject("""{"level":"three","theme":5,"extras":"yes","dayEndHour":7.5,"historyDays":99999999999,"githubRepo":"someone/else",
            "apiKey":"x","madeUp":true,"androidRate":1}"""), q, e); e.commit()
        assertEquals(1, n); assertEquals(setOf("androidRate"), q.all.keys); assertEquals(1f, q.getFloat("androidRate", 0f))
    }

    @Test fun privacyIsNeverLoosened() {
        val q = prefs("d"); q.edit().putBoolean("blurFaces", true).putString("privacyPlaces", """[{"n":"Home"}]""").commit()
        val o = JSONObject().put("blurFaces", false).put("privacyPlaces", "[]")
        q.edit().also { SettingsBackup.read(o, q, it) }.commit()
        assertTrue(q.getBoolean("blurFaces", false)); assertEquals("""[{"n":"Home"}]""", q.getString("privacyPlaces", ""))
        val fresh = prefs("e")
        fresh.edit().also { SettingsBackup.read(JSONObject().put("blurFaces", true).put("privacyPlaces", """[{"n":"Work"}]"""), fresh, it) }.commit()
        assertTrue(fresh.getBoolean("blurFaces", false)); assertEquals("""[{"n":"Work"}]""", fresh.getString("privacyPlaces", ""))
    }
}
