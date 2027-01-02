package com.obdreader.app.obd

import java.text.Normalizer
import java.util.Locale

/**
 * The search on the Diagnostics tab: finds a setting or check by its name, by the choices inside
 * its menu, by everyday words for either ("psi", "abs", "temp"), and by its help text.
 *
 * It starts at the second character. A word typed matches the start of a word, never its middle
 * ("temp" finds Temperature, "col" doesn't find Protocol), and every word typed has to match. Names come
 * first, then everyday words, then help text. Only when nothing matches at all is one wrong,
 * missing, extra or swapped letter allowed in the longer words.
 *
 * Nothing typed is kept or logged; the search works on lists that are already in the app.
 */
object SettingsSearch {

    /** Characters (spaces not counted) before anything is looked for. */
    const val MIN_CHARS = 2
    /** The most choices listed from one menu before "3 more in Dashboard readouts". */
    const val MAX_CHOICES = 4
    /** How many recently opened settings are offered before typing. */
    const val MAX_RECENT = 3
    /** The setting that holds them: the ids of [ROWS] and [PAGE], newest first. Not in backups. */
    const val PREF_RECENT = "search_recent"

    private const val TYPO_CHARS = 5
    private const val HELP_CHARS = 3
    private const val WHOLE_CHARS = 3

    /** A choice inside a menu ("Temperature" in Units), with everyday words for it. */
    data class Choice(val name: String, val words: String = "")

    /** What the app knows about a Diagnostics row besides what it shows: everyday words, and what's inside its menu. */
    class Row(val words: String, val choices: List<Choice> = emptyList())

    private fun choices(vararg names: String) = names.map { Choice(it) }

    /**
     * Every row in the Diagnostics sections, by its id in the layout. A row that's missing here
     * can still be found by its name and help text; SettingsSearchTest fails until it's added.
     * Three menus get their choices from the app when the search opens: the readouts, the app
     * icons and the help topics (see [readingWords] and [HELP_WORDS]).
     */
    val ROWS: Map<String, Row> = mapOf(
        "carRow" to Row("vehicle manufacturer brand make choose change", listOf(Choice("Manufacturer", "make brand"), Choice("Year"), Choice("Model"), Choice("Engine", "size motor"))),
        "logCard" to Row("debug commands export history elm327"),
        "fasterRow" to Row("speed refresh rate slow lag quick"),
        "vinPrivacyRow" to Row("privacy private number", VinPrivacy.Mode.values().map { Choice(it.label, "vin serial") }),
        "protocolRow" to Row("can bus connection connect", listOf(Choice("Automatic (recommended)")) + ObdProtocols.ALL.map { Choice(it.name) }),
        "reconnectRow" to Row("auto connection bluetooth wifi"),
        "repliesRow" to Row("recording", listOf(Choice("Record car replies", "recording"), Choice("Saved recordings"), Choice("Open a recording file"))),
        "routeRow" to Row("gps location map track privacy trip"),
        "marketRow" to Row("country region imported market", Market.values().map { Choice(it.label) }),
        "alertsRow" to Row("warnings sound vibrate notifications beep overheating temperature oil battery low overcharging"),
        "historyRow" to Row("old past previous fault dtc", listOf(Choice("Clear history", "delete erase"))),
        "modulesRow" to Row("abs brakes gearbox transmission tcm fault dtc body", choices("Search every address")),
        "clearedRow" to Row("used buying reset"),
        "customRow" to Row("pid formula own", listOf(Choice("Add reading", "new"))),
        "enhancedRow" to Row("gearbox maker manufacturer temperature", listOf(Choice("Read module information", "part numbers software"))),
        "evRow" to Row("hybrid electric voltage charging"),
        "readinessRow" to Row("emissions smog inspection test"),
        "scanRow" to Row("supported sensors pids"),
        "testsRow" to Row("misfire oxygen emissions"),
        "autoRow" to Row("tiles screen"),
        "appIconRow" to Row("color logo launcher"),
        "compassRow" to Row("heading direction north"),
        "limitsRow" to Row("maximum minimum highest lowest flash red above"),
        "boostRow" to Row("turbo scale range gauge minimum maximum vacuum diesel petrol gasoline"),
        "slotsRow" to Row("tiles gauges sensors change"),
        "fullLayoutRow" to Row("landscape sideways horizontal", FullDash.Layout.values().map { Choice(it.title) }),
        "pipRow" to Row("floating window overlay pip"),
        "unitsRow" to Row("metric imperial", listOf(
            Choice("Speed and distance", "km/h kmh kph mph miles kilometres kilometers"),
            Choice("Temperature", "celsius fahrenheit °c °f degrees"),
            Choice("Pressure (boost, manifold)", "psi kpa bar kilopascals"),
        )),
        "widgetRow" to Row("home screen"),
        "backupRow" to Row("export import transfer copy", listOf(Choice("Restore", "import"), Choice("Routes of recorded drives", "gps location"), Choice("The VIN you typed in"))),
        "updatesRow" to Row("version upgrade download new"),
        "helpRow" to Row("guide how support"),
        "reportRow" to Row("bug crash contact issue"),
        "ideaRow" to Row("feature request contact feedback"),
    )

