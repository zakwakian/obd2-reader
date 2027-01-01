package com.obdreader.app.car

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.obdreader.app.R
import com.obdreader.app.obd.FullLimits
import com.obdreader.app.obd.Pids
import com.obdreader.app.obd.Units
import com.obdreader.app.session.AppPrefs
import com.obdreader.app.session.DriveScorer
import com.obdreader.app.session.ObdSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

/**
 * Setting a reading's limit on the car's own screen. It's the same limit as on the phone, saved with the car.
 *
 * Android Auto has no number pad for apps, and only a few *new* screens in a row are allowed (see
 * [DashboardScreen]). So this is always the same six tiles with the same titles, where only the pictures
 * and the small text change: every tap on Lower and Raise is a free refresh, and there can be any number of them.
 */
class LimitScreen internal constructor(carContext: CarContext, private val tile: DashboardScreen.Tile) : Screen(carContext) {

    private val prefs = AppPrefs.of(carContext)
    private val carTiles = CarTiles(carContext)
    private val limits = Limits(tile)
    private var sent: DashboardScreen.Frame? = null
    private var next: DashboardScreen.Frame? = null
    private val watcher = "car@" + System.identityHashCode(this)

    private val does = Does(
        move = { up -> set(limits.moved(limit(), up, highest())) },
        switch = { set(if (limit() != null) null else limits.suggested(highest())) },
        reset = { DriveScorer.extremes.clear(tile.key); ObdSession.state.value.readings[tile.key]?.let { DriveScorer.extremes.note(tile.key, it) }; redraw() },
    )

