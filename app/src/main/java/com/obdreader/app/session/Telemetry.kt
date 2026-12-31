package com.obdreader.app.session

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.obdreader.app.obd.DtcLibrary
import com.obdreader.app.obd.Pids
import com.obdreader.app.obd.VinDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The last minute of every reading, kept for the Graphs tab so its history survives switching tabs. */
object LiveHistory {
    const val WINDOW_MS = 60_000L

    class Series {
        val times = ArrayDeque<Long>()
        val values = ArrayDeque<Double>()
    }

    private val series = mutableMapOf<String, Series>()
    private var started = false

    @Synchronized
    fun series(key: String): Series = series.getOrPut(key) { Series() }

    /** Starts collecting readings from [ObdSession]; safe to call more than once. */
    fun start() {
        if (started) return
        started = true
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            ObdSession.samples.collect { s ->
                synchronized(this@LiveHistory) {
                    val ser = series(s.key)
                    ser.times.addLast(s.timeMs)
                    ser.values.addLast(s.value)
                    while (ser.times.isNotEmpty() && s.timeMs - ser.times.first() > WINDOW_MS) {
                        ser.times.removeFirst(); ser.values.removeFirst()
                    }
                }
            }
        }
    }

    @Synchronized
    fun clear() = series.clear()
}

/**
 * Records a drive to a CSV file: one row every 200 ms with the latest value of every reading,
 * ready for Excel, Google Sheets or a data-logging tool.
 */
object LogRecorder {

    /** [withLocation]: the route is being saved into this drive's file too. */
    data class Recording(val file: File, val startedMs: Long, val rows: Int, val withLocation: Boolean = false)

    private const val ROW_MS = 200L

    private val _active = MutableStateFlow<Recording?>(null)
    val active: StateFlow<Recording?> = _active.asStateFlow()

    private var job: Job? = null
    private val columns: List<Pair<String, String>> =
        Pids.dashboard.map { it.hex to "${it.label} (${it.unit})" } + (com.obdreader.app.obd.Boost.KEY to "Boost (kPa)") + (ObdSession.VOLTAGE_KEY to "Battery (V)") +
            // G-force from the phone's motion sensor (blank until it has learned the mount, or with no sensor).
            (com.obdreader.app.obd.GForce.FORWARD_KEY to "Forward g (g)") + (com.obdreader.app.obd.GForce.SIDE_KEY to "Sideways g (g)")

    fun folder(context: Context): File = File(context.filesDir, "logs").apply { mkdirs() }

    /** Saved recordings, newest first. */
    fun saved(context: Context): List<File> =
        folder(context).listFiles { f -> f.extension == "csv" }?.sortedByDescending { it.lastModified() }.orEmpty()

    /** Why a recording stopped by itself: [full] when the phone's storage ran out, [saved] when the drive so far was kept. */
    class Problem(val full: Boolean, val saved: Boolean)

    private val _problem = MutableStateFlow<Problem?>(null)
    /** Kept until the app's screen has shown it ([problemShown]), as the phone may be in a pocket when it happens. */
    val problem: StateFlow<Problem?> = _problem.asStateFlow()
    fun problemShown(p: Problem) { if (_problem.value === p) _problem.value = null }

    /** Debug builds only (set by the test tour): saving fails after a few seconds, as on a full phone. */
    @Volatile var pretendFull = false

    /** The newest recording. One that's still finishing when the next begins must not touch the next one's file, route or state. */
    private var newest: Recording? = null