    /** What sits on the page itself, above the sections, by its id in the layout. */
    val PAGE: Map<String, Choice> = linkedMapOf(
        "readDtcButton" to Choice("Read codes", "trouble fault dtc check engine light"),
        "vinDecal" to Choice("VIN", "chassis number vehicle identification"),
        "vinEnter" to Choice("Enter your VIN", "type plate"),
        "batteryCard" to Choice("Battery check", "voltage health starting cranking"),
        "batteryWatchSwitch" to Choice("Watch the battery while the car is off", "overnight drain voltage"),
    )

    /** What's offered before anything is typed, besides what was opened last. */
    val QUICK = listOf("unitsRow", "slotsRow", "carRow", "alertsRow", "helpRow")

    /** Everyday words for the help topics, in the order Help lists them. */
    val HELP_WORDS = listOf("start pairing", "bluetooth wi-fi wifi elm327", "trouble", "", "clear", "charging voltage", "gps privacy", "clear codes safe")

    private val READING_WORDS = listOf(
        "Coolant" to "temperature water engine temp", "Oil temp" to "temperature", "Intake air" to "temperature temp iat", "Ambient air" to "temperature temp outside",
        "Battery" to "voltage volts", "Gearbox temp" to "transmission temperature cvt atf", "Boost" to "turbo pressure", "Odometer" to "mileage distance",
        "Catalyst temp" to "temperature converter", "Exhaust gas temp" to "temperature egt", "MAF" to "mass air flow", "O2" to "oxygen", "Oxygen" to "o2",
        "Fuel rate" to "economy consumption", "Throttle" to "tps", "Accelerator" to "gas throttle", "Manifold" to "map", "Evap" to "vapor", "Forward g" to "g-force acceleration braking", "Sideways g" to "g-force cornering",
    )

    /** Everyday words for a reading, from its label. */
    fun readingWords(label: String): String = READING_WORDS.filter { label.startsWith(it.first) }.joinToString(" ") { it.second }

    /**
     * One thing that can be found: a row, a choice inside its menu ([parent] is the row), or
     * something on the page itself. [id] is the row's.
     */
    class Entry(val id: String, val name: String, words: String, val section: String, val help: String = "", val parent: Entry? = null) {
        /** Where it is: "Display and readings › Units". */
        val path: String = if (parent == null) section else "$section › ${parent.name}"
        internal val inName = words(name)
        internal val inWords = words(words)
        internal val inHelp = words(help)
        internal val inPath = words(path)
    }

    /** A match. [byHelp]: only its help text has the words typed, so that's shown to say why. */
    class Hit(val entry: Entry, val score: Int, val byHelp: Boolean)

    /** A line under a section's name: a match, or how many more choices a menu has ([more] in [entry]). */
    class Line(val entry: Entry, val hit: Hit?, val more: Int = 0)
    class Section(val name: String, val lines: List<Line>)
    /** Everything found: the best match on its own, then the rest under their sections. */
    class Results(val best: Hit?, val sections: List<Section>, val count: Int)

    private val MARKS = Regex("\\p{Mn}+")
    private val GAPS = Regex("[\\s·,()?›-]+")
    private fun isGap(c: Char) = c.isWhitespace() || c in "·,()?›-"