    init {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // The reading follows the car here too, sent only when something on the screen changed.
                launch {
                    while (isActive) {
                        delay(REFRESH_MS)
                        // Without the memory for the pictures, the screen stays as it is and tries again shortly.
                        val frame = try { frame() } catch (e: OutOfMemoryError) { delay(MEMORY_REST_MS); continue }
                        if (!withContext(Dispatchers.Default) { frame.looksLike(sent) }) { next = frame; invalidate() }
                    }
                }
                launch {
                    ObdSession.watching(watcher, true, setOf(tile.key))
                    try { kotlinx.coroutines.awaitCancellation() } finally { ObdSession.watching(watcher, false) }
                }
            }
        }
    }

    private fun limit(): Double? = FullLimits.shown(tile.key, AppPrefs.limits(prefs)[tile.key])
    private fun highest(): Double? = FullLimits.shown(tile.key, DriveScorer.extremes.high(tile.key))

    private fun set(v: Double?) {
        AppPrefs.setLimit(prefs, tile.key, v)
        android.util.Log.i("OBD2Car", "limit: ${tile.key} ${v ?: "none"}")
        redraw()
    }

    private fun redraw() { next = null; invalidate() }

    override fun onGetTemplate(): Template {
        // The car must get a screen here, so without the memory to draw the pictures it has plain ones.
        val frame = next ?: try { frame() } catch (e: OutOfMemoryError) { carTiles.reset(); frame(pictures = false) }
        next = null
        sent = frame
        return frame.template
    }

    private fun frame(pictures: Boolean = true): DashboardScreen.Frame {
        val s = ObdSession.state.value
        val limit = limit()
        val now = if (pictures) now(s) else null
        val words = limits.words(limit, DashboardScreen.range(tile, s))
        return DashboardScreen.Frame(
            template(carContext, tile, words, limit?.let { tile.text(it) }, now ?: icon(carContext, R.drawable.ic_car_tile), does, pictures),
            listOfNotNull(carTiles.lastPicture.takeIf { now != null }), words + (if (now == null) "no picture" else ""),
        )
    }

    /** The reading's own tile, as on the Dashboard; null without the memory (or the luck) to draw it. */
    private fun now(s: ObdSession.State): CarIcon? = try {
        fun value(key: String) = FullLimits.shown(key, s.readings[key])?.toFloat()
        carTiles.limits = AppPrefs.limits(prefs).mapValues { (k, v) -> FullLimits.shown(k, v) }
        val rpm = DashboardScreen.rpmTile(carContext)
        carTiles.image(
            CarTiles.Reading(tile.key, tile.unit, tile.decimals, tile.min, tile.max, tile.warnAt, value(tile.key), tile.key in s.unsupported),
            speed = value(HEX_SPEED), rpm = value(HEX_RPM), rpmMax = rpm.max, redline = rpm.warnAt ?: 6500f, speedMax = Units.speed(240.0).toFloat(), speedUnit = Units.speedUnit,
            top = DriveScorer.topSpeed.value?.let { Units.speed(it).toFloat() }, checkEngine = s.codes?.status?.lightShown == true,
        )
    } catch (e: OutOfMemoryError) {
        carTiles.reset(); null
    } catch (e: Exception) {
        android.util.Log.w("OBD2Car", "limit tile: ${e.message}"); null
    }

    /** What each tile does. */
    internal class Does(val move: (up: Boolean) -> Unit, val switch: () -> Unit, val reset: () -> Unit)

    /** How [t]'s limit moves, in the units shown. */
    internal class Limits(private val t: DashboardScreen.Tile) {
        private val min = t.min.toDouble(); private val max = t.max.toDouble()
        private val step = FullLimits.step(min, max, t.decimals)
        private val range = FullLimits.range(min, max, t.unit, t.decimals)

        fun suggested(highest: Double?) = FullLimits.suggested(min, max, t.warnAt?.toDouble(), highest, step, t.decimals)
        /** One step from [limit]; with none yet, the first tap turns it on. */
        fun moved(limit: Double?, up: Boolean, highest: Double?) = if (limit == null) suggested(highest) else FullLimits.move(limit, up, step, range, t.decimals)

        /** The small text under each tile. */
        fun words(limit: Double?, minMax: String?): List<String> {
            val tap = if (limit != null) "${t.text(abs(step))} ${t.unit}".trim() + " a tap" else "Turns it on"
            return listOf(
                tap,
                if (limit != null) "${t.text(limit)} ${t.unit}".trim() + " · red above" else "No limit",
                tap,
                minMax ?: "No reading yet",
                if (limit != null) "On" else "Off",
                "Min and Max",
            )
        }
    }

    internal companion object {
        private const val REFRESH_MS = 500L
        private const val MEMORY_REST_MS = 3_000L
        private val HEX_RPM = String.format(Locale.US, "%02X", Pids.RPM)
        private val HEX_SPEED = String.format(Locale.US, "%02X", Pids.SPEED)
        private val TITLES = listOf("Lower", "Limit", "Raise", "Now", "On or off", "Reset") // fixed: see above

        private fun icon(context: Context, @DrawableRes id: Int) = CarIcon.Builder(IconCompat.createWithResource(context, id)).setTint(CarColor.DEFAULT).build()

        private fun template(context: Context, t: DashboardScreen.Tile, words: List<String>, limit: String?, now: CarIcon, does: Does, drawn: Boolean = true): Template {
            val plain = icon(context, R.drawable.ic_car_tile)
            val pictures = listOf(
                icon(context, R.drawable.ic_car_lower), if (drawn) CarLivery.figures(limit ?: "–") else plain, icon(context, R.drawable.ic_car_raise),
                now, if (drawn) CarLivery.switch(context, limit != null) else plain, icon(context, R.drawable.ic_car_reset),
            )
            val taps = listOf<(() -> Unit)?>({ does.move(false) }, null, { does.move(true) }, null, does.switch, does.reset)
            val items = ItemList.Builder()
            TITLES.forEachIndexed { i, title ->
                items.addItem(GridItem.Builder().setTitle(title).setText(words[i]).setImage(pictures[i], GridItem.IMAGE_TYPE_LARGE)
                    .apply { taps[i]?.let { tap -> setOnClickListener { tap() } } }.build())
            }
            return GridTemplate.Builder().setTitle("${t.title} limit").setHeaderAction(Action.BACK).setSingleList(items.build()).build()
        }

        /** Debug builds: [t]'s limit screen on a real template, with and without a limit, which throws when it breaks Android Auto's rules. */
        internal fun check(context: Context, t: DashboardScreen.Tile) {
            val l = Limits(t)
            val first = l.suggested(null)
            check(l.moved(first, true, null) >= first && l.moved(first, false, null) < first) { "limit ${t.key}" }
            for (v in listOf(null, first)) template(context, t, l.words(v, null), v?.let { t.text(it) }, CarIcon.APP_ICON, Does({}, {}, {}))
        }
    }
}
