package com.obdreader.app.car

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import android.view.View
import androidx.car.app.CarContext
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat
import com.obdreader.app.R
import com.obdreader.app.session.AppPrefs
import com.obdreader.app.ui.AppThemes
import com.obdreader.app.ui.CockpitRingView
import com.obdreader.app.ui.CyberChipView
import com.obdreader.app.ui.CyberHudView
import com.obdreader.app.ui.DashLayout
import com.obdreader.app.ui.DecalView
import com.obdreader.app.ui.LimitMain
import com.obdreader.app.ui.LimitReadout
import com.obdreader.app.ui.PlateView
import com.obdreader.app.ui.RoundelView
import com.obdreader.app.ui.ShiftLightsView
import com.obdreader.app.ui.TowerRowView
import com.obdreader.app.ui.dashLayout
import com.obdreader.app.ui.themeColor
import com.obdreader.app.ui.themeInt
import kotlin.math.roundToInt

/**
 * The Android Auto tiles, drawn with the phone's own dashboard pieces in the style you've chosen,
 * so the car screen looks like the app's layout:
 * - Liveries: the race-number roundel for engine speed and angled decals with the leading stripe.
 * - Race telemetry: the shift lights across the top row, and data-logger rows with a 30-second trace.
 * - Digital cockpit: the glowing speed ring, and soft glass rows.
 * - Cyberpunk: the neon heads-up display for speed, and glowing chips.
 * - Retro digital: the 80s digital dash for speed, and glowing segment readouts.
 * - Rally stage: the black rev board, and framed or orange blocks.
 * - Hairline: the watch-face dial for speed, and quiet list rows.
 *
 * Android Auto keeps its own background, fonts and grid (a safety rule for every app), so each tile
 * is a picture of the phone's piece. The tile's name stays in Android Auto's own text under it.
 * A light style (Pit lane) is drawn in its dark sibling while the car's screen is in night mode.
 */
class CarTiles(private val car: Context, private val isNight: () -> Boolean) {

    constructor(car: CarContext) : this(car, { car.isDarkMode })

    /** A style to draw in instead of the chosen one (for the install test's pictures of every style). */
    var themeOverride: String? = null

    /** One reading, as handed to [image]: already in the chosen units. */
    class Reading(
        val key: String, val unit: String, val decimals: Int, val min: Float, val max: Float, val warnAt: Float?,
        val value: Float?, val unsupported: Boolean,
    )

    /** The limits, in the units shown, by reading: over its limit a tile is red, and stays red (nothing may flash on the car's screen). */
    var limits: Map<String, Double> = emptyMap()

    private fun mark(v: View, key: String) {
        (v as? LimitReadout)?.marks?.let { it.steady = true; it.limit = limits[key] }
        (v as? LimitMain)?.let { m ->
            m.speedMarks?.let { it.steady = true; it.limit = limits[HEX_SPEED] }
            m.rpmMarks?.let { it.steady = true; it.limit = limits[HEX_RPM] }
        }
    }

    private var themeId: String? = null
    private var night: Boolean? = null
    private lateinit var ctx: Context
    private val views = mutableMapOf<String, View>()

    /** The themed context for the chosen style; rebuilt (with fresh views) when the style or day/night changes. */
    private fun context(): Context {
        val dark = isNight()
        // With day and night switching on, the car's own day/night signal picks the day or night style.
        val id = themeOverride?.let { AppThemes.byId(it).id } ?: com.obdreader.app.ui.StyleClock.carStyleId(car, dark)
        if (id != themeId || dark != night || !::ctx.isInitialized) {
            themeId = id; night = dark
            var theme = AppThemes.byId(id)
            val probe = ContextThemeWrapper(car, theme.style)
            // A light look on a dark car screen: the same layout's night look (Pit lane: Kerb, its red).
            if (probe.themeInt(R.attr.obdIsLight, 0) != 0 && dark) theme = if (theme.layout == "livery") AppThemes.byId("kerb") else AppThemes.look(theme, light = false)
            ctx = ContextThemeWrapper(car, theme.style)
            views.clear()
        }
        return ctx
    }

