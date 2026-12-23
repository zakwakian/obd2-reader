package com.obdreader.app

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.obdreader.app.obd.StorageFull
import com.obdreader.app.session.LogRecorder
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Making files to save or share, and saying so plainly when the phone can't (its storage is full).

/** Makes a file away from the screen's thread, or says why it couldn't and gives null. */
internal suspend fun MainActivity.makeFile(make: () -> File): File? = try {
    withContext(Dispatchers.IO) { make() }
} catch (e: IOException) {
    saveFailed(e); null
}

/** Says a file couldn't be saved, and that the phone's storage is full when that's why. */
internal fun MainActivity.saveFailed(e: Throwable) {
    android.util.Log.w("OBD2Save", "couldn't make the file: ${e.message}")
    toast(getString(if (storageFull(e)) R.string.storage_full else R.string.file_save_failed))
}

internal fun MainActivity.storageFull(e: Throwable): Boolean = StorageFull.isFull(e, filesDir.usableSpace)

/** A recording that stopped by itself: says why, and whether the drive so far was kept. */
internal fun MainActivity.showRecordingProblem(p: LogRecorder.Problem?) {
    if (p == null) return
    LogRecorder.problemShown()
    MaterialAlertDialogBuilder(this)
        .setTitle(R.string.record_stopped_title)
        .setMessage(getString(if (p.full) R.string.storage_full else R.string.record_stopped_other) + "\n\n" +
            getString(if (p.saved) R.string.record_stopped_kept else R.string.record_stopped_none))
        .setPositiveButton(android.R.string.ok, null)
        .show()
}