    /** Starts recording; [withLocation] also saves the route (Latitude, Longitude) in this drive's file only. */
    @Synchronized
    fun start(context: Context, withLocation: Boolean = false) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        val located = withLocation && LocationFeed.start(context)
        // The background service needs to say it uses location while this drive records the route.
        if (located) ObdConnectionService.start(context)
        // Seconds in the name, so two drives recorded in the same minute don't overwrite each other;
        // stopped and started within one second, the second one takes the next.
        val started = System.currentTimeMillis()
        val names = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.US)
        val file = generateSequence(started) { it + 1000 }.map { File(folder(context), "OBD2Reader_${names.format(Date(it))}.csv") }
            .first { it != newest?.file && !it.exists() }
        val recording = Recording(file, started, 0, located)
        newest = recording
        _problem.value = null
        _active.value = recording
        job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { record(app, recording) }
            // However it ends, even stopped before it had begun.
            .also { j -> j.invokeOnCompletion { ended(app, recording) } }
    }

    private suspend fun record(context: Context, r: Recording) {
        val header = "Time,Seconds," + columns.joinToString(",") { csv(it.second) } + (if (r.withLocation) ",Latitude,Longitude,Location accuracy (m)" else "")
        val out = try {
            com.obdreader.app.obd.DriveFile(r.file, header) { f -> if (pretendFull) FullDisk(f) else java.io.FileOutputStream(f) }
        } catch (e: IOException) {
            failed(context, r, e, saved = false)
            return
        }
        try {
            saveRows(r, out)
        } catch (e: IOException) {
            // The reason is in out.error; what was saved up to here is kept.
        } finally {
            val kept = out.close()
            // Nothing was recorded (never connected): don't leave an empty file behind.
            if (!kept) r.file.delete()
            out.error?.let { failed(context, r, it, kept) }
        }
    }

    /** Writes a row every [ROW_MS] with something new in it, until stopped or the phone can't save any more. */
    private suspend fun saveRows(r: Recording, out: com.obdreader.app.obd.DriveFile): Unit = coroutineScope {
        val latest = mutableMapOf<String, Double>()
        var fresh = false
        val listener = launch {
            ObdSession.samples.collect { s -> synchronized(latest) { latest[s.key] = s.value; fresh = true } }
        }
        val whole = this
        launch {
            // Stop when the user disconnects; carry on through automatic reconnects.
            ObdSession.state.first { it.phase == ObdSession.Phase.IDLE || it.phase == ObdSession.Phase.ERROR }
            whole.cancel()
        }
        val clock = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        var rows = 0
        while (listener.isActive) {
            delay(ROW_MS)
            val row = synchronized(latest) {
                if (!fresh) null else { fresh = false; columns.map { latest[it.first] } }
            } ?: continue
            val now = System.currentTimeMillis()
            var line = clock.format(Date(now)) + "," + String.format(Locale.US, "%.1f", (now - r.startedMs) / 1000.0) + "," +
                row.joinToString(",") { v -> v?.let { String.format(Locale.US, "%.2f", it) } ?: "" }
            if (r.withLocation) {
                // Blank when there's no recent fix, never an old position.
                val fix = LocationFeed.current()
                line += if (fix == null) ",,," else String.format(Locale.US, ",%.6f,%.6f,%s", fix.latitude, fix.longitude, fix.accuracyM?.let { String.format(Locale.US, "%.0f", it) } ?: "")
            }
            out.row(line)
            show(r, ++rows)
        }
    }

    @Synchronized
    private fun show(r: Recording, rows: Int) {
        if (newest?.file == r.file) _active.value = r.copy(rows = rows)
    }

    private fun failed(context: Context, r: Recording, e: IOException, saved: Boolean) {
        android.util.Log.w("OBD2Record", "couldn't save ${r.file.name} (kept: $saved): ${e.message}")
        _problem.value = Problem(com.obdreader.app.obd.StorageFull.isFull(e, context.filesDir.usableSpace), saved)
    }

    @Synchronized
    private fun ended(context: Context, r: Recording) {
        val current = newest?.file == r.file
        // A newer recording may already be using the phone's location.
        if (r.withLocation && (current || newest?.withLocation != true)) {
            LocationFeed.stop()
            // The service was only kept for the route: let it go if the car is disconnected too.
            if (!ObdSession.isActive) ObdConnectionService.stop(context)
        }
        if (current) _active.value = null
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
    }

    /** A file on a phone that fills up after a few seconds of driving (for the test tour). */
    private class FullDisk(f: File) : java.io.FilterOutputStream(java.io.FileOutputStream(f)) {
        private var left = 6_000
        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, minOf(len, left))
            left -= len
            if (left < 0) { left = 0; throw IOException("write failed: ENOSPC (No space left on device)") }
        }
    }

    private fun csv(s: String) = if (s.contains(',') || s.contains('"')) "\"" + s.replace("\"", "\"\"") + "\"" else s
}

