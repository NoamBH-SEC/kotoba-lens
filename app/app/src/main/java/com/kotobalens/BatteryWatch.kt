package com.kotobalens

/**
 * Decides when to warn that the clip's battery is low: once at [LOW] and once at [VERY_LOW] percent. A level has to
 * last for a while first (the voltage dips for a moment while the clip records or sends), and it only warns again after
 * the battery has been charged. No Android code, so it is unit tested.
 */
class BatteryWatch {
    private var warnedAt = NEVER          // the level it last warned for
    private var lowSince = -1L

    /** True while there is a warning that still holds. */
    val low get() = warnedAt != NEVER

    /**
     * One reading: [percent] and [millivolts] as the clip said, at [now] (milliseconds, any clock that only goes up).
     * Returns the percentage to warn about, or null.
     */
    fun reading(percent: Int, millivolts: Int, now: Long): Int? {
        // Not a battery: the wires aren't connected, whatever the setting says
        if (percent !in 0..100 || millivolts < REAL_MV) { lowSince = -1; return null }
        if (percent >= CHARGED) { warnedAt = NEVER; lowSince = -1; return null }
        val level = if (percent <= VERY_LOW) VERY_LOW else if (percent <= LOW) LOW else NEVER
        if (level >= warnedAt) { lowSince = -1; return null }          // fine, or said already
        if (lowSince < 0) { lowSince = now; return null }
        if (now - lowSince < LASTS_MS) return null
        warnedAt = level; lowSince = -1
        return percent
    }

    companion object {
        const val LOW = 15
        const val VERY_LOW = 5
        private const val CHARGED = 30
        private const val NEVER = 1000
        private const val REAL_MV = 2500
        /** The clip says its battery level about once a minute: low twice in a row. */
        private const val LASTS_MS = 45_000L

        fun text(percent: Int) = if (percent <= VERY_LOW) "The clip's battery is almost empty: $percent%. It will switch off soon."
            else "The clip's battery is low: $percent%."
    }
}