    val layout: DashLayout get() = context().dashLayout()

    /** Forget the drawn tiles (the readings on the car's screen changed). */
    fun reset() = views.clear()

    private fun dp(v: Float) = v * context().resources.displayMetrics.density

    /** The picture for one tile. [speed] and [rpm] feed the combined pieces (the cockpit ring and the HUD). */
    /** [slot]: the tile's place in the grid, left to right then top to bottom (the top row carries Race telemetry's shift lights). */
    fun image(r: Reading, speed: Float?, rpm: Float?, rpmMax: Float, redline: Float, speedMax: Float, speedUnit: String, top: Float?, checkEngine: Boolean, slot: Int = -1): CarIcon {
        lastPicture = null
        val c = context()
        val isRpm = r.key == HEX_RPM
        val isSpeed = r.key == HEX_SPEED
        return when (c.dashLayout()) {
            DashLayout.LIVERY -> when {
                isRpm -> {
                    val v = views.getOrPut(r.key) { RoundelView(c) } as RoundelView
                    v.max = rpmMax; v.warnAt = redline; v.checkEngine = checkEngine
                    v.setValue(r.value)
                    draw(v, dp(200f), ground = true)
                }
                else -> {
                    val v = views.getOrPut(r.key) {
                        DecalView(c, "", r.unit, r.min.toDouble(), r.max.toDouble(), r.warnAt?.toDouble(), r.decimals, wide = isSpeed)
                    } as DecalView
                    if (isSpeed) v.top = top?.toDouble()
                    if (r.unsupported) v.setUnsupported() else v.setValue(r.value?.toDouble())
                    draw(v, dp(if (isSpeed) 190f else 170f))
                }
            }
            DashLayout.TELEMETRY -> {
                val row = tower(c, r)
                // Android Auto has no full-width strip, so the 15 shift lights run across the three tiles of
                // the top row, five on each: green on the left, amber in the middle, red on the right.
                if (slot in 0..2) withLights(row, rpm, redline, slot, dp(190f))
                else if (slot < 0 && isRpm) withLights(row, rpm, redline, 1, dp(190f))
                else draw(row, dp(190f))
            }
            DashLayout.COCKPIT -> if (isSpeed) {
                val v = views.getOrPut(r.key) { CockpitRingView(c) } as CockpitRingView
                v.rpmMax = rpmMax; v.warnAt = redline; v.speedMax = speedMax; v.speedUnit = speedUnit; v.top = top
                v.set(speed, rpm)
                draw(v, dp(220f), ground = true)
            } else draw(tower(c, r), dp(190f), ground = true, space = 0f) // its glass is see-through
            DashLayout.CYBERPUNK -> if (isSpeed) {
                val v = views.getOrPut(r.key) { CyberHudView(c) } as CyberHudView
                v.rpmMax = rpmMax; v.warnAt = redline; v.speedUnit = speedUnit; v.top = top
                v.set(speed, rpm); v.push(rpm)
                draw(v, dp(260f), ground = true)
            } else {
                val v = views.getOrPut(r.key) { CyberChipView(c, "", r.unit, r.decimals, r.min, r.max, r.warnAt) } as CyberChipView
                v.labelOverride = ""
                if (r.unsupported) v.setUnsupported() else v.setValue(r.value?.toDouble())
                draw(v, dp(170f))
            }
            DashLayout.RETRO -> if (isSpeed) {
                val v = views.getOrPut(r.key) { com.obdreader.app.ui.RetroDashView(c) } as com.obdreader.app.ui.RetroDashView
                v.rpmMax = rpmMax; v.warnAt = redline; v.speedUnit = speedUnit; v.top = top
                v.set(speed, rpm)
                draw(v, dp(260f))
            } else {
                val v = views.getOrPut(r.key) { com.obdreader.app.ui.RetroChipView(c, "", r.unit, r.decimals, r.min, r.max, r.warnAt) } as com.obdreader.app.ui.RetroChipView
                v.labelOverride = ""
                if (r.unsupported) v.setUnsupported() else v.setValue(r.value?.toDouble())
                draw(v, dp(170f))
            }
            DashLayout.RALLY -> if (isRpm) {
                val v = views.getOrPut(r.key) { com.obdreader.app.ui.RallyRevView(c) } as com.obdreader.app.ui.RallyRevView
                v.max = rpmMax; v.warnAt = redline
                v.setValue(r.value)
                draw(v, dp(240f))
            } else {
                val v = views.getOrPut(r.key) {
                    com.obdreader.app.ui.RallyBlockView(c, "", r.unit, r.decimals, r.warnAt?.toDouble(),
                        if (slot == 2) com.obdreader.app.ui.RallyBlockView.Style.ORANGE else com.obdreader.app.ui.RallyBlockView.Style.OUTLINE)
                } as com.obdreader.app.ui.RallyBlockView
                if (isSpeed) v.note = top?.let { "Top ${it.roundToInt()}" }
                if (r.unsupported) v.setUnsupported() else v.setValue(r.value?.toDouble())
                draw(v, dp(170f))
            }
            DashLayout.HAIRLINE -> if (isSpeed) {
                val v = views.getOrPut(r.key) { com.obdreader.app.ui.HairlineDialView(c) } as com.obdreader.app.ui.HairlineDialView
                v.rpmMax = rpmMax; v.warnAt = redline; v.speedUnit = speedUnit; v.top = top
                v.set(speed, rpm)
                draw(v, dp(220f), ground = true)
            } else draw(tower(c, r), dp(190f), ground = true)
            DashLayout.ATOMIC -> if (isSpeed) {
                val v = views.getOrPut(r.key) { com.obdreader.app.ui.AtomicDashView(c) } as com.obdreader.app.ui.AtomicDashView
                v.rpmMax = rpmMax; v.warnAt = redline; v.speedUnit = speedUnit; v.top = top
                v.set(speed, rpm)
                draw(v, dp(240f))
            } else {
                val v = views.getOrPut(r.key) { com.obdreader.app.ui.AtomicMeterView(c, "", r.unit, r.decimals, r.min, r.max, r.warnAt) } as com.obdreader.app.ui.AtomicMeterView
                v.labelOverride = ""
                if (r.unsupported) v.setUnsupported() else v.setValue(r.value?.toDouble())
                draw(v, dp(150f))
            }
            DashLayout.FIELD, DashLayout.FIELD2 -> if (isSpeed) {
                val v = views.getOrPut(r.key) { com.obdreader.app.ui.FieldScreenView(c, mk2 = c.dashLayout() == DashLayout.FIELD2) } as com.obdreader.app.ui.FieldScreenView
                v.rpmMax = rpmMax; v.warnAt = redline; v.speedUnit = speedUnit; v.top = top
                v.set(speed, rpm)
                draw(v, dp(240f))
            } else draw(tower(c, r), dp(190f))
        }
    }

