package com.obdreader.app

import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.obdreader.app.MainActivity.Companion.RPM_KEY
import com.obdreader.app.MainActivity.Companion.SPEED_KEY
import com.obdreader.app.obd.Boost
import com.obdreader.app.obd.CarReadings
import com.obdreader.app.obd.BoostScale
import com.obdreader.app.obd.FullLimits
import com.obdreader.app.obd.LimitScale
import com.obdreader.app.session.AppPrefs
import com.obdreader.app.session.DriveScorer
import com.obdreader.app.session.ObdSession
import com.obdreader.app.ui.FullLimit
import com.obdreader.app.ui.FullLimitBox
import com.obdreader.app.ui.FullLimitPad
import com.obdreader.app.ui.FullReading
import com.obdreader.app.ui.LimitMain
import com.obdreader.app.ui.LimitReadout
import com.obdreader.app.ui.panelBackground
import com.obdreader.app.ui.themeColor
import com.obdreader.app.ui.uiTypeface
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Limits on the normal Dashboard: the readings' red and their lowest and highest, the sheet that sets
// one, and the list of them all in Diagnostics. The same limits work full screen and in Android Auto.

// ---------- On the Dashboard ----------

/** Every place the Dashboard shows [key] in a readout of its own. */
private fun MainActivity.limitReadouts(key: String): List<LimitReadout> = listOfNotNull(
    tiles[key], decals[key], cyberChips[key], retroChips[key], rallyBlocks[key], hairlineRows[key], wasteSlots[key], limitPanels[key],
)

/** The chosen style's main display. */
private fun MainActivity.limitMain(): LimitMain? = listOfNotNull<LimitMain>(roundel, cockpitRing, cyberHud, retroDash, rallyRev, hairlineDial, wasteDash).firstOrNull()

private fun MainActivity.dashKeys(): Set<String> = tiles.keys + bigKeys + RPM_KEY + SPEED_KEY

/** Once the Dashboard is built: tapping a reading sets its limit. */
internal fun MainActivity.setupLimits() {
    fun tap(v: View, keys: List<String>) {
        v.setOnClickListener { if (keys.size == 1) showLimit(keys[0]) else showLimits(keys) }
        // A screen reader says what the tap is for: "double tap to set a limit".
        ViewCompat.replaceAccessibilityAction(v, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK, getString(R.string.limits_tap), null)
    }
    for (key in dashKeys()) limitReadouts(key).forEach { r ->
        // A Field unit's readings are drawn by its one screen, which has a tap of its own below.
        (r as? View ?: (r as? com.obdreader.app.ui.LimitPanel)?.box)?.let { tap(it, listOf(key)) }
    }
    // The first chosen reading's place, for the install test.
    limitReadouts(slots[0]).firstNotNullOfOrNull { it as? View ?: (it as? com.obdreader.app.ui.LimitPanel)?.box }?.id = R.id.dashReading
    limitMain()?.let { m ->
        // The dial shows both speeds (a Field unit its four readings too), so its tap asks which.
        val keys = (if (m.speedMarks != null) listOf(SPEED_KEY) else emptyList()) + RPM_KEY + if (m is com.obdreader.app.ui.FieldScreenView) wasteSlots.keys else emptySet()
        tap(m as View, keys)
    }
    findViewById<View>(R.id.limitsRow).apply {
        background = panelBackground()
        setOnClickListener { showLimits() }
    }
    findViewById<TextView>(R.id.boostSetting).text = boostScaleLabel()
    findViewById<TextView>(R.id.boostHelp).text = getString(R.string.boost_scale_help, BoostScale.text(BoostScale.diesel))
    findViewById<View>(R.id.boostRow).apply {
        background = panelBackground()
        setOnClickListener { showBoostScale() }
    }
    applyLimits()
}