    private fun plain(s: String) = MARKS.replace(Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD), "")
    internal fun words(s: String): List<String> = plain(s).split(GAPS).filter { it.isNotEmpty() }

    /** Whether enough is typed to look for. */
    fun ready(query: String): Boolean = plain(query).count { !it.isWhitespace() } >= MIN_CHARS && words(query).isNotEmpty()

    /** What [query] finds in [entries], or null while there's too little typed. */
    fun results(query: String, entries: List<Entry>): Results? {
        if (!ready(query)) return null
        val hits = find(query, entries)
        val best = hits.firstOrNull() ?: return Results(null, emptyList(), 0)
        val shown = LinkedHashMap<String, MutableList<Line>>()
        val perMenu = LinkedHashMap<Entry, Int>()
        for (hit in hits.drop(1)) {
            val menu = hit.entry.parent
            if (menu != null) {
                val n = (perMenu[menu] ?: 0) + 1
                perMenu[menu] = n
                if (n > MAX_CHOICES) continue
            }
            shown.getOrPut(hit.entry.section) { mutableListOf() } += Line(hit.entry, hit)
        }
        for ((menu, n) in perMenu) if (n > MAX_CHOICES) shown.getValue(menu.section) += Line(menu, null, n - MAX_CHOICES)
        return Results(best, shown.map { Section(it.key, it.value) }, hits.size)
    }

    /** Every match, best first; ones that score the same keep the order of [entries]. */
    fun find(query: String, entries: List<Entry>): List<Hit> {
        val typed = words(query)
        if (!ready(query)) return emptyList()
        return match(typed, entries, false).ifEmpty { match(typed, entries, true) }
    }

    private fun match(typed: List<String>, entries: List<Entry>, loose: Boolean): List<Hit> =
        entries.mapNotNull { score(typed, it, loose) }.sortedByDescending { it.score }

    private fun score(typed: List<String>, e: Entry, loose: Boolean): Hit? {
        var score = if (e.parent == null) 8 else 0
        var own = false // a section's or menu's name alone doesn't count, or "display" would list everything in it
        var byHelp = true
        for (t in typed) when {
            starts(t, e.inName, loose) -> { score += 100 + (if (t == typed.first() && e.inName.first().startsWith(t)) 20 else 0) + (if (t in e.inName) 15 else 0); own = true; byHelp = false }
            // The everyday word itself ("abs") comes before a name that only starts like it ("Absolute engine load").
            t.length >= WHOLE_CHARS && t in e.inWords -> { score += 113; own = true; byHelp = false }
            starts(t, e.inWords, loose) -> { score += 60; own = true; byHelp = false }
            starts(t, e.inPath, loose) -> score += 5
            t.length >= HELP_CHARS && starts(t, e.inHelp, loose) -> { score += 20; own = true }
            else -> return null
        }
        return if (own) Hit(e, score, byHelp) else null
    }

    private fun starts(t: String, words: List<String>, loose: Boolean) =
        words.any { w -> w.startsWith(t) || (loose && t.length >= TYPO_CHARS && (t.length - 1..t.length + 1).any { near(t, w.take(it)) }) }

    /** Whether [a] and [b] differ by one letter at most: a wrong, missing or extra one, or two swapped. */
    internal fun near(a: String, b: String): Boolean {
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        val i = a.commonPrefixWith(b).length
        val x = a.substring(i); val y = b.substring(i)
        return when {
            a.length > b.length -> x.drop(1) == y
            a.length < b.length -> x == y.drop(1)
            x.isEmpty() -> true
            else -> x.drop(1) == y.drop(1) || (x.length > 1 && x[0] == y[1] && x[1] == y[0] && x.drop(2) == y.drop(2))
        }
    }

    /** Which parts of [text] are the words typed, to pick them out: the start of each word that matches. */
    fun marks(text: String, query: String): List<IntRange> {
        val typed = words(query).sortedByDescending { it.length }
        val out = mutableListOf<IntRange>()
        for (i in text.indices) {
            if (isGap(text[i]) || (i > 0 && !isGap(text[i - 1]))) continue
            val end = (i until text.length).firstOrNull { isGap(text[it]) } ?: text.length
            val t = typed.firstOrNull { plain(text.substring(i, end)).startsWith(it) } ?: continue
            out += i until minOf(i + t.length, end)
        }
        return out
    }

    /** The line that says why something was found when its name doesn't: the part of its help text with the words typed, or its start. */
    fun why(hit: Hit, query: String): String {
        val help = hit.entry.help
        if (help.isEmpty() || marks(hit.entry.name, query).isNotEmpty()) return ""
        val at = if (hit.byHelp) marks(help, query).firstOrNull()?.first ?: 0 else 0
        val from = if (at < 24) 0 else help.indexOf(' ', at - 18) + 1
        return (if (from > 0) "…" else "") + cut(help.substring(from), 90)
    }

    private fun cut(s: String, max: Int): String = if (s.length <= max) s else s.take(max).substringBeforeLast(' ').trimEnd(',', '.', ':', ' ') + "…"

    /** The ids opened last, newest first, from the saved setting: only ones that are still there. */
    fun recent(saved: String?): List<String> = saved?.split(",").orEmpty().filter { it in ROWS || it in PAGE }.distinct().take(MAX_RECENT)

    /** The saved setting once [id] has been opened. */
    fun opened(saved: String?, id: String): String = (listOf(id) + recent(saved)).distinct().take(MAX_RECENT).joinToString(",")
}
