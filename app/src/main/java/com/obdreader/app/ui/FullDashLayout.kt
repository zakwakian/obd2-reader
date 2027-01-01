package com.obdreader.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import com.obdreader.app.R
import com.obdreader.app.obd.FullDash
import com.obdreader.app.obd.HeadingTracker
import kotlin.math.roundToInt

/**
 * The full screen dashboard, in the style's own look: its main dial or display, the readings of the
 * chosen [kind] of layout round it, and a thin row on top with the clock and the compass.
 *
 * It only draws: MainFullScreen.kt opens it, gives it the readings and puts the controls over it.
 * The same view, made small, is the preview in the "Full screen layout" setting.
 */
class FullDashLayout(
    context: Context,
    val kind: FullDash.Layout,
    readings: List<FullReading>,
    private val scale: FullScale,
) : ViewGroup(context) {

    private val skin = FullSkin(context)
    private val alarm by lazy { FullSkin(context, alarm = true) }
    private val tiles = readings.mapIndexed { i, r -> FullTile(context, skin, r, kind, i) { alarm }.apply { id = R.id.fullTile } }
    /** The readings shown, in their places. */
    val keys: List<String> = readings.map { it.key }

    // The main dial or display: the style's own view where it has one of the right shape, else a part from FullViews.
    private var roundel: RoundelView? = null
    private var shiftLights: ShiftLightsView? = null
    private var trace: TraceView? = null
    private var gMeter: GMeterView? = null
    private var ringView: CockpitRingView? = null
    private var hud: CyberHudView? = null
    private var retro: RetroDashView? = null
    private var rally: RallyRevView? = null
    private var hairline: HairlineDialView? = null
    private var atomic: AtomicDashView? = null
    private val parts = mutableListOf<FullMainPart>()
    /** Everything that isn't a reading: dimmed while the readings are being chosen. */
    private val heroes = mutableListOf<View>()
    private val compass = CompassStripView(context).apply {
        bare = skin.fieldUnit
        isClickable = false; isFocusable = false
    }

    private var speed: Float? = null
    private var rpm: Float? = null

    /** Pixels to one drawing unit: a dp on a phone, more on a tablet's bigger screen. */
    private var u = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lampIcon by lazy { context.getDrawable(R.drawable.ic_lamp_engine)!!.mutate().apply { setTint(pillInk) } }

    /** Kept clear at each side, in pixels: a camera cutout. */
    var clearLeft = 0
        set(v) { if (field != v) { field = v; requestLayout() } }
    var clearRight = 0
        set(v) { if (field != v) { field = v; requestLayout() } }
    /** Kept clear along the bottom, in pixels, for the bar shown while choosing the readings. */
    var clearBottom = 0
        set(v) { if (field != v) { field = v; requestLayout() } }

    var showCompass = true
        set(v) { if (field != v) { field = v; compass.visibility = if (v) VISIBLE else GONE; requestLayout() } }

    /** The time, at the start of the top row. */
    var clock = ""
        set(v) { if (field != v) { field = v; requestLayout(); invalidate() } }

    /** "3 codes": shown at the end of the top row, or null for none. */
    var codes: String? = null
        set(v) { if (field != v) { field = v; requestLayout(); invalidate() } }

    /** The car's check-engine light: the livery dial's own tag. */
    var checkEngine = false
        set(v) { if (field != v) { field = v; roundel?.checkEngine = v; requestLayout(); invalidate() } }

    /** The connection was lost: everything but the top row fades back. */
    var faded = false
        set(v) { if (field != v) { field = v; applyAlpha() } }

    /** Choosing the readings: [onPick] is called with the one tapped. */
    var editing = false
        set(v) {
            field = v
            tiles.forEachIndexed { i, t ->
                t.editing = v; t.picked = false
                if (v) t.setOnClickListener { onPick?.invoke(i) } else t.setOnClickListener(null)
                t.isClickable = v; t.isFocusable = v
            }
            applyAlpha()
            sizes()
        }
    var onPick: ((Int) -> Unit)? = null

    /** Where the reading in [slot] is, in this view's pixels. */
    fun bounds(slot: Int): RectF? = tiles.getOrNull(slot)?.let { RectF(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) }

    /** Marks the reading being changed, or none. */
    fun markPicked(slot: Int?) = tiles.forEachIndexed { i, t -> t.picked = i == slot }

    private fun applyAlpha() {
        heroes.forEach { it.alpha = if (editing) 0.35f else if (faded) 0.3f else 1f }
        tiles.forEach { it.alpha = if (faded && !editing) 0.3f else 1f }
    }

    init {
        setWillNotDraw(false)
        clipChildren = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val max = scale.rpmMax; val red = scale.redline
        fun <T : View> hero(v: T): T = v.also { heroes += it; addView(it) }
        fun part(p: FullMainPart) { parts += p; hero(p) }
        when {
            kind == FullDash.Layout.TWIN -> { part(FullDial(context, skin, scale, rev = false)); part(FullDial(context, skin, scale, rev = true)) }
            kind == FullDash.Layout.SPEED -> { part(FullRevBar(context, skin, scale)); part(FullSpeedRow(context, skin, scale)) }
            else -> when (skin.layout) {
                DashLayout.LIVERY -> { roundel = hero(RoundelView(context).apply { this.max = max; warnAt = red }); part(FullSpeedPlate(context, skin, scale)) }
                DashLayout.TELEMETRY -> {
                    shiftLights = hero(ShiftLightsView(context)); part(FullTeleNumbers(context, skin, scale))
                    trace = hero(TraceView(context).apply { rpmMax = max }); gMeter = hero(GMeterView(context).apply { follow = trace })
                }
                DashLayout.COCKPIT -> ringView = hero(CockpitRingView(context).apply { rpmMax = max; warnAt = red; speedUnit = scale.speedUnit; speedMax = com.obdreader.app.obd.Units.speed(240.0).toFloat() })
                DashLayout.CYBERPUNK -> hud = hero(CyberHudView(context).apply { rpmMax = max; warnAt = red; speedUnit = scale.speedUnit })
                DashLayout.RETRO -> retro = hero(RetroDashView(context).apply { rpmMax = max; warnAt = red; speedUnit = scale.speedUnit })
                DashLayout.RALLY -> { rally = hero(RallyRevView(context).apply { this.max = max; warnAt = red }); part(FullSpeedPlate(context, skin, scale)) }
                DashLayout.HAIRLINE -> hairline = hero(HairlineDialView(context).apply { rpmMax = max; warnAt = red; speedUnit = scale.speedUnit })
                DashLayout.ATOMIC -> atomic = hero(AtomicDashView(context).apply { rpmMax = max; warnAt = red; speedUnit = scale.speedUnit })
                DashLayout.FIELD, DashLayout.FIELD2 -> part(FullFieldDisplay(context, skin, scale))
            }
        }
        tiles.forEach { addView(it) }
        addView(compass)
        editing = false
    }

    // ---------- Readings ----------

    /** Speed in the units chosen, and engine speed. */
    fun setMain(speed: Float?, rpm: Float?) {
        this.speed = speed; this.rpm = rpm
        parts.forEach { it.setMain(speed, rpm) }
        roundel?.setValue(rpm); rally?.setValue(rpm); shiftLights?.setRpm(rpm, scale.redline)
        ringView?.set(speed, rpm); hud?.set(speed, rpm); retro?.set(speed, rpm); hairline?.set(speed, rpm); atomic?.set(speed, rpm)
    }

    fun setTop(top: Float?) {
        parts.forEach { it.setTop(top) }
        ringView?.top = top; hud?.top = top; retro?.top = top; hairline?.top = top; atomic?.top = top
    }

    fun setReading(key: String, value: Double?) = tiles.forEach { if (it.reading.key == key) it.setValue(value) }
    fun setUnsupported(key: String) = tiles.forEach { if (it.reading.key == key) it.setUnsupported() }
    /** Above [limit] the reading flashes red. In the units shown; null for no limit. */
    fun setLimit(key: String, limit: Double?) = tiles.forEach { if (it.reading.key == key) it.limit = limit?.toFloat() }
    /** Starts the red again after the app was away: a fade stops while it can't be seen. */
    fun wake() = tiles.forEach { it.invalidate() }
    /** The lowest and highest the reading has been. */
    fun setRange(key: String, low: Double?, high: Double?) = tiles.forEach { if (it.reading.key == key) it.setRange(low, high) }
    /** The readings above their limits now. */
    val over: Set<String> get() = tiles.filter { it.over }.map { it.reading.key }.toSet()
    /** Whether they flash: not over made-up readings. */
    var flashes = true
        set(v) { field = v; tiles.forEach { it.flashes = v } }
    /** Another name for a reading for now, and a shorter one for tiles it doesn't fit. */
    fun setLabel(key: String, label: String?, tight: String? = null) = tiles.forEach { if (it.reading.key == key) { it.labelTight = tight; it.labelOverride = label } }
    fun setHeading(reading: HeadingTracker.Reading) = compass.set(reading)

    /** Race telemetry's 30-second trace and the Cyberpunk display's bars take the latest readings. */
    fun pushTrace(throttle: Float?) { trace?.push(rpm, speed, throttle); hud?.push(rpm) }
    fun seedTrace(rpm: List<Float?>, speed: List<Float?>, throttle: List<Float?>) {
        trace?.seed(rpm, speed, throttle)
        hud?.seed(com.obdreader.app.obd.TraceSeed.latestRun(rpm))
    }
    /** Whether this view has a trace to keep fed. */
    val hasTrace: Boolean get() = trace != null || hud != null
    fun setMotion(mode: GMeterView.Mode) { gMeter?.mode = mode }
    fun setMotion(forwardG: Double?, sideG: Double?) { gMeter?.set(forwardG, sideG) }

    // ---------- Layout ----------

    // Where things go, in drawing units; worked out in onLayout and drawn round in onDraw.
    private val content = RectF()
    private val tracePanel = RectF()
    private val discs = mutableListOf<RectF>()
    private var pill = RectF()
    private var caseLeft = CASE_SIDE
    private var caseRight = CASE_SIDE
    private val tall get() = height > width

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
    }

    private fun put(v: View, l: Float, t: Float, r: Float, b: Float) {
        val x0 = (l * u).roundToInt(); val y0 = (t * u).roundToInt(); val x1 = maxOf(x0, (r * u).roundToInt()); val y1 = maxOf(y0, (b * u).roundToInt())
        (v as? FullPart)?.u = u
        if (v === trace) trace?.fixedHeight = y1 - y0
        v.measure(MeasureSpec.makeMeasureSpec(x1 - x0, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(y1 - y0, MeasureSpec.EXACTLY))
        v.layout(x0, y0, x1, y1)
    }

    /** [v] as big as fits in the box, [ratio] times as wide as it's tall, in the middle. */
    private fun fit(v: View, l: Float, t: Float, r: Float, b: Float, ratio: Float) {
        val h = minOf(b - t, (r - l) / ratio); val w = h * ratio
        val cx = (l + r) / 2f; val cy = (t + b) / 2f
        put(v, cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (width == 0 || height == 0) return
        val density = resources.displayMetrics.density
        val wide = maxOf(width, height) / density; val low = minOf(width, height) / density
        // Sizes are for a phone on its side; a tablet's bigger screen draws everything bigger to match.
        u = density * minOf(wide / 844f, low / 390f).coerceIn(1f, 2.2f)
        val w = width / u; val h = height / u
        discs.clear(); tracePanel.setEmpty()
        val field = skin.fieldUnit
        val side = if (tall) 16f else 40f
        if (field) {
            caseLeft = maxOf(if (tall) 26f else CASE_SIDE, clearLeft / u); caseRight = maxOf(if (tall) 26f else CASE_SIDE, clearRight / u)
            content.set(caseLeft + 14f, 20f, w - caseRight - 14f, h - 22f)
        } else content.set(maxOf(side, clearLeft / u + 8f), 10f, w - maxOf(side, clearRight / u + 8f), h - 12f)
        if (clearBottom > 0) content.bottom = minOf(content.bottom, h - clearBottom / u - 10f)

        // The top row: the clock, the compass, and the trouble codes when there are any.
        val left = content.left; val right = content.right
        var x = left + (if (clock.isEmpty()) 0f else skin.width(clock, clockSize, clockFace) + 14f)
        val pillW = codes?.takeIf { showPill() }?.let { skin.width(it, 12f, skin.ui600) + 36f } ?: 0f
        pill.set(right - pillW, content.top, right, content.top + 22f)
        val end = if (pillW > 0f) pill.left - 14f else right
        if (showCompass) put(compass, x, content.top, maxOf(x, end), content.top + 22f)

        val top = content.top + 22f + if (field) 8f else 10f
        val bottom = content.bottom
        if (tall) layoutTall(left, top, right, bottom) else layoutWide(left, top, right, bottom)
        sizes()
        invalidate()
    }

    /** What the tiles have in common, so they look alike. */
    private fun sizes() {
        if (tiles.any { it.width == 0 }) return
        // Where the lowest and highest go: under the reading, if any tile is too narrow for them beside it.
        tiles.forEach { it.statsUnder = false; it.nameSize = 12f }
        placeUnits()
        val narrow = tiles.any { it.narrow(it.width / u, it.height / u) }
        tiles.forEach { it.statsUnder = narrow }
        // One size of lettering for all the names, the size the longest needs.
        val size = tiles.minOfOrNull { it.nameFit(it.width / u, it.height / u) } ?: 12f
        tiles.forEach { it.nameSize = size }
        placeUnits()
        // And one size for the numbers. One that needs to be very small doesn't hold the others back.
        val fits = tiles.mapNotNull { it.numberFit(it.width / u, it.height / u) }
        val most = fits.filter { (fit, least) -> fit >= least }.minOfOrNull { it.first } ?: 99f
        tiles.forEach { it.numberMost = most }
    }

    /** The units all in the same place: under the numbers if any number needs their room. */
    private fun placeUnits() {
        val crowded = tiles.any { it.crowded(it.width / u, it.height / u) }
        tiles.forEach { it.unitLow = crowded }
    }

    /** Between columns of readings: more where the style draws no panels, so a red one keeps clear of the next. */
    private val apart get() = if (skin.fieldUnit) 26f else if (skin.layout == DashLayout.HAIRLINE) 22f else GAP

    private fun layoutWide(l: Float, t: Float, r: Float, b: Float) {
        val w = r - l
        when (kind) {
            FullDash.Layout.DIAL -> {
                val mid = when (skin.layout) { DashLayout.TELEMETRY, DashLayout.RALLY -> 2f; DashLayout.CYBERPUNK, DashLayout.RETRO -> 2.35f; else -> 1.75f }
                val gap = 16f; val side = (w - 2 * gap) / (2f + mid)
                grid(tiles.take(3), l, t, l + side, b, 1)
                hero(l + side + gap, t, r - side - gap, b)
                grid(tiles.drop(3), r - side, t, r, b, 1)
            }
            FullDash.Layout.WALL -> {
                val gap = 18f; val hero = (w - gap) / 2.08f
                hero(l, t, l + hero, b)
                grid(tiles, l + hero + gap, t, r, b, 2, apart)
            }
            FullDash.Layout.SPEED -> {
                val row = (b - t - 16f) / 3.54f
                put(parts[0], l, t, r, t + row * 0.82f)
                put(parts[1], l, t + row * 0.82f + 8f, r, b - row - 8f)
                grid(tiles, l, b - row, r, b, tiles.size, apart)
            }
            FullDash.Layout.ROUND -> {
                val gap = 14f; val side = (w - 2 * gap) / 3.9f
                grid(tiles.take(2), l, t, l + side, b, 1)
                hero(l + side + gap, t, r - side - gap, b)
                grid(tiles.drop(2), r - side, t, r, b, 1)
            }
            FullDash.Layout.TWIN -> {
                val gap = 12f
                val (least, share) = when { skin.atomic -> 148f to 0.58f; skin.fieldUnit -> 136f to 0.55f; else -> 128f to 0.5f }
                val mid = maxOf(least, (w - 2 * gap) * share / (2f + share)); val dial = (w - 2 * gap - mid) / 2f
                dial(parts[0], l, t, l + dial, b); dial(parts[1], r - dial, t, r, b)
                grid(tiles, l + dial + gap, t, r - dial - gap, b, 1)
            }
        }
    }

    /** Upright, or a narrow window beside another app: the dial on top and the readings in two columns under it. */
    private fun layoutTall(l: Float, t: Float, r: Float, b: Float) {
        val h = b - t
        when (kind) {
            FullDash.Layout.SPEED -> {
                put(parts[0], l, t, r, t + h * 0.14f)
                put(parts[1], l, t + h * 0.17f, r, t + h * 0.4f)
                grid(tiles, l, t + h * 0.43f, r, b, 2, apart)
            }
            FullDash.Layout.TWIN -> {
                val dial = minOf((r - l - 12f) / 2f, h * 0.5f)
                dial(parts[0], l, t, l + dial, t + dial); dial(parts[1], r - dial, t, r, t + dial)
                grid(tiles, l, t + dial + 12f, r, b, 2, apart)
            }
            else -> {
                hero(l, t, r, t + h * 0.46f)
                grid(tiles, l, t + h * 0.46f + 12f, r, b, 2, apart)
            }
        }
    }

    private fun dial(v: View, l: Float, t: Float, r: Float, b: Float) {
        fit(v, l, t, r, b, 1f)
        disc(v, 1f)
    }

    /** A disc of the page's own colour behind a livery's round dial, clear of the stripes. */
    private fun disc(v: View, times: Float) {
        val cx = (v.left + v.right) / 2f / u; val cy = (v.top + v.bottom) / 2f / u; val r = v.width / 2f / u * times
        discs += RectF(cx - r, cy - r, cx + r, cy + r)
    }

    private fun grid(list: List<FullTile>, l: Float, t: Float, r: Float, b: Float, columns: Int, columnGap: Float = GAP) {
        val rows = (list.size + columns - 1) / columns
        val w = (r - l - columnGap * (columns - 1)) / columns
        // In a low window the rows stand closer together.
        val rowGap = if ((b - t - GAP * (rows - 1)) / rows < 62f) 6f else GAP
        // Upright there's more height than a reading needs.
        val h = ((b - t - rowGap * (rows - 1)) / rows).let { if (tall && kind != FullDash.Layout.ROUND) minOf(it, 120f) else it }
        list.forEachIndexed { i, v ->
            val x = l + (i % columns) * (w + columnGap); val y = t + (i / columns) * (h + rowGap)
            put(v, x, y, x + w, y + h)
        }
    }

    /** The style's main dial or display in the box. */
    private fun hero(l: Float, t: Float, r: Float, b: Float) {
        roundel?.let { dial ->
            val plate = (b - t) * 0.22f
            fit(dial, l, t, r, b - plate - 8f, 1f); disc(dial, 1.1f)
            val half = minOf((r - l) / 2f, 170f); val cx = (l + r) / 2f
            put(parts[0], cx - half, b - plate, cx + half, b)
        }
        rally?.let { board ->
            val h = (b - t - 10f) * 0.59f
            fit(board, l, t, r, t + h, 340f / 150f)
            put(parts[0], board.left / u, t + h + 10f, board.right / u, b)
        }
        ringView?.let { fit(it, l, t, r, b, 260f / 230f) }
        hud?.let { fit(it, l, t, r, b, 360f / 250f) }
        retro?.let { fit(it, l, t, r, b, 360f / 222f) }
        hairline?.let { fit(it, l, t, r, b, 320f / 290f) }
        atomic?.let { fit(it, l, t, r, b, 358f / 334f) }
        if (skin.fieldUnit) fit(parts[0], l, t, r, b, 1f)
        val lights = shiftLights ?: return
        // Race telemetry: shift lights, the two big numbers, then the trace with the g-meter beside it.
        put(lights, l, t, r, t + 22f)
        val numbers = minOf((b - t) * 0.36f, 112f)
        put(parts[0], l, t + 28f, r, t + 28f + numbers)
        tracePanel.set(l, t + 28f + numbers + 10f, r, b)
        val pad = 10f; val foot = 20f
        val box = RectF(tracePanel).apply { inset(pad, pad) }
        val circle = minOf(box.height() - foot, box.width() * 0.3f)
        put(trace!!, box.left, box.top, box.right - circle - 12f, box.bottom - foot)
        put(gMeter!!, box.right - circle, box.top, box.right, box.bottom + 4f)
    }

    // ---------- Drawing ----------

    private val clockFace get() = if (skin.atomic || skin.fieldUnit) skin.numbers else context.titleTypeface()
    private val clockSize get() = if (skin.atomic || skin.fieldUnit) 17f else if (skin.layout == DashLayout.LIVERY || skin.layout == DashLayout.RALLY) 14f else 15f
    /** The livery dial wears its own Check engine tag, so beside that dial the pill is only for codes without the light. */
    private fun showPill() = codes != null && (roundel == null || !checkEngine)
    private val pillFill = context.themeColor(R.attr.obdWarn)
    private val pillInk = listOf(PILL_INK, PILL_LIGHT).maxByOrNull { androidx.core.graphics.ColorUtils.calculateContrast(it, pillFill) }!!

    override fun onDraw(canvas: Canvas) {
        val w = width / u; val h = height / u
        canvas.save(); canvas.scale(u, u)
        backdrop(canvas, w, h)
        if (skin.layout == DashLayout.LIVERY && kind != FullDash.Layout.SPEED) stripes(canvas, w, h)
        if (!tracePanel.isEmpty) {
            fill.color = skin.panel; canvas.drawRoundRect(tracePanel, 2f, 2f, fill)
            skin.stroke.apply { shader = null; color = skin.outline; strokeWidth = 1f }; canvas.drawRoundRect(tracePanel, 2f, 2f, skin.stroke)
            legend(canvas)
        }
        val base = content.top + 11f + clockSize * 0.35f
        val ink = if (skin.atomic) FullSkin.NIXIE else if (skin.fieldUnit) skin.ink else skin.fg
        if (clock.isNotEmpty()) skin.text(canvas, clock, content.left, base, clockSize, ink, clockFace)
        val label = codes
        if (label != null && showPill()) {
            fill.color = pillFill; canvas.drawRoundRect(pill, 11f, 11f, fill)
            val x = pill.left + 7f
            lampIcon.setBounds(x.roundToInt(), (pill.top + 2f).roundToInt(), (x + 18f).roundToInt(), (pill.top + 20f).roundToInt()); lampIcon.draw(canvas)
            skin.text(canvas, label, x + 21f, pill.centerY() + 4.3f, 12f, pillInk, skin.ui600)
        }
        canvas.restore()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!skin.fieldUnit) return
        canvas.save(); canvas.scale(u, u)
        skin.glass(canvas, width / u, height / u, caseLeft, caseRight, CASE_EDGE)
        canvas.restore()
    }

    private fun backdrop(canvas: Canvas, w: Float, h: Float) {
        if (skin.fieldUnit) { skin.casing(canvas, w, h, caseLeft, caseRight, CASE_EDGE); return }
        fill.shader = null; fill.color = skin.bg
        canvas.drawRect(0f, 0f, w, h, fill)
        // The same haze as behind the style's normal Dashboard.
        val (cy, r) = when (skin.layout) {
            DashLayout.COCKPIT -> h * 0.4f to w * 0.62f
            DashLayout.CYBERPUNK -> 0f to w * 0.5f
            DashLayout.ATOMIC -> h * 0.25f to w * 0.62f
            else -> return
        }
        fill.color = Color.BLACK
        fill.shader = RadialGradient(w / 2f, cy, r, intArrayOf(context.themeColor(R.attr.obdHazeCentre), context.themeColor(R.attr.obdHazeMiddle), skin.bg), null, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, fill)
        fill.shader = null
    }

    /** The livery's stripes raked across the screen, behind the dial. */
    private fun stripes(canvas: Canvas, w: Float, h: Float) {
        canvas.save()
        canvas.rotate(if (tall) -7f else -9f, w / 2f, h * 0.53f)
        val l = -w * 0.2f; val r = w * 1.2f
        var y = h * 0.47f
        if (context.themeBool(R.attr.obdKerb)) {
            var x = l; var i = 0
            while (x < r) { fill.color = if (i++ % 2 == 0) skin.s1 else skin.s2; canvas.drawRect(x, y, x + 24f, y + 24f, fill); x += 24f }
        } else { fill.color = skin.s1; canvas.drawRect(l, y, r, y + 24f, fill) }
        y += 29f; fill.color = skin.s2; canvas.drawRect(l, y, r, y + 9f, fill)
        y += 14f; fill.color = skin.s1; canvas.drawRect(l, y, r, y + 5f, fill)
        canvas.restore()
        fill.color = skin.bg
        discs.forEach { canvas.drawOval(it, fill) }
    }

    /** What the trace's three lines are, under it. */
    private fun legend(canvas: Canvas) {
        var x = tracePanel.left + 10f; val y = tracePanel.bottom - 11f
        for ((name, colour) in listOf("rpm" to Channels.RPM, scale.speedUnit to Channels.SPEED, "throttle body" to Channels.THROTTLE)) {
            fill.color = colour; canvas.drawRect(x, y - 8f, x + 8f, y, fill)
            skin.text(canvas, name, x + 12f, y, 12f, skin.muted)
            x += 12f + skin.width(name, 12f, skin.ui500) + 10f
        }
        val last = "Last 30 s"
        if (x + skin.width(last, 12f, skin.ui500) < (gMeter?.left ?: Int.MAX_VALUE) / u - 8f) skin.text(canvas, last, x, y, 12f, skin.muted)
    }

    private companion object {
        const val GAP = 10f
        /** The Field units' casing: how wide it is at the sides, and at the top and bottom. */
        const val CASE_SIDE = 36f
        const val CASE_EDGE = 11f
        val PILL_INK = 0xFF1A1100.toInt()
        val PILL_LIGHT = 0xFFFFF6E0.toInt()
    }
}