/** Sharing files and reports through Android's share sheet (email, Drive, messages and so on). */
object Exports {

    private fun authority(context: Context) = "${context.packageName}.files"

    /** [text]: the post's caption, for apps that take one (Instagram, X, WhatsApp and the like). */
    fun share(context: Context, file: File, mime: String, subject: String, text: String? = null) {
        val uri = FileProvider.getUriForFile(context, authority(context), file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, subject)
            text?.let { putExtra(Intent.EXTRA_TEXT, it) }
            clipData = ClipData.newRawUri(subject, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, subject).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Deletes the temporary copies made for sharing, so a report or log isn't kept after it's been sent. */
    fun cleanUp(context: Context) {
        File(context.cacheDir, "exports").listFiles()?.forEach { it.delete() }
    }

    /** Keeps a copy of a picture in Pictures › OBD2 Reader, so it's in the gallery too (Android 10 and later). */
    fun saveToPictures(context: Context, file: File) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, file.name)
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/OBD2 Reader")
        }
        val resolver = context.contentResolver
        val uri = newEntry(context, android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
        try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
        }
    }

    /**
     * Saves a copy of [file] to Downloads › OBD2 Reader (Android 10 and later). Returns false if
     * it couldn't, so the caller can let the user pick a folder instead.
     */
    fun saveToDownloads(context: Context, file: File, mime: String): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return false
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(android.provider.MediaStore.Downloads.MIME_TYPE, mime)
            put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/OBD2 Reader")
        }
        val resolver = context.contentResolver
        val uri = newEntry(context, android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } != null
        } catch (e: Exception) {
            resolver.delete(uri, null, null); false
        }
    }

    /** Writes [text] to [file], or leaves no file at all when the phone couldn't save it (its storage is full, say). */
    fun write(file: File, text: String) {
        try { file.writeText(text) } catch (e: IOException) { file.delete(); throw e }
    }

    /** A new entry in the phone's shared Pictures or Downloads, or null when Android refused (its storage is full, say). */
    private fun newEntry(context: Context, collection: android.net.Uri, values: android.content.ContentValues): android.net.Uri? =
        try { context.contentResolver.insert(collection, values) } catch (e: Exception) { null }

    fun exportFile(context: Context, name: String): File =
        File(File(context.cacheDir, "exports").apply { mkdirs() }, name)

    /**
     * The VIN lines for a report: the VIN from the user's plate if they entered one, and what the
     * car's engine computer sent when that's different, so a mechanic sees both.
     */
    fun vinLines(context: Context, carVin: String?): List<String> {
        val prefs = AppPrefs.of(context)
        val user = AppPrefs.userVin(prefs)
        // Hide VIN: the serial number (or the whole VIN) is left out, as the user chose.
        val mode = AppPrefs.vinPrivacy(prefs)
        if (mode == com.obdreader.app.obd.VinPrivacy.Mode.HIDDEN) return if (user != null || carVin != null) listOf("VIN: hidden (Hide VIN is on)") else emptyList()
        val show = { v: String -> com.obdreader.app.obd.VinPrivacy.mask(v, mode) }
        val note = if (mode == com.obdreader.app.obd.VinPrivacy.Mode.PARTIAL) " (last 6 hidden)" else ""
        return when {
            user != null -> listOfNotNull("VIN: ${show(user)}$note (from the VIN plate)",
                carVin?.takeIf { it != user }?.let { "VIN reported by the car's engine computer: ${show(it)}$note" })
            carVin != null -> listOf("VIN: ${show(carVin)}$note" + if (carVin.length == 17 && !VinDecoder.isValid(carVin)) " (fails its check digit, so it may not be this car's)" else "")
            else -> emptyList()
        }
    }

    /** The VINs the app knows (the car's and the one entered from the plate), for taking them out of logs. */
    fun knownVins(context: Context, carVin: String?): List<String> = listOfNotNull(carVin, AppPrefs.userVin(AppPrefs.of(context)))

    /** A plain-text report of the car's trouble codes with full explanations, for a mechanic or a forum post. */
    fun codeReport(context: Context, s: ObdSession.State, carLabel: String?): File {
        val codes = s.codes
        val stamp = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault()).format(Date())
        val text = buildString {
            appendLine("OBD2 Reader trouble code report")
            appendLine("Date: $stamp")
            val info = ObdSession.vinFor(context)?.let { VinDecoder.decode(it) }
            val vehicle = listOfNotNull(info?.make, info?.modelYear?.let { "$it model year" }).joinToString(", ")
            if (vehicle.isNotEmpty()) appendLine("Vehicle: $vehicle")
            if (carLabel != null) appendLine("Car chosen in the app: $carLabel")
            vinLines(context, s.vin).forEach { appendLine(it) }
            s.summary?.let { appendLine("Adapter and protocol: $it") }
            com.obdreader.app.obd.BatteryCheck.parseHistory(AppPrefs.of(context).getString(AppPrefs.BATTERY_CHECKS, null)).firstOrNull()?.let {
                appendLine("Battery check: ${it.rating.label}. ${it.summary()}, ${SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(it.atMs))}")
            }
            // A used-car check: whether the codes look recently cleared (read with the codes).
            s.cleared?.let { c ->
                appendLine()
                c.reportLines().forEach { appendLine(it) }
            }
            appendLine()
            if (codes == null || codes.total == 0) {
                appendLine(codes?.status?.let { "${it.title}. ${it.detail}" } ?: "The trouble codes haven't been read.")
                codes?.let { permanentLines(it).forEach { l -> appendLine(l) } }
                historyLines(context).forEach { appendLine(it) }
                return@buildString
            }
            appendLine("${codes.status.title} (${codes.stored.size} stored, ${codes.pending.size} pending). ${codes.status.detail}")
            fun section(code: String, stored: Boolean) {
                val d = DtcLibrary.lookup(code, ObdSession.carMake(context), ObdSession.carYear(context), ObdSession.carModel(context), ObdSession.carEngine(context))
                appendLine()
                appendLine("$code  ${d.title}")
                appendLine("Status: " + com.obdreader.app.obd.CodeStatus.label(!stored, codes.lightOn))
                appendLine("Urgency: ${d.severity.label}. ${d.severity.advice}")
                if (d.system.isNotEmpty()) appendLine("Type: ${d.system}")
                appendLine("What it means: ${d.meaning}")
                if (d.symptoms.isNotEmpty()) { appendLine("You might notice:"); d.symptoms.forEach { appendLine("  - $it") } }
                if (d.causes.isNotEmpty()) { appendLine("Common causes:"); d.causes.forEach { appendLine("  - $it") } }
                if (d.checks.isNotEmpty()) { appendLine("What to check:"); d.checks.forEachIndexed { i, c -> appendLine("  ${i + 1}. $c") } }
                codes.freezeFrame?.takeIf { stored && it.code == code }?.let { f ->
                    appendLine("Freeze frame (the engine when this code was stored):")
                    f.lines().forEach { appendLine("  - $it") }
                }
            }
            codes.stored.forEach { section(it, true) }
            codes.pending.forEach { section(it, false) }
            permanentLines(codes).forEach { appendLine(it) }
            historyLines(context).forEach { appendLine(it) }
            appendLine()
            appendLine("Explanations are general guidance for generic OBD2 codes. Confirm with a mechanic before replacing parts.")
        }
        return exportFile(context, "OBD2Reader_codes_${SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date())}.txt").also { write(it, text) }
    }

    /** The report's permanent codes, when the car reports them. */
    private fun permanentLines(codes: ObdSession.Codes): List<String> {
        val p = codes.permanent ?: return emptyList()
        return listOf("", if (p.isEmpty()) "Permanent codes: none." else "Permanent codes: ${p.joinToString(", ")}. The engine computer keeps these until its own test shows the fault is fixed; no scan tool can clear them.")
    }

    /** The report's code history: this car's codes seen before, from the phone's history. */
    private fun historyLines(context: Context): List<String> {
        val all = com.obdreader.app.obd.CodeHistory.parse(AppPrefs.of(context).getString(AppPrefs.CODE_HISTORY, null))
        val mine = com.obdreader.app.obd.CodeHistory.forCar(all, ObdSession.historyCar(context))
        if (mine.isEmpty()) return emptyList()
        val day = SimpleDateFormat("d MMM yyyy", Locale.getDefault())
        return listOf("", "Code history (codes this phone has seen on this car):") + mine.map { e ->
            "  ${e.code}  ${com.obdreader.app.obd.CodeHistory.describe(e) { day.format(Date(it)) }}"
        }
    }

    /** The raw adapter conversation, for troubleshooting a stubborn adapter or car. The VIN is hidden as Hide VIN says. */
    fun adapterLog(context: Context, rawLines: List<String>, s: ObdSession.State): File {
        val lines = com.obdreader.app.obd.VinPrivacy.scrubLog(rawLines, AppPrefs.vinPrivacy(AppPrefs.of(context)), knownVins(context, s.vin))
        val text = buildString {
            appendLine("OBD2 Reader adapter log, ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())}")
            appendLine("State: ${s.title}. ${s.detail}")
            s.summary?.let { appendLine("Adapter and protocol: $it") }
            ObdSession.liveTimingSummary()?.let { appendLine(it) }
            appendLine()
            lines.forEach { appendLine(it) }
        }
        return exportFile(context, "OBD2Reader_adapter_log.txt").also { write(it, text) }
    }
}

