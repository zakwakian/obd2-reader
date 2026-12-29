package com.obdreader.app

import android.annotation.SuppressLint
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.obdreader.app.MainActivity.Companion.RPM_KEY
import com.obdreader.app.MainActivity.Companion.SPEED_KEY
import com.obdreader.app.MainActivity.Companion.THROTTLE_KEY
import com.obdreader.app.MainActivity.Companion.VOLTAGE_KEY
import com.obdreader.app.obd.ChargingStatus
import com.obdreader.app.obd.FullDash
import com.obdreader.app.obd.FullLimits
import com.obdreader.app.obd.GForce
import com.obdreader.app.obd.Units
import com.obdreader.app.session.AppPrefs
import com.obdreader.app.session.DriveScorer
import com.obdreader.app.session.HeadingFeed
import com.obdreader.app.session.ObdSession
import com.obdreader.app.session.PhoneMotion
import com.obdreader.app.ui.FullDashLayout
import com.obdreader.app.ui.FullLayoutCard
import com.obdreader.app.ui.FullLimit
import com.obdreader.app.ui.FullPreviewView
import com.obdreader.app.ui.FullReading
import com.obdreader.app.ui.FullScale
import com.obdreader.app.ui.FullScreenView
import com.obdreader.app.ui.GMeterView
import com.obdreader.app.ui.SkewButton
import com.obdreader.app.ui.TowerRowView
import com.obdreader.app.ui.panelBackground
import com.obdreader.app.ui.themeColor
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

// The full screen dashboard: opening and closing it, its readings, and the "Full screen layout" setting.
// It lies over the normal Dashboard, which stays as it was underneath and isn't drawn meanwhile.

/** The full screen dashboard while it's open, with what it last drew. */
internal class FullScreen(val view: FullScreenView, val onBack: OnBackPressedCallback, val cutoutMode: Int) {
    var keys: List<String> = emptyList()
    var drawn: ObdSession.State? = null
    /** The readings that were over their limits when last drawn. */
    var over: Set<String> = emptySet()
    val hideBars = Runnable { hideBarsNow() }
    var hideBarsNow: () -> Unit = {}
    /** Keeps the clock and the open list up to date. */
    var ticking: kotlinx.coroutines.Job? = null
}

// ---------- Its buttons and setting ----------

/** The Full screen button in the Dashboard's title row (sideways) or beside Connect (upright). */
internal fun MainActivity.setupFullScreen() {
    fullButton.apply {
        text = getString(R.string.full_screen); icon = R.drawable.ic_fullscreen
        kind = SkewButton.Kind.OUTLINE; accentEdge = true
        setTextSizeSp(15f)
        // It takes Demo car's place the moment that's tapped: the second tap of a double tap isn't meant for it.
        setOnClickListener { if (android.os.SystemClock.elapsedRealtime() - fullShownAt >= SECOND_TAP_MS) openFullScreen() }
    }
    // The room changes with the way the phone is held, the clock and the text size.
    findViewById<View>(R.id.topBar).addOnLayoutChangeListener { row, _, _, _, _, _, _, _, _ -> if (fullButton.iconOnly != wantIconOnly()) row.post { fitFullButton() } }
    showFullLayoutSetting()
    findViewById<View>(R.id.fullLayoutRow).apply {
        background = panelBackground()
        setOnClickListener { showFullLayouts() }
    }
}

/** Sideways it's always in the title row. Upright it takes Demo car's place beside Disconnect while connected. */
internal fun MainActivity.showFullButton() {
    val phase = ObdSession.state.value.phase
    val active = phase != ObdSession.Phase.IDLE && phase != ObdSession.Phase.ERROR
    val want = if (landscape || active) View.VISIBLE else View.GONE
    if (fullButton.visibility == want) return
    if (want == View.VISIBLE) fullShownAt = android.os.SystemClock.elapsedRealtime()
    fullButton.visibility = want
}
private const val SECOND_TAP_MS = 600L