/** Gives every reading on screen its limit: after one is set, here or in the car, and when the phone is turned. */
internal fun MainActivity.applyLimits() {
    val limits = AppPrefs.limits(prefs)
    for (key in dashKeys()) limitReadouts(key).forEach {
        it.marks.limit = FullLimits.shown(key, limits[key])
        // Sideways there's no height to spare for them: the tap shows them there. Speed has its top speed.
        it.marks.rangeLine = !landscape && key != SPEED_KEY && key != RPM_KEY
    }
    limitMain()?.let {
        it.speedMarks?.limit = FullLimits.shown(SPEED_KEY, limits[SPEED_KEY])
        it.rpmMarks?.limit = limits[RPM_KEY]
    }
    full?.let { open -> open.keys.forEach { open.view.dash.setLimit(it, FullLimits.shown(it, limits[it])) }; noteOver(open) }
    noteDashOver()
    findViewById<TextView>(R.id.limitsSetting)?.text = if (limits.isEmpty()) getString(R.string.limits_none) else getString(R.string.limits_set, limits.size)
}

/**
 * Draws every reading again when the app comes back to the screen. A fade stops while it can't be seen, and a
 * reading that doesn't change isn't drawn again, so one over its limit could otherwise stay stuck halfway.
 */
internal fun MainActivity.wakeLimits() {
    for (key in dashKeys()) limitReadouts(key).forEach { it.marks.wake() }
    (limitMain() as? View)?.invalidate()
    full?.view?.dash?.wake()
}

/** Saves [key]'s limit (in the units shown; null for none) with the chosen car. */
internal fun MainActivity.saveLimit(key: String, shown: Double?) {
    AppPrefs.setLimit(prefs, key, shown)
    android.util.Log.i("OBD2Full", "limit: $key ${shown ?: "none"}")
    applyLimits()
}

/** The lowest and highest under a reading that just changed to [value] (in the car's own units). */
internal fun MainActivity.showRange(key: String, value: Double?) {
    // The reading just drawn counts too, in case its sample hasn't been noted yet.
    if (value != null) DriveScorer.extremes.note(key, value)
    val low = FullLimits.shown(key, DriveScorer.extremes.low(key)); val high = FullLimits.shown(key, DriveScorer.extremes.high(key))
    limitReadouts(key).forEach { it.marks.setRange(low, high) }
}

/** Logs which readings on the Dashboard are over their limits when that changes (the install test follows it). */
internal fun MainActivity.noteDashOver() {
    val over = dashKeys().filter { k -> limitReadouts(k).any { it.marks.over } }.toMutableSet()
    limitMain()?.let { if (it.speedMarks?.over == true) over += SPEED_KEY; if (it.rpmMarks?.over == true) over += RPM_KEY }
    if (over == dashOver) return
    dashOver = over
    android.util.Log.i("OBD2Full", "dashboard over: ${over.sorted().joinToString(",").ifEmpty { "none" }}")
}

// ---------- Setting one ----------

/** What's needed to set [r]'s limit; [facts] is the line under its name. */
internal fun MainActivity.limitOf(r: FullReading, facts: () -> String): FullLimit {
    return FullLimit(r, FullLimits.shown(r.key, AppPrefs.limits(prefs)[r.key]), suggested = {
        LimitScale(r.key, r.min.toDouble(), r.max.toDouble(), r.unit, r.decimals).suggested(r.warn?.toDouble(), FullLimits.shown(r.key, DriveScorer.extremes.high(r.key)))
    }, facts = facts)
}

/** One reading: what it is now, its lowest and highest, and its limit. Changes are saved as they're made. [onRebuild]: the screen is about to be built again. */
internal fun MainActivity.showLimit(key: String, onRebuild: () -> Unit = {}, onChange: () -> Unit = {}) {
    // Under the name the Dashboard gives it on this car.
    val r = fullReading(key).let { it.copy(label = ObdSession.state.value.nameFor(key) ?: it.label) }
    val three = mutableListOf<() -> Unit>()
    val sheet = choiceSheet(r.label) { body, sheet ->
        val facts = LinearLayout(this).apply { background = sheetPanel(); val p = dp(14f).toInt(); setPadding(p, dp(10f).toInt(), p, dp(10f).toInt()) }
        fun fact(name: Int, value: () -> Double?) {
            val figure = TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f); typeface = uiTypeface(600); fontFeatureSettings = "tnum"; maxLines = 1
                setTextColor(themeColor(R.attr.obdTextPrimary))
            }
            facts.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@showLimit).apply { setText(name); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setTextColor(themeColor(R.attr.obdTextSecondary)) })
                addView(figure)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            three += {
                val s = FullLimits.shown(key, value())?.let { r.text(it.toFloat()) } ?: getString(R.string.dash)
                if (figure.text.toString() != s) figure.text = s
            }
        }
        fact(R.string.limits_reading) { ObdSession.state.value.takeIf { it.isConnected }?.readings?.get(key) }
        fact(R.string.limits_low) { DriveScorer.extremes.low(key) }
        fact(R.string.limits_high) { DriveScorer.extremes.high(key) }
        body.addView(facts, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f).toInt() })

        val limit = limitOf(r) { getString(R.string.limits_what) }
        val box = FullLimitBox(this)
        box.onChange = { v -> saveLimit(key, v); onChange() }
        box.onType = { typeNumber({ limitOf(r) { limitFacts(r) } }) { v -> limit.value = v; box.show(limit); saveLimit(key, v); onChange() } }
        box.show(limit)
        body.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f).toInt() })
        sheetNote(body, getString(R.string.limits_saved))
        // Boost's gauge has a scale of its own to set, beside its limit.
        if (key == Boost.KEY) sheetRow(body, getString(R.string.boost_scale), boostScaleLabel()) { showBoostScale { sheet.dismiss(); onRebuild() } }
        sheetButtons(body, getString(R.string.done) to { sheet.dismiss() })
    }
    keepFresh(sheet) { three.forEach { it() } }
}