/**
 * Scores the current drive (see [DrivingScore]) from the live readings, in memory only: nothing
 * about the drive is saved. A new connection starts a new drive.
 */
object DriveScorer {

    private val score = com.obdreader.app.obd.DrivingScore()
    private val _results = MutableStateFlow<Map<com.obdreader.app.obd.DrivingScore.Style, com.obdreader.app.obd.DrivingScore.Result>>(emptyMap())
    val results: StateFlow<Map<com.obdreader.app.obd.DrivingScore.Style, com.obdreader.app.obd.DrivingScore.Result>> = _results.asStateFlow()

    private val _topSpeed = MutableStateFlow<Double?>(null)
    /** The highest speed since the app connected (ignition-off pauses don't reset it), in km/h. */
    val topSpeed: StateFlow<Double?> = _topSpeed.asStateFlow()

    /** The lowest and highest of every reading over the same time, for the full screen dashboard. */
    val extremes = com.obdreader.app.obd.Extremes()

    private val _lastTrip = MutableStateFlow<com.obdreader.app.obd.TripSummary?>(null)
    /** The drive that just ended (when the connection closes), for the trip summary. */
    val lastTrip: StateFlow<com.obdreader.app.obd.TripSummary?> = _lastTrip.asStateFlow()
    private var tripStart = 0L
    private var tripEnded = false
    private var tripCarId: String? = null
    private var tripCar: String? = null
    /** When the ignition went off during this drive with the adapter still connected, while it's off. */
    private var offSince: Long? = null
    private var appContext: Context? = null

