package com.obdreader.app

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RadioGroup
import com.google.android.material.radiobutton.MaterialRadioButton
import com.obdreader.app.obd.Boost
import com.obdreader.app.obd.BoostScale
import com.obdreader.app.obd.FullLimits
import com.obdreader.app.obd.Units
import com.obdreader.app.session.AppPrefs
import com.obdreader.app.ui.FullLimit
import com.obdreader.app.ui.FullReading
import com.obdreader.app.ui.StepRow

/** "−15 to 22 psi": where the boost gauge starts and ends now. */
internal fun MainActivity.boostScaleLabel(): String = BoostScale.text(BoostScale.shown(BoostScale.now))

/**
 * Where the boost gauge starts and ends: the app's own scale, the usual one for a petrol engine or a
 * diesel, or any other, set with − and + or typed. Saved with the chosen car. [onSave] runs just before the
 * screen is built again with the new one.
 */
internal fun MainActivity.showBoostScale(onSave: () -> Unit = {}) {
    val before = BoostScale.shown(BoostScale.now)
    var ends = before
    choiceSheet(getString(R.string.boost_scale)) { body, sheet ->
        sheetNote(body, getString(R.string.boost_scale_note))
        val picks = listOf(BoostScale.shown(BoostScale.STANDARD), BoostScale.petrol, BoostScale.diesel)
        val names = listOf(R.string.boost_scale_standard, R.string.boost_scale_petrol, R.string.boost_scale_diesel).mapIndexed { i, n -> getString(n, BoostScale.text(picks[i])) } + getString(R.string.boost_scale_own)
        val from = StepRow(this, getString(R.string.boost_scale_start)); val to = StepRow(this, getString(R.string.boost_scale_end))
        from.number.id = R.id.boostStart; to.number.id = R.id.boostEnd; to.raise.id = R.id.boostEndRaise
        val radios = RadioGroup(this)
        var filling = false
        fun unit(v: Double) = "${BoostScale.text(v)} ${Units.pressure.unit}"
        /** Shows [ends], and ticks the choice they match; picking "Your own" keeps them as they are. */
        fun show(own: Boolean = false) {
            from.show(unit(ends.start)); to.show(unit(ends.end))
            filling = true
            val at = picks.indexOf(ends).takeIf { it >= 0 && !own } ?: picks.size
            (radios.getChildAt(at) as MaterialRadioButton).isChecked = true
            filling = false
        }
        names.forEachIndexed { i, name ->
            radios.addView(MaterialRadioButton(this).apply {
                id = View.generateViewId(); text = name; minimumHeight = dp(48f).toInt()
                setOnCheckedChangeListener { _, on -> if (on && !filling) { picks.getOrNull(i)?.let { ends = it }; show(own = i == picks.size) } }
            })
        }
        body.addView(radios, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f).toInt() })
        /** One end, set with its buttons or typed. */
        fun row(r: StepRow, name: Int, value: () -> Double, within: () -> ClosedFloatingPointRange<Double>, set: (Double) -> Unit) {
            r.onMove = { up -> set(FullLimits.move(value(), up, BoostScale.step, within(), BoostScale.decimals)); show() }
            r.onType = {
                typeNumber({
                    val w = within()
                    val reading = FullReading(Boost.KEY, Boost.LABEL, Units.pressure.unit, BoostScale.decimals, w.start.toFloat(), w.endInclusive.toFloat(), null)
                    FullLimit(reading, value(), { value() }, { getString(R.string.full_limit_range, BoostScale.text(w.start), unit(w.endInclusive)) }, getString(name), w)
                }) { v -> if (v != null) { set(v); show() } }
            }
            body.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f).toInt() })
        }
        row(from, R.string.boost_scale_start, { ends.start }, { BoostScale.startRange(ends.end) }) { ends = ends.copy(start = it) }
        row(to, R.string.boost_scale_end, { ends.end }, { BoostScale.endRange(ends.start) }) { ends = ends.copy(end = it) }
        // Both boxes as wide as the longest number either can hold, so the buttons line up and stay put.
        listOf(from, to).forEach { it.makeRoom(listOf(unit(BoostScale.most.start), unit(BoostScale.most.endInclusive))) }
        show()
        sheetButtons(body, getString(R.string.save) to {
            sheet.dismiss()
            if (ends != before) {
                val scale = BoostScale.saved(ends)
                prefs.edit().apply { if (scale == BoostScale.STANDARD) remove(BoostScale.PREF) else putString(BoostScale.PREF, BoostScale.encode(scale)) }.apply()
                AppPrefs.applyUnits(prefs)
                android.util.Log.i("OBD2Full", "boost gauge: ${BoostScale.text(ends)}")
                onSave()
                recreate() // builds every boost gauge again
            }
        })
    }
}