/** Sideways on a smaller phone the button is only its picture, so the compass beside it keeps room to be read. */
internal fun MainActivity.fitFullButton() { fullButton.iconOnly = wantIconOnly() }
/** The strip and the button share the same room whichever way the button is drawn, so this can't go back and forth. */
private fun MainActivity.wantIconOnly(): Boolean {
    val strip = findViewById<View>(R.id.compassStrip)
    if (!landscape || strip.visibility != View.VISIBLE) return false
    if (fullButton.width == 0) return fullButton.iconOnly // not laid out yet
    return strip.width + fullButton.width - fullButton.wordsWidth() < dp(STRIP_ROOM)
}
/** The compass strip's least width beside the button with its words, in dp. */
private const val STRIP_ROOM = 250f

private fun MainActivity.showFullLayoutSetting() {
    findViewById<TextView>(R.id.fullLayoutSetting).text = fullLayout().title
}

internal fun MainActivity.fullLayout(): FullDash.Layout = FullDash.layout(prefs.getString(FullDash.PREF_LAYOUT, null))

/** The readings a layout shows for the chosen car. */
internal fun MainActivity.fullKeys(kind: FullDash.Layout): List<String> {
    val known = fullChoices().map { it.key }.toSet()
    return FullDash.readings(kind, prefs.getString(kind.pref, null)) { it in known }
}

/** Every reading that can go full screen: engine speed and speed too, for a second look at them in figures. */
private fun MainActivity.fullChoices(): List<MainActivity.Readout> =
    listOf(readout(RPM_KEY), readout(SPEED_KEY)) + readoutChoices

private fun MainActivity.fullReading(key: String): FullReading {
    val r = readout(key)
    // Engine speed goes by the chosen car's redline, like the dials.
    if (key == RPM_KEY) return FullReading(key, r.label, r.unit, r.decimals, 0f, rpmMax, redline)
    return FullReading(key, r.label, r.unit, r.decimals, r.min.toFloat(), r.max.toFloat(), r.warn?.toFloat(), FullDash.shortName(key, r.label), FullDash.tightName(key))
}

private fun MainActivity.fullDash(kind: FullDash.Layout, keys: List<String>): FullDashLayout =
    FullDashLayout(this, kind, keys.map { fullReading(it) }, FullScale(rpmMax, redline, Units.speedUnit)).apply {
        clock = clockNow()
        setHeading(HeadingFeed.reading.value)
        val limits = fullLimits()
        keys.forEach { setLimit(it, FullLimits.shown(it, limits[it])) }
    }

/** The chosen car's limits, in the car's own units. */
private fun MainActivity.fullLimits(): Map<String, Double> = FullLimits.decode(prefs.getString(FullLimits.PREF, null))