    /** A trouble code on the phone's plate for the chosen style. */
    fun plate(code: String, stored: Boolean): CarIcon {
        val v = PlateView(context(), code, stored)
        return draw(v, dp(150f))
    }

    private fun tower(c: Context, r: Reading): TowerRowView {
        val v = views.getOrPut(r.key) {
            TowerRowView(c, "", r.unit, r.min.toDouble(), r.max.toDouble(), r.warnAt?.toDouble(), r.decimals, traceColour(c, r.key))
        } as TowerRowView
        if (r.unsupported) v.setUnsupported() else v.setValue(r.value?.toDouble())
        return v
    }

    /** The colour of a reading's trace and side bar: dark enough to see on a light style's panels, as on the phone. */
    private fun traceColour(c: Context, key: String): Int {
        if (c.themeInt(R.attr.obdIsLight, 0) == 0) return com.obdreader.app.ui.Channels.forKey(key, c.getColor(android.R.color.white))
        val panels = intArrayOf(c.themeColor(R.attr.obdBg), c.themeColor(R.attr.obdSurface), c.themeColor(R.attr.obdSurfaceHigh))
        return com.obdreader.app.obd.Contrast.darkenTo(com.obdreader.app.ui.Channels.forKey(key, c.themeColor(R.attr.obdTextPrimary)), panels)
    }

