package com.obdreader.app.car

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.core.graphics.drawable.IconCompat
import com.obdreader.app.R
import com.obdreader.app.obd.CodeStatus
import com.obdreader.app.session.ObdSession

/**
 * The buttons at the top of the Android Auto dashboard. Android Auto allows two there, and only one
 * of them may have words: a second one with words closes the app (issue #84). So the main button has
 * the words and the other one is an icon.
 */
internal object CarButtons {

    /** What each button does. */
    class Actions(val codes: () -> Unit, val connect: () -> Unit, val demo: () -> Unit, val disconnect: () -> Unit)

    /** The codes button: "No codes" only when the car said so, the same rule as the phone's green banner. */
    fun codesLabel(codes: CodeStatus?): String = when {
        codes == null -> "Codes"
        codes.stored + codes.pending > 0 -> "Codes (${codes.stored + codes.pending})"
        codes.look == CodeStatus.Look.ALL_CLEAR -> "No codes"
        else -> "Codes"
    }

    /** [codes] is null before they've been read; [adapterSaved] is whether there's one to connect to. */
    fun strip(context: Context, phase: ObdSession.Phase, codes: CodeStatus?, adapterSaved: Boolean, does: Actions): ActionStrip {
        val strip = ActionStrip.Builder()
        when (phase) {
            ObdSession.Phase.CONNECTED -> {
                strip.addAction(words(codesLabel(codes), does.codes))
                strip.addAction(icon(context, R.drawable.ic_car_disconnect, does.disconnect))
            }
            ObdSession.Phase.CONNECTING, ObdSession.Phase.WAITING -> strip.addAction(words("Stop", does.disconnect))
            else -> if (adapterSaved) {
                strip.addAction(words("Connect", does.connect))
                strip.addAction(icon(context, R.drawable.ic_car_demo, does.demo))
            } else {
                strip.addAction(words("Demo", does.demo))
            }
        }
        return strip.build()
    }

    private fun words(title: String, does: () -> Unit) = Action.Builder().setTitle(title).setOnClickListener { does() }.build()

    /** In the car's own colour, so it shows up on a light screen as well as a dark one. */
    private fun icon(context: Context, @DrawableRes id: Int, does: () -> Unit) = Action.Builder()
        .setIcon(CarIcon.Builder(IconCompat.createWithResource(context, id)).setTint(CarColor.DEFAULT).build())
        .setOnClickListener { does() }
        .build()

    /**
     * Debug builds: puts the buttons for every state on a real template, which throws when they break
     * Android Auto's rules, as opening the app in the car would. Returns how many states passed.
     */
    fun check(context: Context): Int {
        val nothing = Actions({}, {}, {}, {})
        var passed = 0
        for (phase in ObdSession.Phase.values()) for (codes in listOf(null, CodeStatus(0, 0, lightOn = false), CodeStatus(0, 0, lightOn = true), CodeStatus(2, 1, lightOn = true))) for (saved in listOf(true, false)) {
            val tile = GridItem.Builder().setTitle("Speed").setImage(CarIcon.APP_ICON).build()
            GridTemplate.Builder().setTitle("OBD2 Reader").setHeaderAction(Action.APP_ICON)
                .setActionStrip(strip(context, phase, codes, saved, nothing))
                .setSingleList(ItemList.Builder().addItem(tile).build())
                .build()
            passed++
        }
        return passed
    }
}