/** The time as the phone writes it, without am or pm. */
@SuppressLint("SimpleDateFormat")
private fun MainActivity.clockNow(): String =
    java.text.SimpleDateFormat(if (android.text.format.DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm", Locale.getDefault()).format(java.util.Date())

/** Whether the compass shows full screen: its own choice, the same as the Dashboard's strip until it's made. */
internal fun MainActivity.fullCompass(): Boolean = prefs.getBoolean(FullDash.PREF_COMPASS, AppPrefs.compassStrip(prefs))

// ---------- Opening and closing ----------

/** Opens the dashboard full screen, sideways. [again]: the screen was only drawn again (a day or night style), so no hint. */
internal fun MainActivity.openFullScreen(again: Boolean = false) {
    if (full != null) return
    if (isInPictureInPictureMode) {
        // Drawn again while it's the floating window: full screen comes back with the app.
        fullAfterFloating = true
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        return
    }
    if (bottomNav.selectedItemId != R.id.nav_dashboard) bottomNav.selectedItemId = R.id.nav_dashboard
    val kind = fullLayout()
    val keys = fullKeys(kind)
    val view = FullScreenView(this, fullDash(kind, keys))
    val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() { if (!view.back()) closeFullScreen() }
    }
    val open = FullScreen(view, back, if (Build.VERSION.SDK_INT >= 28) window.attributes.layoutInDisplayCutoutMode else 0)
    open.keys = keys
    full = open
    onBackPressedDispatcher.addCallback(this, back)

    view.setCompassShown(fullCompass())
    view.onExit = { closeFullScreen() }
    view.onCompass = {
        val on = !fullCompass()
        prefs.edit().putBoolean(FullDash.PREF_COMPASS, on).apply()
        view.setCompassShown(on)
        updateCompassFeed()
    }
    // Reset: the layout's own readings again, and the lowest and highest start afresh. Limits stay.
    view.onReset = {
        prefs.edit().remove(kind.pref).apply()
        DriveScorer.extremes.clear()
        showFullReadings(fullKeys(kind), again = true)
    }
    view.onLimit = { key, shown ->
        val limits = fullLimits() - key + if (shown == null) emptyMap() else mapOf(key to FullLimits.saved(key, shown))
        prefs.edit().apply { if (limits.isEmpty()) remove(FullLimits.PREF) else putString(FullLimits.PREF, FullLimits.encode(limits)) }.apply()
        view.dash.setLimit(key, shown)
        android.util.Log.i("OBD2Full", "limit: $key ${shown ?: "none"}")
        noteOver(open)
    }
    view.onPick = { slot -> showFullChoices(slot) }
    view.onChosen = { slot, key ->
        val picked = FullDash.pick(open.keys, slot, key)
        if (picked != open.keys) {
            prefs.edit().putString(kind.pref, picked.joinToString(",")).apply()
            showFullReadings(picked)
        }
    }

    val root = findViewById<ViewGroup>(android.R.id.content)
    root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    root.getChildAt(0).visibility = View.INVISIBLE
    // Sideways whichever way the phone is held, and turned over when the phone is.
    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
    if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
    open.hideBarsNow = { if (full === open && !isInPictureInPictureMode) hideBars() }
    // Android 10 can bring the phone's bars back when the screen is drawn again; they go as soon as it's in front.
    view.onFront = { open.hideBarsNow() }
    ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
        val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
        view.setClear(cutout.left, cutout.right)
        // Swiping in from an edge brings the phone's own bars back; they go again after a moment.
        v.removeCallbacks(open.hideBars)
        if (insets.isVisible(WindowInsetsCompat.Type.statusBars()) || insets.isVisible(WindowInsetsCompat.Type.navigationBars())) v.postDelayed(open.hideBars, BARS_MS)
        insets
    }
    hideBars()
    ViewCompat.requestApplyInsets(view)

    seedFullTrace(view.dash)
    updateFocus()
    updateCompassFeed()
    renderFull(ObdSession.state.value)
    if (!again) view.showHint()
    // The clock, and the list of readings while it's open.
    open.ticking = lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive && full === open) {
                view.dash.clock = clockNow()
                if (view.openSlot != null) view.updateList { fullValue(it) }
                delay(1_000)
            }
        }
    }
    android.util.Log.i("OBD2Full", "open: ${kind.id} ${keys.joinToString(",")}")
}

/** Back to the normal Dashboard, the way the phone is held. */
internal fun MainActivity.closeFullScreen() {
    fullAfterFloating = false
    val open = full ?: return
    full = null
    open.ticking?.cancel()
    open.onBack.remove()
    open.view.removeCallbacks(open.hideBars)
    (open.view.parent as? ViewGroup)?.removeView(open.view)
    findViewById<ViewGroup>(android.R.id.content).getChildAt(0).visibility = View.VISIBLE
    if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = open.cutoutMode }
    WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    // The Dashboard wasn't drawn underneath, so it catches up, as it does after another tab.
    seedDashTraces()
    lastReadings = emptyMap()
    render(ObdSession.state.value)
    updateFocus()
    updateCompassFeed()
    android.util.Log.i("OBD2Full", "closed")
}

private const val BARS_MS = 3_000L

private fun MainActivity.hideBars() = WindowInsetsControllerCompat(window, window.decorView).run {
    // Not the "transient bars" kind: that one takes the first back swipe for itself.
    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
    hide(WindowInsetsCompat.Type.systemBars())
}

/** The floating window shows its own readings: the full screen dashboard waits behind it. */
internal fun MainActivity.fullInPictureInPicture(on: Boolean) {
    if (!on && fullAfterFloating) { fullAfterFloating = false; openFullScreen(again = true); return }
    val open = full ?: return
    open.view.visibility = if (on) View.INVISIBLE else View.VISIBLE
    if (!on) open.hideBarsNow()
}

// ---------- Its readings ----------

