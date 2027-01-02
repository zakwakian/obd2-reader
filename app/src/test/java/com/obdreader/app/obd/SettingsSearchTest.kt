package com.obdreader.app.obd

import com.obdreader.app.obd.SettingsSearch.Choice
import com.obdreader.app.obd.SettingsSearch.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The Diagnostics search: everything in the menu can be found, and the best match comes first. */
class SettingsSearchTest {

    private fun file(path: String): String = listOf(File(path), File("app/$path")).firstOrNull { it.isFile }?.readText() ?: throw AssertionError("$path not found from ${File(".").absolutePath}")
    private val strings: Map<String, String> = Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL).findAll(file("src/main/res/values/strings.xml"))
        .associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'").replace("&amp;", "&").replace("\\n", "\n") }
    private val groups = file("src/main/java/com/obdreader/app/MainDeeperChecks.kt").substringAfter("fun MainActivity.setupGroups()").substringBefore("val parent")
    private fun s(name: String) = strings[name] ?: throw AssertionError("no string $name")

    /** Each row's name and help text, as the page shows them. */
    private val shown = mapOf(
        "carRow" to ("your_car" to "car_help"), "logCard" to ("adapter_log" to null), "fasterRow" to ("faster_live_data" to "faster_live_data_help"),
        "vinPrivacyRow" to ("vin_privacy_title" to null), "protocolRow" to ("protocol" to "protocol_help"), "reconnectRow" to ("auto_reconnect" to "auto_reconnect_help"),
        "repliesRow" to ("replies_title" to "replies_help_off"), "routeRow" to ("route_setting" to "route_setting_help"), "marketRow" to ("market" to null),
        "alertsRow" to ("alerts" to "alerts_help"), "historyRow" to ("history_codes_title" to "history_codes_help"), "modulesRow" to ("modules_title" to "modules_help"),
        "clearedRow" to ("cleared_title" to "cleared_help"), "customRow" to ("custom_title" to "custom_help"), "enhancedRow" to ("enhanced_title" to "enhanced_help"),
        "evRow" to ("ev_title" to "ev_help"), "readinessRow" to ("readiness_title" to "readiness_help"), "scanRow" to ("scan" to "scan_help"), "testsRow" to ("tests_title" to "tests_help"),
        "autoRow" to ("car_readings" to null), "appIconRow" to ("app_icon" to null), "compassRow" to ("compass_strip" to "compass_strip_help"), "slotsRow" to ("slots" to "slots_help"),
        "limitsRow" to ("limits" to "limits_help"), "boostRow" to ("boost_scale" to "boost_scale_help"), "fullLayoutRow" to ("full_layout" to "full_layout_help"), "pipRow" to ("pip" to "pip_help"), "unitsRow" to ("units" to null), "widgetRow" to ("widget_readings" to null),
        "backupRow" to ("backup_title" to "backup_help"), "updatesRow" to ("updates" to "updates_sub"), "helpRow" to ("help" to "help_row_sub"),
        "reportRow" to ("report_problem" to "report_problem_sub"), "ideaRow" to ("suggest_idea" to "suggest_idea_sub"),
    )
    private val readings = Pids.dashboard.filter { it.number != Pids.RPM && it.number != Pids.SPEED }.map { it.label } + "Boost" + "Battery" + Pids.extraNumbers.map { it.label } + "Gearbox temp"

    private val entries: List<Entry> = buildList {
        for ((id, c) in SettingsSearch.PAGE) add(Entry(id, c.name, c.words, "Codes, car and battery"))
        for (m in Regex("""Triple\("\w+", "([^"]+)", listOf\(([^)]*)\)\)""").findAll(groups)) for (id in m.groupValues[2].split(",").map { it.trim().removePrefix("R.id.") }) {
            val (name, help) = shown[id] ?: throw AssertionError("$id is new in Diagnostics: add it to SettingsSearch.ROWS and to this test")
            val row = SettingsSearch.ROWS[id] ?: throw AssertionError("$id can't be found by everyday words: add it to SettingsSearch.ROWS")
            val e = Entry(id, s(name), row.words, m.groupValues[1], help?.let { s(it) }.orEmpty()).also { add(it) }
            val inside = row.choices + when (id) {
                "slotsRow" -> readings.map { Choice(it, SettingsSearch.readingWords(it)) }
                "helpRow" -> HELP.mapIndexed { i, t -> Choice(s(t), SettingsSearch.HELP_WORDS[i]) }
                else -> emptyList()
            }
            inside.forEach { add(Entry(id, it.name, it.words, e.section, parent = e)) }
        }
    }
    private fun names(q: String) = SettingsSearch.find(q, entries).map { it.entry.name }
    private fun best(q: String) = names(q).firstOrNull()

    @Test fun everyRowInDiagnosticsIsKnown() {
        assertEquals(SettingsSearch.ROWS.keys, entries.filter { it.parent == null }.map { it.id }.toSet() - SettingsSearch.PAGE.keys)
        assertEquals(34, SettingsSearch.ROWS.size)
        assertTrue(SettingsSearch.QUICK.all { it in SettingsSearch.ROWS })
        // Everything on the page itself is still in the layout, under the same names.
        val layout = file("src/main/res/layout/activity_main.xml")
        for (id in SettingsSearch.PAGE.keys) assertTrue(id, "@+id/$id\"" in layout)
        assertEquals(listOf(s("read_codes"), s("vin"), s("battery_check"), s("battery_watch")), SettingsSearch.PAGE.filterKeys { it != "vinEnter" }.values.map { it.name })
    }

    /** Typing any name in full finds it, at or near the top ("Battery" is also how Battery check starts). */
    @Test fun everySettingAndChoiceIsFoundByItsName() {
        for (e in entries) {
            val found = SettingsSearch.find(e.name, entries)
            assertTrue("${e.path} › ${e.name}", found.any { it.entry === e })
            assertTrue("${e.name}: ${found.take(3).map { it.entry.name }}", found.take(3).any { it.entry.name == e.name })
        }
    }

    /** Everyday words lead to their setting too, from the first two letters on. */
    @Test fun everyEverydayWordFindsItsSetting() {
        for (e in entries) for (w in e.inWords) for (n in setOf(2, w.length)) {
            if (w.length < 2) continue
            assertTrue("${w.take(n)}: ${e.name}", SettingsSearch.find(w.take(n), entries).any { it.entry === e })
        }
    }

    /** The choices written out here are really in their menus: a renamed one would lead nowhere. */
    @Test fun choicesAreStillInTheirMenus() {
        val src = File(listOf("src", "app/src").first { File(it, "main").isDirectory }, "main")
        val code = src.walk().filter { it.isFile && (it.extension == "kt" || it.parentFile.name.let { p -> p == "layout" || p == "values" }) && it.name != "SettingsSearch.kt" }.joinToString("\n") { it.readText() }.replace("\\'", "'")
        for ((id, row) in SettingsSearch.ROWS) for (c in row.choices) assertTrue("$id: ${c.name}", c.name in code)
        assertEquals("a line of words for each help topic", HELP.size, SettingsSearch.HELP_WORDS.size)
        assertEquals(HELP, Regex("""R\.string\.(help_\w+_title) to""").findAll(file("src/main/java/com/obdreader/app/MainUpdates.kt")).map { it.groupValues[1] }.toList())
    }

    @Test fun startsAtTheSecondCharacter() {
        for (q in listOf("", " ", "t", " t ", "  ", "é", "-", "()", "· ›")) {
            assertNull(q, SettingsSearch.results(q, entries))
            assertTrue(q, SettingsSearch.find(q, entries).isEmpty())
        }
        assertNotNull(SettingsSearch.results("te", entries)!!.best)
        assertTrue(SettingsSearch.results("temp", entries)!!.count < SettingsSearch.results("te", entries)!!.count)
        assertNull(SettingsSearch.results("zzz", entries)!!.best)
    }

    @Test fun usualWordsFindTheRightThing() {
        assertEquals("Temperature", best("temp"))
        assertEquals("Pressure (boost, manifold)", best("psi"))
        assertEquals("Speed and distance", best("mph"))
        assertEquals("Limits", best("limits"))
        assertEquals("Limits", best("maximum"))
        assertEquals("Save routes of recorded drives", names("gps").first())
        assertEquals("Codes from other modules", best("abs"))
        assertEquals("Widget readings", best("widget"))
        assertEquals("App updates", best("updat"))
        assertEquals("Temperature", best("units temp"))
        assertEquals("Compass strip", best("compass"))
        assertEquals("Battery check", best("battery"))
        assertEquals("Oil temp", best("oil"))
        assertTrue("Oil temp" in names("oil"))
        assertTrue("Clear history" in names("clear"))
        // Readings with the word in their name come before ones it only describes.
        names("temp").let { assertTrue(it.indexOf("Oil temp") in 0 until it.indexOf("Coolant")) }
    }

    @Test fun matchesTheStartOfWordsOnlyAndEveryWord() {
        assertFalse("Protocol" in names("tocol"))
        assertFalse("Compass strip" in names("compass units"))
        // A section's name alone doesn't list everything in it.
        assertTrue(names("deeper").isEmpty())
        // Two letters aren't looked for in the help text: "an" is in nearly all of it.
        assertTrue(SettingsSearch.find("an", entries).none { it.byHelp })
    }

    @Test fun smallTypingMistakesStillFindIt() {
        assertEquals("Protocol", best("protocal"))
        assertEquals("Compass strip", best("compas"))
        assertEquals("Compass strip", best("comapss"))
        assertTrue("Alerts" in names("vibrte"))
        assertEquals("Temperature", best("temperture"))
        assertTrue(names("abz").isEmpty()) // too short to guess at
        assertTrue(SettingsSearch.near("abcde", "abcde") && SettingsSearch.near("abcde", "abde") && SettingsSearch.near("abde", "abcde") && SettingsSearch.near("abcde", "abxde") && SettingsSearch.near("abdce", "abcde"))
        assertFalse(SettingsSearch.near("abcde", "axxde") || SettingsSearch.near("abcde", "abc") || SettingsSearch.near("abcde", "acbed"))
    }

    @Test fun capitalsAccentsAndSpacesDontMatter() {
        assertEquals(names("units"), names("  UNITS "))
        assertEquals(names("units"), names("Ünïts"))
        assertEquals(names("hi vis"), names("hi-vis"))
    }

    @Test fun aLongMenuIsCutShort() {
        val r = SettingsSearch.results("oxygen", entries)!!
        val lines = r.sections.first { it.name == "Display and readings" }.lines
        assertEquals(SettingsSearch.MAX_CHOICES, lines.count { it.hit != null && it.entry.parent?.id == "slotsRow" })
        val more = lines.last()
        assertEquals("slotsRow", more.entry.id)
        assertNull(more.hit)
        // The best match isn't listed twice, and every match is either listed or counted.
        val listed = r.sections.flatMap { it.lines }
        assertTrue(listed.none { it.entry === r.best!!.entry && it.hit != null })
        assertEquals(r.count, 1 + listed.count { it.hit != null } + listed.sumOf { it.more })
    }

    @Test fun marksTheWordsTyped() {
        fun marked(text: String, q: String) = SettingsSearch.marks(text, q).map { text.substring(it) }
        assertEquals(listOf("Temp"), marked("Temperature", "temp"))
        assertEquals(listOf("boo"), marked("Pressure (boost, manifold)", "boo"))
        assertEquals(listOf("Oil", "te"), marked("Oil temp", "oil te"))
        assertEquals(emptyList<String>(), marked("Protocol", "col"))
        assertEquals(listOf("Vis"), marked("Hi-Vis yellow", "vis"))
        assertEquals(emptyList<String>(), marked("Units", "°("))
        assertEquals(listOf("Temp"), marked("Temp", "tem temp"))
    }

    @Test fun saysWhyWhenTheNameDoesnt() {
        val help = "Reads codes from modules beyond the engine, like ABS, transmission and power steering. Read-only: nothing is cleared."
        val e = Entry("modulesRow", "Codes from other modules", "", "Deeper checks", help)
        val hit = SettingsSearch.find("steering", listOf(e)).single()
        assertTrue(hit.byHelp)
        val why = SettingsSearch.why(hit, "steering")
        assertTrue(why, why.startsWith("…") && "steering" in why && why.length <= 92)
        assertEquals("", SettingsSearch.why(SettingsSearch.find("codes", listOf(e)).single(), "codes"))
        val start = SettingsSearch.why(SettingsSearch.find("reads", listOf(e)).single(), "reads")
        assertTrue(start, start.startsWith("Reads codes") && start.endsWith("…") && start.length <= 91)
        // Never fails, whatever is typed.
        for (q in listOf("\\", "[a", "a*b", "$1", "(", "°f", "İİ", "ﬁlter", "\uD83D\uDE97\uD83D\uDE97", "a".repeat(5000))) for (x in entries) {
            SettingsSearch.results(q, listOf(x))?.best?.let { SettingsSearch.why(it, q) }
            SettingsSearch.marks(x.name, q)
        }
    }

    @Test fun rememberTheLastThreeOpened() {
        var saved: String? = null
        for (id in listOf("unitsRow", "carRow", "unitsRow", "helpRow", "readDtcButton")) saved = SettingsSearch.opened(saved, id)
        assertEquals(listOf("readDtcButton", "helpRow", "unitsRow"), SettingsSearch.recent(saved))
        assertEquals(listOf("carRow"), SettingsSearch.recent("nothing,carRow,carRow,"))
        assertEquals(emptyList<String>(), SettingsSearch.recent(null))
        // Which menus were opened last isn't in the app's own backup file.
        assertFalse(BackupFile.isBackedUp(SettingsSearch.PREF_RECENT))
    }

    private companion object {
        val HELP = listOf("help_start_title", "help_adapters_title", "help_car_title", "help_auto_title", "help_codes_title", "help_battery_title", "help_location_title", "help_safety_title")
    }
}
