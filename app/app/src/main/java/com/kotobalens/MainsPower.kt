package com.kotobalens

import android.content.Context
import android.telephony.TelephonyManager
import java.util.Locale

/** How fast lamps on mains power flicker: twice 50 or twice 60 times a second, depending on the country. */
object MainsPower {
    // The countries and places with 60 Hz; everywhere else has 50. Japan has both (60 in the west: Osaka, Kyoto, Nagoya).
    private val SIXTY = "US CA MX GT BZ SV HN NI CR PA CU DO PR VI BS BM KY AW CW TT CO VE EC PE BR SR GY KR TW PH SA GU MP AS PW FM MH LR".split(' ').toSet()

    fun forCountry(code: String) = if (code.uppercase(Locale.ROOT) in SIXTY) 60 else 50

    /** The setting, or by the country of the mobile network, the SIM or the phone's language. */
    fun hz(ctx: Context): Int {
        val chosen = Settings.get(ctx).videoMains
        if (chosen == 50 || chosen == 60) return chosen
        val tm = runCatching { ctx.getSystemService(TelephonyManager::class.java) }.getOrNull()
        val code = listOf({ tm?.networkCountryIso }, { tm?.simCountryIso }, { Locale.getDefault().country })
            .firstNotNullOfOrNull { f -> runCatching { f() }.getOrNull()?.takeIf { it.length == 2 } } ?: ""
        return forCountry(code)
    }
}