/** Draws the layout again with other readings, still choosing. [again]: even if they're the same ones. */
private fun MainActivity.showFullReadings(keys: List<String>, again: Boolean = false) {
    val open = full ?: return
    if (keys == open.keys && !again) return
    open.keys = keys
    val compass = open.view.dash.showCompass
    open.view.dash = fullDash(open.view.dash.kind, keys)
    open.view.setCompassShown(compass)
    seedFullTrace(open.view.dash)
    open.drawn = null
    updateFocus()
    renderFull(ObdSession.state.value)
    android.util.Log.i("OBD2Full", "readings: ${keys.joinToString(",")}")
}

private fun MainActivity.showFullChoices(slot: Int) {
    val open = full ?: return
    val now = open.keys[slot]
    val unconfirmed = makerUnconfirmed
    val reading = fullReading(now)
    val limit = FullLimit(reading, FullLimits.shown(now, fullLimits()[now]), suggested = {
        val min = reading.min.toDouble(); val max = reading.max.toDouble()
        FullLimits.suggested(min, max, reading.warn?.toDouble(), FullLimits.shown(now, DriveScorer.extremes.high(now)), FullLimits.step(min, max, reading.decimals), reading.decimals)
    }, facts = { limitFacts(reading) })
    open.view.openList(slot, getString(R.string.full_change, reading.label), limit, fullChoices().map { r ->
        FullScreenView.Choice(r.key, if (r.key in unconfirmed) unconfirmedLabel(r.label) else r.label, fullValue(r.key), r.key == now, r.key != now && r.key in open.keys)
    })
}

/** "Now 91, min 24, max 98 °C": what helps to choose a limit, as far as it's known. */
private fun MainActivity.limitFacts(r: FullReading): String {
    val s = ObdSession.state.value
    val now = if (s.isConnected) s.readings[r.key] else null
    val parts = listOf("now" to now, "min" to DriveScorer.extremes.low(r.key), "max" to DriveScorer.extremes.high(r.key))
        .mapNotNull { (word, v) -> v?.let { "$word ${r.text(FullLimits.shown(r.key, it).toFloat())}" } }
    return if (parts.isEmpty()) getString(R.string.full_limit_no_reading) else (parts.joinToString(", ") + " " + r.unit).trimEnd().replaceFirstChar { it.uppercase() }
}

/** Logs which readings are over their limits when that changes (the install test follows it). */
private fun noteOver(open: FullScreen) {
    val over = open.view.dash.over
    if (over == open.over) return
    open.over = over
    android.util.Log.i("OBD2Full", "over: ${over.joinToString(",").ifEmpty { "none" }}")
}

/** "91 °C", or a dash while there's no reading. */
private fun MainActivity.fullValue(key: String): String {
    val s = ObdSession.state.value
    val r = fullReading(key)
    val v = if (s.isConnected) FullLimits.shown(key, s.readings[key]) else null
    return if (v != null) "${r.text(v.toFloat())} ${r.unit}" else if (s.isConnected && (key in s.unsupported || s.readings.containsKey(key))) "N/A" else getString(R.string.dash)
}

