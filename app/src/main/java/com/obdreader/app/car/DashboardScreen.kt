package com.obdreader.app.car

import android.content.Context
import android.os.SystemClock
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.obdreader.app.obd.Boost
import com.obdreader.app.obd.BoostScale
import com.obdreader.app.obd.CarReadings
import com.obdreader.app.obd.DemoTransport
import com.obdreader.app.obd.FullLimits
import com.obdreader.app.obd.MakerLive
import com.obdreader.app.obd.Pids
import com.obdreader.app.obd.Units
import com.obdreader.app.session.AppPrefs
import com.obdreader.app.session.DriveScorer
import com.obdreader.app.session.ObdSession
import com.obdreader.app.ui.SmoothValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The Android Auto screen: big, glanceable live readings while driving, built from Android
 * Auto's driving-safe templates.
 *
 * Two Android Auto rules shape it:
 * - A screen may only send 5 *new* templates before the car closes the app with an error.
 *   An update only counts as a refresh (free) if the title, the number of tiles and each tile's
 *   title stay the same. So there's one grid for every state (not connected, connecting,
 *   live, ignition off) with fixed tile titles; the live numbers are drawn into the tiles'
 *   images, and the status goes in the engine-speed tile's text.
 * - Nothing on the car's screen may flash, so a tile over its limit turns red and stays red.
 * - The car throttles how often the screen redraws. Within that, the screen refreshes several
 *   times a second, and each reading glides between refreshes, like the phone's Dashboard.
 */
class DashboardScreen(carContext: CarContext) : Screen(carContext) {

    /** One reading on the car's screen, in the units shown. */
    internal class Tile(val key: String, val title: String, val unit: String, val decimals: Int, val min: Float, val max: Float, val warnAt: Float?) {
        /** A figure as it's written for this reading. */
        fun text(v: Double): String = String.format(Locale.US, "%.${decimals}f", v).let { if (it.startsWith("-") && it.none { c -> c in '1'..'9' }) it.drop(1) else it }

        val smooth = SmoothValue(tauMs = 140f, settle = if (decimals > 0) 0.05f else 0.5f, maxStepMs = 300L, firstStepMs = REFRESH_MS)
    }

    private var tilesFor: String? = null
    private var tiles: List<Tile> = emptyList()