    private fun measure(v: View, width: Float) {
        val w = width.toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight.coerceAtLeast(1))
    }

    /**
     * The picture behind the last icon [image] or [plate] made, so the car screen can tell whether
     * anything on it changed since it was last sent (and not send it again if not).
     */
    var lastPicture: Bitmap? = null
        private set

    /**
     * [v] as a picture. [ground]: a piece with nothing solid drawn behind it. In a light style its dark lettering
     * would then sit straight on the car's own background, which may be dark in the day too, so it gets the
     * style's background behind it, with a little [space] round it (none for a piece with a panel of its own).
     */
    private fun draw(v: View, width: Float, ground: Boolean = false, space: Float = dp(10f)): CarIcon {
        val backed = ground && context().themeInt(R.attr.obdIsLight, 0) != 0
        val pad = if (backed) space else 0f
        measure(v, width - 2 * pad)
        val bmp = Bitmap.createBitmap((v.width + 2 * pad).toInt().coerceAtLeast(1), (v.height + 2 * pad).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        views.entries.firstOrNull { it.value === v }?.let { mark(v, it.key) }
        if (backed) {
            // Over its limit the whole card is red, not only the row on it.
            val over = (v as? LimitReadout)?.marks?.over == true
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = if (over) com.obdreader.app.ui.LimitMarks.RED else context().themeColor(R.attr.obdBg) }
            canvas.drawRoundRect(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat(), dp(16f), dp(16f), paint)
            canvas.translate(pad, pad)
        }
        v.draw(canvas)
        lastPicture = bmp
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    /** [row] under its third ([part] 0, 1 or 2) of the full row of shift lights, cut from one strip so the lights line up. */
    private fun withLights(row: View, rpm: Float?, redline: Float, part: Int, width: Float): CarIcon {
        val lights = views.getOrPut("lights") { ShiftLightsView(context()) } as ShiftLightsView
        lights.setRpm(rpm, redline)
        val full = width * 3
        measure(lights, full)
        val strip = Bitmap.createBitmap(lights.width.coerceAtLeast(1), lights.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        lights.draw(Canvas(strip))
        val gap = dp(4f)
        val w = (full - gap * 14) / 15
        val x0 = part * 5 * (w + gap)
        val src = android.graphics.Rect(x0.toInt(), 0, (x0 + 5 * w + 4 * gap).toInt().coerceAtMost(strip.width), strip.height)
        val lh = strip.height * width / src.width()
        measure(row, width)
        views.entries.firstOrNull { it.value === row }?.let { mark(row, it.key) }
        val space = dp(6f)
        val bmp = Bitmap.createBitmap(width.toInt(), (lh + space + row.height).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawBitmap(strip, src, android.graphics.RectF(0f, 0f, width, lh), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        canvas.translate(0f, lh + space)
        row.draw(canvas)
        lastPicture = bmp
        return CarIcon.Builder(IconCompat.createWithBitmap(bmp)).build()
    }

    companion object {
        /**
         * Debug builds only: draws a set of tiles (as the car would show them mid-drive) for every style
         * into files/car-tiles, so the install test can check what the Android Auto screen looks like.
         * It waits between frames and writes files, so it runs off the main thread. The tile views it
         * draws are made here and never attached to a window, so no UI thread is involved; lint's thread
         * check can't tell that apart from views on screen.
         */
        @androidx.annotation.WorkerThread
        @android.annotation.SuppressLint("ThreadConstraint")
        fun renderSamples(context: Context): List<java.io.File> {
            val dir = java.io.File(context.filesDir, "car-tiles").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
            val out = mutableListOf<java.io.File>()
            for (theme in AppThemes.ALL) for (night in listOf(true, false)) {
                if (!night && !theme.light) continue
                // Coolant over its limit, and speed, fuel and the gearbox under theirs.
                val tiles = CarTiles(context) { night }.apply {
                    themeOverride = theme.id
                    limits = mapOf("05" to 60.0, HEX_SPEED to 110.0, "2F" to 90.0, com.obdreader.app.obd.MakerLive.TRANS_TEMP to 120.0)
                }
                val readings = listOf(
                    Reading(HEX_SPEED, "km/h", 0, 0f, 240f, null, 87f, false),
                    Reading(HEX_RPM, "rpm", 0, 0f, 7000f, 6500f, 3240f, false),
                    Reading("05", "°C", 0, -40f, 130f, 110f, 91f, false),
                    Reading("11", "%", 0, 0f, 100f, null, 22f, false),
                    Reading("2F", "%", 0, 0f, 100f, null, 64f, false),
                    Reading("VOLT", "V", 1, 11f, 15f, null, 14.1f, false),
                    // A maker reading, and the widest and longest of the extra ones, as DashboardScreen makes them.
                    Reading(com.obdreader.app.obd.MakerLive.TRANS_TEMP, "°C", 0, 0f, 140f, null, 82f, false),
                    Reading("23", "kPa", 0, 0f, 200_000f, null, 145_000f, false),
                    Reading("A6", "k km", 1, 0f, 500f, null, 184.5f, false),
                    Reading("A2", "mg/stroke", 1, 0f, 100f, null, 21.4f, false),
                    Reading("15", "V", 2, 0f, 1f, null, 0.72f, false),
                    Reading(com.obdreader.app.obd.MakerLive.TRANS_TEMP + "?", "°C", 0, 0f, 140f, null, null, true),
                )
                // Push a few seconds of readings so the traces have something to show.
                var icons = emptyList<CarIcon>()
                repeat(12) { step ->
                    icons = readings.mapIndexed { slot, r ->
                        val v = r.value?.let { it * (0.85f + 0.15f * kotlin.math.sin(step / 2f)) }
                        tiles.image(Reading(r.key, r.unit, r.decimals, r.min, r.max, r.warnAt, v, r.unsupported), 87f, 3240f, 7000f, 6500f, 240f, "km/h", 112f, true, slot)
                    }
                    Thread.sleep(330)
                }
                // One sheet per style, laid out like the car's grid, three across: the first two rows are a screen as it
                // starts out, the rest are other readings that can be chosen.
                val bmps = icons.mapNotNull { (it.icon?.let { ic -> drawableBitmap(context, ic) }) }
                if (bmps.isEmpty()) continue
                val cell = 420; val gap = 24
                val sheet = Bitmap.createBitmap(cell * 3 + gap * 4, (cell * 2 / 3 + gap + 40) * ((bmps.size + 2) / 3) + gap, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(sheet)
                canvas.drawColor(if (night) 0xFF000000.toInt() else 0xFF202124.toInt())
                bmps.forEachIndexed { i, b ->
                    val col = i % 3; val row = i / 3
                    val boxW = cell.toFloat(); val boxH = cell * 2 / 3f
                    val scale = minOf(boxW / b.width, boxH / b.height)
                    val w = b.width * scale; val h = b.height * scale
                    val x = gap + col * (cell + gap) + (boxW - w) / 2; val y = gap + row * (boxH + gap + 40) + (boxH - h) / 2
                    canvas.drawBitmap(b, null, android.graphics.RectF(x, y, x + w, y + h), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                }
                val f = java.io.File(dir, "${theme.id}${if (night) "" else "-day"}.png")
                f.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
                out += f
            }
            return out
        }

        private fun drawableBitmap(context: Context, icon: IconCompat): Bitmap? {
            val d = icon.loadDrawable(context) ?: return null
            if (d is android.graphics.drawable.BitmapDrawable) return d.bitmap
            val b = Bitmap.createBitmap(d.intrinsicWidth.coerceAtLeast(1), d.intrinsicHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, b.width, b.height); d.draw(Canvas(b)); return b
        }

        private val HEX_RPM = String.format(java.util.Locale.US, "%02X", com.obdreader.app.obd.Pids.RPM)
        private val HEX_SPEED = String.format(java.util.Locale.US, "%02X", com.obdreader.app.obd.Pids.SPEED)
    }
}