    private fun newTrip() {
        score.reset(); latest.clear(); extremes.clear(); _topSpeed.value = null; publish(force = true)
        PhoneMotion.newDrive()
        tripStart = System.currentTimeMillis(); tripEnded = false; offSince = null
        // The car this drive is in: switching cars disconnects, and the drive ends a moment after the switch.
        val prefs = appContext?.let { AppPrefs.of(it) }
        tripCar = prefs?.let { AppPrefs.savedCar(it)?.label }
        tripCarId = if (prefs != null && tripCar != null) CarGarage.load(prefs).active else null
    }

    /**
     * Sums up the drive that ended at [endedAt] and keeps it as the last drive on the phone straight
     * away, so its summary (and its drive card, with the route) is there even if the app wasn't on
     * screen when the drive ended.
     */
    private fun endTrip(endedAt: Long) {
        if (tripEnded) return
        tripEnded = true
        val all = com.obdreader.app.obd.DrivingScore.Style.values().associateWith { score.result(it) }
        // The car it was driven in, even if another has been chosen since.
        val prefs = appContext?.let { AppPrefs.of(it) }
        val (carId, car) = prefs?.let { com.obdreader.app.obd.DriveCars.atEnd(tripCarId, tripCar, CarGarage.load(it)) } ?: (null to null)
        val trip = com.obdreader.app.obd.TripSummary.from(all.values.first(), all, tripStart, maxOf(endedAt, tripStart), PhoneMotion.drive(), carId, car)
        if (!trip.isDrive) return
        prefs?.let { p ->
            p.edit().putString(PREF_LAST_TRIP, trip.encode())
                .putString(PREF_TRIP_HISTORY, com.obdreader.app.obd.TripHistory.add(p.getString(PREF_TRIP_HISTORY, null), trip)).apply()
        }
        _lastTrip.value = trip
    }