/** Fills [dash] from the connection's state: only what changed since [before]. */
private fun MainActivity.fillFull(dash: FullDashLayout, s: ObdSession.State, before: ObdSession.State?) {
    val on = s.isConnected
    val wasOn = before?.isConnected
    val rpm = if (on) s.readings[RPM_KEY]?.toFloat() else null
    val speed = if (on) Units.value(SPEED_KEY, s.readings[SPEED_KEY])?.toFloat() else null
    if (before == null || on != wasOn || s.readings[RPM_KEY] != before.readings[RPM_KEY] || s.readings[SPEED_KEY] != before.readings[SPEED_KEY]) {
        dash.setMain(speed, rpm)
        if (on && dash.hasTrace && s.readings[RPM_KEY] != before?.readings?.get(RPM_KEY)) dash.pushTrace(s.readings[THROTTLE_KEY]?.toFloat())
    }
    for (key in dash.keys) {
        val has = on && s.readings.containsKey(key)
        val value = if (on) s.readings[key] else null
        // The car doesn't offer it, or has stopped answering it: N/A, never an old number.
        val none = on && value == null && (has || key in s.unsupported)
        if (none) dash.setUnsupported(key) else dash.setReading(key, FullLimits.shown(key, value))
        // The reading just drawn counts too, in case its sample hasn't been noted yet.
        if (value != null) DriveScorer.extremes.note(key, value)
        dash.setRange(key, FullLimits.shown(key, DriveScorer.extremes.low(key)), FullLimits.shown(key, DriveScorer.extremes.high(key)))
        // "Charging" alone where there's no room for "Battery · charging", like the Dashboard's small tiles.
        val tight = if (key == VOLTAGE_KEY) s.charging?.short?.replaceFirstChar { it.uppercase() } else null
        dash.setLabel(key, when (key) {
            VOLTAGE_KEY -> s.charging?.let { ChargingStatus.label(it, roomy = false) }
            in GForce.KEYS -> if (PhoneMotion.status.value == PhoneMotion.Status.LEARNING) readout(key).label + " · " + getString(R.string.g_learning).lowercase(Locale.getDefault()) else null
            // A car whose oxygen sensors are laid out in four banks has other names for them.
            else -> s.standIns[key] ?: s.relabels[key]?.let { FullDash.shortName(key, it) }
        }, tight)
    }
    dash.setMotion(when (PhoneMotion.status.value) {
        PhoneMotion.Status.OFF -> GMeterView.Mode.OFF
        PhoneMotion.Status.LEARNING -> GMeterView.Mode.LEARNING
        PhoneMotion.Status.NO_SENSOR -> GMeterView.Mode.NO_SENSOR
        PhoneMotion.Status.READY -> GMeterView.Mode.LIVE
    })
    dash.setMotion(s.readings[GForce.FORWARD_KEY], s.readings[GForce.SIDE_KEY])
    dash.setTop(DriveScorer.topSpeed.value?.let { Units.speed(it).toFloat() })
}

/** Brings the full screen dashboard up to date, if it's open. Called for every change in the connection's state. */
internal fun MainActivity.renderFull(s: ObdSession.State) {
    val open = full ?: return
    val dash = open.view.dash
    fillFull(dash, s, open.drawn)
    open.drawn = s
    noteOver(open)
    val codes = s.codes
    val light = codes?.status?.lightShown == true
    dash.checkEngine = light
    dash.codes = codes?.total?.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.full_codes, it, it) }
        ?: if (light) getString(R.string.full_light) else null
    open.view.setMessage(when (s.phase) {
        ObdSession.Phase.CONNECTED -> null
        ObdSession.Phase.WAITING -> if (s.title == ObdSession.IGNITION_OFF) s.title + ". " + getString(R.string.full_ignition) else getString(R.string.full_lost)
        ObdSession.Phase.CONNECTING -> s.title
        ObdSession.Phase.ERROR, ObdSession.Phase.IDLE -> getString(R.string.full_not_connected)
    }, busy = s.phase == ObdSession.Phase.WAITING || s.phase == ObdSession.Phase.CONNECTING)
}

/** Race telemetry's trace and the Cyberpunk display's bars carry on from the last 30 seconds. */
private fun seedFullTrace(dash: FullDashLayout) {
    if (!dash.hasTrace || !ObdSession.state.value.isConnected) return
    dash.seedTrace(tracePoints(RPM_KEY).map { it?.toFloat() }, tracePoints(SPEED_KEY).map { Units.value(SPEED_KEY, it)?.toFloat() }, tracePoints(THROTTLE_KEY).map { it?.toFloat() })
}

// ---------- The setting ----------