/** The number pad, on a sheet of its own. */
internal fun MainActivity.typeNumber(number: () -> FullLimit, onSave: (Double?) -> Unit) {
    val sheet = BottomSheetDialog(this)
    val pad = FullLimitPad(this).apply {
        val side = dp(20f).toInt(); setPadding(side, dp(8f).toInt(), side, dp(12f).toInt())
        onBack = { sheet.dismiss() }
        this.onSave = { onSave(it); sheet.dismiss() }
        show(number())
    }
    val height = minOf(dp(PAD_HEIGHT), resources.displayMetrics.heightPixels * 0.9f).toInt()
    sheet.setContentView(android.widget.FrameLayout(this).apply { addView(pad, ViewGroup.LayoutParams.MATCH_PARENT, height) })
    sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    sheet.behavior.skipCollapsed = true
    sheet.show()
    sheetShown(sheet)
    keepFresh(sheet) { pad.updateFacts() }
}
private const val PAD_HEIGHT = 420f

/** Calls [refresh] now and while [sheet] is open, so it follows the car. */
private fun MainActivity.keepFresh(sheet: BottomSheetDialog, refresh: () -> Unit) {
    refresh()
    lifecycleScope.launch { while (sheet.isShowing) { delay(500); refresh() } }
}

// ---------- The list ----------

/** The limits of [only] these readings, or of every reading there is, each opening its own sheet. */
internal fun MainActivity.showLimits(only: List<String>? = null) {
    val rows = mutableMapOf<String, TextView>()
    fun value(key: String) = FullLimits.shown(key, AppPrefs.limits(prefs)[key])
        ?.let { val r = fullReading(key); "${r.text(it.toFloat())} ${r.unit}".trimEnd() } ?: getString(R.string.full_limit_none)
    choiceSheet(getString(R.string.limits)) { body, sheet ->
        fun nameNow(key: String) = ObdSession.state.value.nameFor(key) ?: readout(key).label
        fun row(key: String) {
            val name = nameNow(key)
            rows[key] = sheetRow(body, name, value(key)) {
                showLimit(key, onRebuild = { sheet.dismiss() }) {
                    rows[key]?.let { it.text = value(key); (it.parent as View).contentDescription = "$name: ${it.text}" }
                }
            }
        }
        if (only != null) { only.forEach { row(it) }; return@choiceSheet }
        sheetNote(body, getString(R.string.limits_saved))
        // First what's on the phone's and the car's screens, and whatever has a limit already.
        val all = fullChoices().map { it.key }
        val near = listOf(SPEED_KEY, RPM_KEY) + slots + wasteSlots.keys + CarReadings.decode(prefs.getString(AppPrefs.CAR_READINGS, null).orEmpty()) + AppPrefs.limits(prefs).keys
        val first = near.distinct().filter { it in all }
        sheetHeading(body, getString(R.string.limits_now))
        first.forEach { row(it) }
        sheetHeading(body, getString(R.string.limits_more))
        (all - first.toSet()).sortedBy { nameNow(it).lowercase() }.forEach { row(it) }
    }
}
