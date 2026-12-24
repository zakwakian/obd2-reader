package com.obdreader.app.obd

/**
 * The four readings on the Android Auto screen next to speed and engine speed (which always
 * stay, since several styles draw them together). Chosen under Diagnostics → Android Auto readings.
 */
object CarReadings {
    const val COUNT = 4

    /** Coolant, throttle, fuel and battery to start with. */
    val DEFAULT = listOf("05", "11", "2F", "VOLT")

    /** A reading that can go in a tile. */
    data class Choice(val key: String, val label: String)

    /** The widget's readings, without speed and engine speed. */
    private val MAIN: List<Choice> = WidgetContent.READINGS.filter { it.key != "0C" && it.key != "0D" }.map { Choice(it.key, it.label) }

    /** The maker readings (Gearbox temp), offered only on the makes they're read on ([MakerLive]). */
    private val MAKER: List<Choice> = MakerLive.ALL.map { Choice(it.key, it.label) }

    /** The other standard readings a Dashboard readout can show, for cars that report them. */
    private val MORE: List<Choice> = Pids.extraNumbers.map { Choice(it.hex, it.label) }

    /**
     * Everything that can go in a tile, on any car: what a Dashboard readout can show, except g-force,
     * which needs the phone fixed in a mount and in the car it's often in a pocket or a tray.
     */
    val ALL: List<Choice> = MAIN + MAKER + MORE

    /** What the chosen car is offered: [ALL], with only the maker readings in [makerKeys] (those its make has). */
    fun choices(makerKeys: Set<String>): List<Choice> = ALL.filter { it.key !in MakerLive.KEYS || it.key in makerKeys }

    /**
     * The chosen readings from how they're kept: always four, known ones only, no repeats (gaps filled
     * from the defaults). A maker reading stays even if the car isn't known to have it: which car it is
     * may only be known once its VIN is read, and the tiles mustn't change with every connection
     * (Android Auto closes an app that keeps sending new screens). Its tile then says Not supported.
     */
    fun decode(text: String?): List<String> {
        val known = ALL.map { it.key }.toSet()
        val picked = text.orEmpty().split(",").map { it.trim() }.filter { it in known }.distinct().take(COUNT)
        return picked + (DEFAULT + MAIN.map { it.key }).filter { it !in picked }.distinct().take(COUNT - picked.size)
    }

    fun encode(keys: List<String>): String = keys.distinct().take(COUNT).joinToString(",")

    fun label(key: String): String = ALL.firstOrNull { it.key == key }?.label ?: key

    /** The most letters a tile's title has room for. */
    const val TITLE_MAX = 16

    /** A tile's title: the reading's name, or a shorter one where that's too long for a tile. */
    fun title(key: String): String = SHORT[key] ?: when (key.toIntOrNull(16)) {
        // Which sensor it is goes under the reading (see [o2Sensor]).
        in 0x14..0x1B -> "O2 voltage"
        in 0x24..0x2B -> "O2 lambda"
        in 0x34..0x3B -> "O2 current"
        else -> label(key)
    }

    private val SHORT = mapOf(
        "2F" to "Fuel", "0B" to "Manifold", "10" to "Airflow", "0E" to "Timing", "04" to "Load",
        "06" to "Short trim B1", "07" to "Long trim B1", "08" to "Short trim B2", "09" to "Long trim B2",
        "1F" to "Run time", "22" to "Fuel rail (rel.)", "23" to "Fuel rail", "59" to "Fuel rail (abs.)", "32" to "Evap pressure",
        "3C" to "Catalyst B1 S1", "3D" to "Catalyst B2 S1", "3E" to "Catalyst B1 S2", "3F" to "Catalyst B2 S2",
        "43" to "Absolute load", "45" to "Rel. throttle", "47" to "Throttle B", "48" to "Throttle C",
        "49" to "Pedal D", "4A" to "Pedal E", "4B" to "Pedal F", "4C" to "Throttle target", "5A" to "Relative pedal",
        "5B" to "Hybrid/EV charge", "5D" to "Injection timing", "61" to "Demand torque",
        "78" to "Exhaust temp B1", "79" to "Exhaust temp B2", "8E" to "Friction torque", "A2" to "Cylinder fuel",
        "A5" to "AdBlue dosing", "7F" to "Engine hours",
    )

    /**
     * "Bank 1 sensor 2" for an oxygen sensor reading, null for any other. [relabels] are the names for
     * the connected car when its sensors are laid out another way ([Pids.o2Relabels]). It isn't in the
     * tile's title because that has to stay the same from one connection to the next.
     */
    fun o2Sensor(key: String, relabels: Map<String, String>): String? =
        O2.find(relabels[key] ?: label(key))?.let { "Bank ${it.groupValues[1]} sensor ${it.groupValues[2]}" }

    private val O2 = Regex("^O2 bank (\\d) sensor (\\d)")
}