    private var started = false
    private val latest = mutableMapOf<String, Double>()
    private var lastPublish = 0L

    /** Sets the redline used by the Racing score (from the car the user chose). */
    fun setRedline(rpm: Float) { score.redline = rpm }

    /** Where the last drive is kept, so its summary can still be shown after the app was closed. */
    const val PREF_LAST_TRIP = "last_trip"
    /** Every drive's summary (no location), newest first: see [com.obdreader.app.obd.TripHistory]. */
    const val PREF_TRIP_HISTORY = "trip_history"

    fun start(context: Context? = null) {
        context?.let { appContext = it.applicationContext; PhoneMotion.start(it) }
        if (started) return
        started = true
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope.launch {
            var last: ObdSession.Phase? = null
            ObdSession.state.collect { s ->
                if (s.phase == ObdSession.Phase.CONNECTING && (last == null || last == ObdSession.Phase.IDLE || last == ObdSession.Phase.ERROR)) {
                    newTrip()
                }
                // Back from ignition off: the same drive after a short stop, a new one after a long one.
                if (s.phase == ObdSession.Phase.CONNECTED) {
                    if (tripEnded) newTrip()
                    offSince = null
                }
                if (s.phase == ObdSession.Phase.WAITING && offSince == null && last == ObdSession.Phase.CONNECTED) {
                    offSince = System.currentTimeMillis()
                }
                // The drive ends when the connection closes (Disconnect, or the car stayed off).
                val wasOn = last == ObdSession.Phase.CONNECTED || last == ObdSession.Phase.WAITING
                if (wasOn && (s.phase == ObdSession.Phase.IDLE || s.phase == ObdSession.Phase.ERROR)) {
                    endTrip(offSince ?: System.currentTimeMillis())
                    offSince = null
                }
                last = s.phase
            }
        }
        // It also ends once the ignition has been off for a while with the adapter still connected
        // (many cars keep the OBD2 port powered). Before, only Disconnect ended a drive, so one that
        // ended with the car simply switched off never got its summary.
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(15_000)
                val off = offSince ?: continue
                if (!tripEnded && com.obdreader.app.obd.TripRules.endedByIgnitionOff(off, System.currentTimeMillis())) endTrip(off)
            }
        }
        scope.launch {
            ObdSession.samples.collect { s ->
                latest[s.key] = s.value
                extremes.note(s.key, s.value)
                // Speed drives the clock: every speed reading is one moment of the drive.
                if (s.key == "0D") {
                    score.update(s.timeMs, s.value, latest["0C"], latest["11"], latest["04"], latest["05"], latest["5C"])
                    _topSpeed.value = score.topSpeed
                    publish()
                }
            }
        }
    }

    private fun publish(force: Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - lastPublish < 500) return
        lastPublish = now
        _results.value = com.obdreader.app.obd.DrivingScore.Style.values().associateWith { score.result(it) }
    }
}