    /** The tiles, rebuilt when the chosen readings (new titles count as a new template, so only then), the units or the boost gauge's ends change. */
    private fun currentTiles(): List<Tile> {
        val saved = AppPrefs.of(carContext).getString(AppPrefs.CAR_READINGS, null).orEmpty()
        val now = "$saved|${Units.mph}|${Units.fahrenheit}|${Units.pressure}|${BoostScale.now}"
        if (now != tilesFor || tiles.isEmpty()) {
            tiles = buildTiles(carContext, CarReadings.decode(saved))
            tilesFor = now
            carTiles.reset()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) ObdSession.watching(watcher, true, tileKeys())
        }
        return tiles
    }

    /** What the tiles show, so the readings only read while they're on screen (Gearbox temp) are read for them. */
    private fun tileKeys(): Set<String> = tiles.map { it.key }.toSet()

    private val carTiles = CarTiles(carContext)
    private var lastPhase: ObdSession.Phase? = null
    private var lastTitle: String? = null

    init {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Status changes: redraw straight away, and say the important ones out loud as a toast.
                launch {
                    ObdSession.state.collect { s ->
                        if (s.phase != lastPhase || s.title != lastTitle) {
                            if (s.phase == ObdSession.Phase.ERROR && lastPhase != null) {
                                CarToast.makeText(carContext, "${s.title}. ${s.detail}", CarToast.LENGTH_LONG).show()
                            }
                            lastPhase = s.phase
                            lastTitle = s.title
                            next = null // drawn before the change: draw afresh when the car asks
                            invalidate()
                        }
                    }
                }
                // Live readings: several times a second while connected, so values glide. Each screen
                // is drawn here first and only sent to the car when something on it changed, so a
                // steady screen (parked, cruising) isn't redrawn and resent five times a second.
                launch {
                    while (isActive) {
                        delay(REFRESH_MS)
                        if (ObdSession.state.value.isConnected || tiles.any { it.smooth.target != null && it.smooth.shown != it.smooth.target }) {
                            // Not enough memory for the pictures just now: leave the screen as it is and try again shortly.
                            val frame = try { build() } catch (e: OutOfMemoryError) { outOfMemory(e); delay(MEMORY_REST_MS); continue }
                            val last = sent
                            // Comparing pictures is work for a background thread (the pictures don't change once drawn).
                            if (!kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { frame.looksLike(last) }) {
                                next = frame
                                invalidate()
                            }
                        }
                    }
                }
                // While this screen is up, live data keeps its usual pace even with the phone's screen off.
                launch {
                    currentTiles()
                    ObdSession.watching(watcher, true, tileKeys())
                    try { kotlinx.coroutines.awaitCancellation() } finally { ObdSession.watching(watcher, false) }
                }
            }
        }
    }

    /** This screen in [ObdSession.watching]. */
    private val watcher = "car@" + System.identityHashCode(this)

    /**
     * One car screen as drawn: the template, and what's on it (each tile's picture and text, and the
     * buttons), to tell whether the next one looks any different.
     */
    internal class Frame(val template: Template, val pictures: List<android.graphics.Bitmap?>, val texts: List<String>) {
        /** True when [other] would look exactly the same on the car's screen. */
        @androidx.annotation.WorkerThread
        fun looksLike(other: Frame?): Boolean {
            if (other == null || texts != other.texts || pictures.size != other.pictures.size) return false
            return pictures.indices.all { i ->
                val a = pictures[i]
                val b = other.pictures[i]
                // A tile drawn another way (the plain fallback) can't be compared: count it as changed.
                a != null && b != null && a.sameAs(b)
            }
        }
    }

    /** The last screen handed to the car, and one drawn and waiting for the car to ask for it. */
    private var sent: Frame? = null
    private var next: Frame? = null

    override fun onGetTemplate(): Template {
        // The car must get a screen here. Without the memory to draw the pictures, the readings go in as words.
        val frame = next ?: try { build() } catch (e: OutOfMemoryError) { outOfMemory(e); build(pictures = false) }
        next = null
        sent = frame
        return frame.template
    }

    private fun outOfMemory(e: OutOfMemoryError) {
        android.util.Log.w("OBD2Car", "no memory for the tiles: ${e.message}")
        carTiles.reset() // the pieces they're drawn with can go too
        next = null
    }

    /** The car screen as it is now. Without [pictures] each tile has a plain icon, with its reading in the text. */
    private fun build(pictures: Boolean = true): Frame {
        val s = ObdSession.state.value
        val now = SystemClock.uptimeMillis()
        val tiles = currentTiles()
        val items = ItemList.Builder()
        // Step every reading first: the cockpit ring and the HUD show speed and engine speed together.
        val shownAll = tiles.map { t ->
            val raw = Units.value(t.key, s.readings[t.key])?.let { if (Units.inThousands(t.key)) it / 1000 else it }
            t.smooth.set(raw?.toFloat())
            t.smooth.step(now)
            raw to (if (raw == null) null else t.smooth.shown)
        }
        val iRpm = tiles.indexOfFirst { it.key == HEX_RPM }
        val iSpeed = tiles.indexOfFirst { it.key == HEX_SPEED }
        val rpmTile = tiles[iRpm]
        val speedTile = tiles[iSpeed]
        val rpmShown = shownAll[iRpm].second
        val speedShown = shownAll[iSpeed].second
        val top = DriveScorer.topSpeed.value?.let { Units.speed(it).toFloat() }
        val checkEngine = s.codes?.status?.lightShown == true
        val limits = AppPrefs.limits(AppPrefs.of(carContext)).mapValues { (k, v) -> FullLimits.shown(k, v) }
        carTiles.limits = limits
        val drawn = mutableListOf<android.graphics.Bitmap?>()
        val texts = mutableListOf<String>()
        tiles.forEachIndexed { i, t ->
            val (raw, shown) = shownAll[i]
            val unsupported = t.key in s.unsupported
            val over = s.isConnected && FullLimits.over(shown?.toDouble(), limits[t.key], t.decimals)
            val high = raw != null && t.warnAt != null && raw >= t.warnAt
            val sensor = CarReadings.sensor(t.key, s.relabels)
            val text = when {
                i == iRpm && !s.isConnected -> statusLine(s)
                unsupported -> "Not supported"
                over -> "Over ${t.text(limits.getValue(t.key))} ${t.unit}".trim()
                high -> "High"
                // The demo's readings are made up, and its button has no words, so say so here.
                i == iRpm && s.isDemo -> "Demo car"
                // The drive's top speed under the speed (tile text can change freely; only titles must stay fixed).
                t.key == HEX_SPEED && top != null -> "Top ${top.roundToInt()} ${t.unit}"
                // Battery: the estimated charging status under the voltage.
                t.key == ObdSession.VOLTAGE_KEY && s.isConnected && s.charging != null -> "${t.unit} · ${s.charging.short} (est.)"
                // Boost against sea level when the car doesn't give the outside air pressure.
                t.key == Boost.KEY && s.isConnected && Boost.KEY in s.standIns -> "${t.unit} (est.)"
                // Which bank or sensor it is: the title only has room for what's measured.
                sensor != null -> "$sensor · ${t.unit}"
                // Its lowest and highest since the app connected.
                else -> range(t, s) ?: t.unit
            }
            var picture: android.graphics.Bitmap? = null
            val image = if (!pictures) plainIcon else try {
                carTiles.image(
                    CarTiles.Reading(t.key, t.unit, t.decimals, t.min, t.max, t.warnAt, shown, unsupported),
                    speed = speedShown, rpm = rpmShown, rpmMax = rpmTile.max, redline = rpmTile.warnAt ?: 6500f,
                    speedMax = speedTile.max, speedUnit = speedTile.unit, top = top, checkEngine = checkEngine, slot = i,
                ).also { picture = carTiles.lastPicture }
            } catch (e: Exception) {
                // Never lose the car screen over a drawing problem: fall back to the plain tiles.
                android.util.Log.w("OBD2Car", "tile: ${e.message}")
                if (t.key == HEX_RPM) CarLivery.roundel(carContext, ((shown ?: 0f) / t.max).coerceIn(0f, 1f), shown?.let { String.format(Locale.US, "%,d", ((it / 10f).toInt() * 10)) } ?: "—")
                else CarLivery.readingTile(carContext, if (unsupported) "N/A" else shown?.let { String.format(Locale.US, "%.${t.decimals}f", it) } ?: "—", shown?.let { ((it - t.min) / (t.max - t.min)).coerceIn(0f, 1f) }, high || over)
            }
            drawn += picture
            texts += text
            items.addItem(
                GridItem.Builder()
                    .setTitle(t.title) // fixed, so every update is a free refresh
                    .setText(if (pictures) text else inWords(t, i == iRpm, raw, text, s))
                    .setImage(image, GridItem.IMAGE_TYPE_LARGE)
                    // A tap sets the reading's limit. A second quick tap doesn't open it twice: only a few new screens in a row are allowed.
                    .setOnClickListener { if (screenManager.top === this) screenManager.push(LimitScreen(carContext, t)) }
                    .build(),
            )
        }
        val template = GridTemplate.Builder()
            .setTitle("OBD2 Reader") // fixed for the same reason
            .setHeaderAction(Action.APP_ICON)
            .setActionStrip(actions(s))
            .setSingleList(items.build())
            .build()
        // The buttons follow the connection and the codes.
        texts += s.phase.name + ":" + CarButtons.codesLabel(s.codes?.status)
        return Frame(template, drawn, texts)
    }

    /** A tile's text when there's no picture to show its reading; [text] is what it says under a picture. */
    private fun inWords(t: Tile, engineSpeed: Boolean, raw: Double?, text: String, s: ObdSession.State): String {
        // "Not connected" and "Not supported" say it all.
        if (engineSpeed && !s.isConnected || t.key in s.unsupported) return text
        val number = when {
            raw == null -> "—"
            engineSpeed -> String.format(Locale.US, "%,d", (raw / 10).toInt() * 10) // in tens, as it's drawn
            else -> String.format(Locale.US, "%.${t.decimals}f", raw)
        }
        val note = if (text == "High" || text == "Demo car" || text.startsWith("Over ")) " · $text" else ""
        val sensor = CarReadings.sensor(t.key, s.relabels)?.let { " · $it" }.orEmpty()
        return "$number ${t.unit}".trim() + sensor + note
    }

    /** A small icon from the app itself, which takes next to no memory, in the car's own colour. */
    private val plainIcon by lazy {
        androidx.car.app.model.CarIcon.Builder(androidx.core.graphics.drawable.IconCompat.createWithResource(carContext, com.obdreader.app.R.drawable.ic_car_tile))
            .setTint(androidx.car.app.model.CarColor.DEFAULT).build()
    }

    private fun statusLine(s: ObdSession.State): String = when (s.phase) {
        ObdSession.Phase.CONNECTING -> "Connecting…"
        ObdSession.Phase.WAITING -> s.title // "Ignition off" or "Waiting for the car"
        ObdSession.Phase.ERROR -> s.title
        else -> if (ObdSession.lastAdapterName(carContext) != null) "Not connected" else "Pair on phone"
    }

    private fun actions(s: ObdSession.State): ActionStrip =
        CarButtons.strip(carContext, s.phase, s.codes?.status, adapterSaved = ObdSession.lastAdapterName(carContext) != null, buttons)

    private val buttons = CarButtons.Actions(
        codes = { screenManager.push(CodesScreen(carContext)) },
        connect = { connectLast() },
        demo = {
            val car = AppPrefs.savedCar(AppPrefs.of(carContext))
            ObdSession.connect(carContext, DemoTransport(com.obdreader.app.obd.VinDecoder.sampleVin(car?.make, car?.year)))
        },
        disconnect = { ObdSession.disconnect() },
    )

    private fun connectLast() {
        val t = ObdSession.lastAdapter(carContext)
        if (t == null) {
            CarToast.makeText(carContext, "Open OBD2 Reader on your phone to connect", CarToast.LENGTH_LONG).show()
        } else {
            ObdSession.connect(carContext, t)
        }
    }

    companion object {
        /** "Min 45, Max 108", or null before there's been a reading. */
        internal fun range(t: Tile, s: ObdSession.State): String? {
            if (!s.isConnected) return null
            val low = FullLimits.shown(t.key, DriveScorer.extremes.low(t.key)) ?: return null
            val high = FullLimits.shown(t.key, DriveScorer.extremes.high(t.key)) ?: return null
            return "Min ${t.text(low)}, Max ${t.text(high)}"
        }

        /** The engine speed's tile, with the chosen car's dial and redline. */
        internal fun rpmTile(context: Context): Tile = buildTiles(context, emptyList()).first { it.key == HEX_RPM }

        /** Speed and engine speed, then the four chosen readings (Diagnostics → Android Auto readings). */
        private fun buildTiles(context: Context, chosen: List<String>): List<Tile> {
            // In the chosen units (mph, °F, psi), like the phone.
            fun u(k: String, v: Double) = Units.value(k, v).toFloat()
            fun pidTile(n: Int, title: String, max: Float? = null, warn: Float? = null) = Pids.all.first { it.number == n }.let {
                val k = it.hex
                Tile(k, title, Units.unit(k, it.unit), Units.decimals(k, it.decimals), u(k, it.min), max?.let { m -> u(k, m.toDouble()) } ?: u(k, it.max), warn ?: it.warnAbove?.let { w -> u(k, w) })
            }
            fun tile(k: String): Tile = when (k) {
                ObdSession.VOLTAGE_KEY -> Tile(k, "Battery", "V", 1, 11f, 15f, null)
                Boost.KEY -> Tile(k, Boost.LABEL, Units.unit(k, "kPa"), Units.decimals(k, 0), u(k, BoostScale.now.start), u(k, BoostScale.now.end), null)
                in MakerLive.KEYS -> MakerLive.byKey(k)!!.let { Tile(k, CarReadings.title(k), Units.unit(k, it.unit), Units.decimals(k, it.decimals), u(k, it.min), u(k, it.max), null) }
                else -> pidTile(k.toInt(16), CarReadings.title(k)).let {
                    // The odometer in thousands, as in the Dashboard's readouts, so six figures fit.
                    if (!Units.inThousands(k)) it else Tile(k, it.title, "k ${it.unit}", 1, it.min / 1000, it.max / 1000, null)
                }
            }
            // The rev roundel follows the car's engine, as the phone's dial does.
            val rec = AppPrefs.savedCar(AppPrefs.of(context))?.let { com.obdreader.app.obd.VehicleCatalog.recommend(it) }
            return listOf(
                // Speed first, so engine speed sits top centre of the grid in every style.
                pidTile(Pids.SPEED, "Speed", 240f),
                pidTile(Pids.RPM, "Engine speed", max = com.obdreader.app.obd.VehicleCatalog.dialMax(rec?.redline).toFloat(), warn = (rec?.redline ?: 6500).toFloat()),
            ) + chosen.map { tile(it) }
        }

        /**
         * Debug builds: makes the tile for every reading that can be chosen, and puts each on a real
         * template, as the car would. Returns how many there are; throws if one can't be made.
         */
        internal fun checkTiles(context: Context): Int {
            val all = CarReadings.ALL.map { it.key }
            for (key in all) {
                val t = buildTiles(context, listOf(key)).last()
                check(t.key == key && t.max > t.min) { "tile $key" }
                LimitScreen.check(context, t)
                GridItem.Builder().setTitle(t.title).setText(t.unit).setImage(androidx.car.app.model.CarIcon.APP_ICON, GridItem.IMAGE_TYPE_LARGE).build()
            }
            return all.size
        }

        /** About 5 refreshes a second: smooth to the eye, and within what Android Auto shows. */
        private const val REFRESH_MS = 200L
        /** How long to leave the screen alone after running out of memory. */
        private const val MEMORY_REST_MS = 3_000L
        private val HEX_RPM = String.format(Locale.US, "%02X", Pids.RPM)
        private val HEX_SPEED = String.format(Locale.US, "%02X", Pids.SPEED)
    }
}
