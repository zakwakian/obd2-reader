package com.obdreader.app.obd

import kotlin.math.PI
import kotlin.math.sin

/**
 * The full screen dashboard: the five layouts to choose from, and the readings each one shows.
 *
 * The layout is one choice for the app. Its readings are kept for each car ([CarProfiles.KEYS]),
 * a list for each layout, apart from the three readouts of the normal Dashboard.
 */
object FullDash {

    /** The setting for the layout chosen, by its id. */
    const val PREF_LAYOUT = "full_layout"
    /** Whether the compass shows along the top of the full screen view. */
    const val PREF_COMPASS = "full_compass"

    const val RPM = "0C"
    const val SPEED = "0D"

    /** A layout: its name and line in the chooser, and the readings it starts with (as many as it has room for). */
    enum class Layout(val id: String, val title: String, val detail: String, val defaults: List<String>) {
        DIAL("dial", "Dial in the middle", "6 readings, three each side", listOf("05", "2F", "VOLT", "5C", "11", Boost.KEY)),
        WALL("wall", "Wall of readings", "Dial on the left, 8 readings", listOf("05", "5C", "2F", "VOLT", "11", "04", Boost.KEY, "0F")),
        SPEED("speed", "One big speed", "Rev bar on top, 5 readings below", listOf("05", "2F", "VOLT", "11", Boost.KEY)),
        ROUND("round", "Round gauges", "Dial in the middle, 4 small gauges", listOf("05", "5C", Boost.KEY, "VOLT")),
        TWIN("twin", "Twin dials", "Speed and revs, 4 readings between", listOf("05", "2F", "VOLT", "5C"));

        /** The setting that holds this layout's readings. */
        val pref: String get() = "full_$id"
        val count: Int get() = defaults.size

        /** Whether the list for [slot] opens on the left, so the reading being changed stays in sight. */
        fun opensLeft(slot: Int): Boolean = when (this) {
            DIAL, SPEED -> slot > 2
            ROUND -> slot > 1
            WALL, TWIN -> true
        }
    }

    /** The settings that hold each layout's readings. */
    val READING_PREFS: List<String> = Layout.values().map { it.pref }

    fun layout(id: String?): Layout = Layout.values().firstOrNull { it.id == id } ?: Layout.DIAL

    /**
     * The readings [layout] shows, from its [saved] setting. One the car can't be offered any more
     * ([known] is false), or a repeat, makes way for one of the layout's own that isn't shown yet.
     */
    fun readings(layout: Layout, saved: String?, known: (String) -> Boolean): List<String> {
        val list = saved?.split(",").orEmpty()
        val out = arrayOfNulls<String>(layout.count)
        for (i in 0 until layout.count) out[i] = list.getOrNull(i)?.takeIf { it.isNotEmpty() && known(it) && it !in out }
        for (i in 0 until layout.count) if (out[i] == null) {
            out[i] = layout.defaults[i].takeIf { it !in out } ?: layout.defaults.first { it !in out }
        }
        return out.map { it!! }
    }

    /** [list] with [key] in place [slot]. A reading that's already shown swaps places with the one it replaces. */
    fun pick(list: List<String>, slot: Int, key: String): List<String> {
        if (slot !in list.indices) return list
        val from = list.indexOf(key)
        return list.mapIndexed { i, k -> if (i == slot) key else if (i == from) list[slot] else k }
    }

    /** The longest name a tile has room for. */
    private const val NAME_MAX = 18
    private val BANK = Regex("bank (\\d)(?: sensor (\\d))?")

    /**
     * A reading's name as the tiles write it: [label] where it fits, else Android Auto's shorter one
     * with which bank and sensor it is ("Catalyst temp B1S2"), so two of them can't be mixed up.
     */
    fun shortName(key: String, label: String): String {
        if (label.length <= NAME_MAX) return label
        val at = BANK.find(label)?.let { m -> " B" + m.groupValues[1] + m.groupValues[2].let { if (it.isEmpty()) "" else "S$it" } }.orEmpty()
        return (if (CarReadings.label(key) == key) label else CarReadings.title(key)) + at
    }

    /** What to write where even the short name doesn't fit, for a reading that's shown from the start. */
    fun tightName(key: String): String? = if (key == "11") "Throttle" else null

    /**
     * A moving example for the preview when no car is connected: how far along its scale the
     * reading [key] is (0 to 1) after [t] seconds of a made-up drive. Speed's scale is 0 to 200 km/h.
     */
    fun sample(key: String, t: Double): Double {
        val speed = 66 + 34 * sin(2 * PI * t / 24) + 8 * sin(2 * PI * t / 7.3)
        val throttle = (0.32 + 0.22 * sin(2 * PI * t / 24 + 1.4) + 0.08 * sin(2 * PI * t / 3.1)).coerceIn(0.0, 1.0)
        return when (key) {
            SPEED -> speed / 200
            // Steps down with each gear, as an automatic's does.
            RPM -> speed * GEARS.first { speed < it.first }.second / 8000
            "11", "45", "47", "48", "49", "4A", "4B", "4C", "5A" -> throttle
            "04", "43" -> 0.16 + throttle * 0.8
            "0B" -> 0.18 + throttle * 0.5
            Boost.KEY -> ((-60 + throttle * 160) - Boost.MIN) / (Boost.MAX - Boost.MIN)
            "10" -> 0.06 + throttle * 0.4
            "05" -> 0.62 + 0.02 * sin(t / 9)
            "5C" -> 0.52 + 0.02 * sin(t / 13)
            "0F" -> 0.45 + 0.02 * sin(t / 11)
            "2F" -> 0.62
            "VOLT" -> 0.78 + 0.02 * sin(t / 5)
            else -> 0.45 + 0.05 * sin(t / 6)
        }.coerceIn(0.0, 1.0)
    }

    /** Up to this speed (km/h), this many rpm for each km/h. */
    private val GEARS = listOf(30.0 to 88.0, 48.0 to 62.0, 72.0 to 46.0, 999.0 to 34.0)
}