/** Display and readings → Full screen layout: a moving preview, and the five layouts to choose from. */
internal fun MainActivity.showFullLayouts() {
    val sheet = choiceSheet(getString(R.string.full_layout)) { body, sheet ->
        val room = resources.displayMetrics.heightPixels
        val preview = FullPreviewView(this, (room * 0.42f).toInt())
        val under = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f); setTextColor(themeColor(R.attr.obdTextSecondary)); gravity = Gravity.CENTER
        }
        var drawn: ObdSession.State? = null
        val started = android.os.SystemClock.elapsedRealtime()
        fun show(kind: FullDash.Layout) {
            preview.dash = fullDash(kind, fullKeys(kind)).apply { showCompass = fullCompass(); clock = clockNow() }
            preview.dash?.let { if (ObdSession.state.value.isConnected) seedFullTrace(it) else seedSample(it, (android.os.SystemClock.elapsedRealtime() - started) / 1000.0) }
            drawn = null
        }
        show(fullLayout())
        body.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f).toInt(); gravity = Gravity.CENTER_HORIZONTAL })
        body.addView(under, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f).toInt(); bottomMargin = dp(4f).toInt() })
        val cards = FullDash.Layout.values().map { FullLayoutCard(this, it) }
        fun mark(kind: FullDash.Layout) = cards.forEach { it.chosen = it.kind == kind }
        cards.forEach { card ->
            card.setOnClickListener {
                if (card.kind == fullLayout()) return@setOnClickListener
                prefs.edit().putString(FullDash.PREF_LAYOUT, card.kind.id).apply()
                android.util.Log.i("OBD2Full", "layout: ${card.kind.id}")
                mark(card.kind); show(card.kind); showFullLayoutSetting()
            }
            body.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f).toInt() })
        }
        mark(fullLayout())
        sheetNote(body, getString(R.string.full_layout_note))
        sheetStackedButtons(body, listOf(getString(R.string.full_open) to { sheet.dismiss(); openFullScreen() }))

        // The car's readings while it's connected, else a made-up drive. It stops when the sheet closes.
        val drive = lifecycleScope.launch {
            while (isActive) {
                val dash = preview.dash ?: break
                val s = ObdSession.state.value
                val live = s.isConnected
                val words = getString(if (live) R.string.full_preview_live else R.string.full_preview_sample)
                if (under.text.toString() != words) under.text = words
                dash.flashes = live
                if (live) {
                    if (s !== drawn) fillFull(dash, s, drawn?.takeIf { it.isConnected })
                    drawn = s
                } else {
                    drawn = null
                    sampleFull(dash, (android.os.SystemClock.elapsedRealtime() - started) / 1000.0)
                }
                delay(if (live) 100 else SAMPLE_MS)
            }
        }
        sheet.setOnDismissListener { drive.cancel(); if (currentSheet === sheet) currentSheet = null }
    }
    currentSheet = sheet
}

private const val SAMPLE_MS = 160L
/** How far along their scales the made-up drive takes the readings. */
private val SAMPLE_RANGE = mutableMapOf<String, Pair<Double, Double>>()

/** One moment of the made-up drive, [t] seconds in. */
private fun MainActivity.sampleFull(dash: FullDashLayout, t: Double) {
    dash.setMain(Units.speed(FullDash.sample(FullDash.SPEED, t) * 200).toFloat(), (FullDash.sample(FullDash.RPM, t) * 8000).toFloat())
    dash.setTop(Units.speed(112.0).toFloat())
    for (key in dash.keys) {
        val r = readout(key)
        // Speed's and engine speed's scales are longer than the drive's.
        fun shown(f: Double) = when (key) {
            SPEED_KEY -> Units.speed(f * 200)
            RPM_KEY -> f * 8000
            else -> r.min + (r.max - r.min) * f
        }
        dash.setReading(key, shown(FullDash.sample(key, t)))
        // Its lowest and highest are the made-up drive's own.
        val (low, high) = SAMPLE_RANGE.getOrPut(key) { (0..48).map { FullDash.sample(key, it * 0.5) }.let { it.min() to it.max() } }
        dash.setRange(key, shown(low), shown(high))
    }
    dash.setMotion(GMeterView.Mode.LIVE)
    dash.setMotion(0.12 * Math.sin(t / 2.3), 0.2 * Math.sin(t / 3.1))
    if (dash.hasTrace) dash.pushTrace((FullDash.sample(THROTTLE_KEY, t) * 100).toFloat())
}

/** The made-up drive's last 30 seconds, for the styles that draw them. */
private fun seedSample(dash: FullDashLayout, now: Double) {
    if (!dash.hasTrace) return
    val at = (TowerRowView.HISTORY - 1 downTo 0).map { now - it * TowerRowView.TRACE_STEP_MS / 1000.0 }
    dash.seedTrace(
        at.map { (FullDash.sample(FullDash.RPM, it) * 8000).toFloat() },
        at.map { Units.speed(FullDash.sample(FullDash.SPEED, it) * 200).toFloat() },
        at.map { (FullDash.sample(THROTTLE_KEY, it) * 100).toFloat() },
    )
}
