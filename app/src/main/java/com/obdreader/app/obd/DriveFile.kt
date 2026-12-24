package com.obdreader.app.obd

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * A recorded drive's CSV while it's being written. If the phone can't save any more (its storage is
 * full), everything written so far is kept: the file is cut back to its last whole row, so the drive
 * still opens, and [close] says whether there's anything in it worth keeping.
 */
class DriveFile(
    val file: File,
    header: String,
    open: (File) -> OutputStream = { FileOutputStream(it) },
) {
    private val out = open(file)
    private val waiting = StringBuilder(header).append('\n')
    private var waitingRows = 0
    /** The file's size after the last batch that went in whole. */
    private var goodBytes = 0L

    /** Rows safely in the file. */
    var savedRows = 0
        private set

    /** Why saving stopped, if it did. Nothing more is written after that. */
    var error: IOException? = null
        private set

    /** Adds a row; every [BATCH] rows go to the file together. Throws IOException when they couldn't be saved. */
    fun row(line: String) {
        waiting.append(line).append('\n')
        if (++waitingRows >= BATCH) flush()
    }

    private fun flush() {
        error?.let { throw it }
        if (waitingRows == 0) return
        val bytes = waiting.toString().toByteArray(Charsets.UTF_8)
        try {
            out.write(bytes)
            out.flush()
        } catch (e: IOException) {
            error = e
            keepWholeRows(bytes)
            throw e
        }
        goodBytes += bytes.size
        savedRows += waitingRows
        waiting.setLength(0)
        waitingRows = 0
    }

    /** Part of [bytes] may have gone in before the phone filled up: keeps its whole rows and drops the broken one. */
    private fun keepWholeRows(bytes: ByteArray) {
        try {
            val written = (file.length() - goodBytes).coerceIn(0L, bytes.size.toLong()).toInt()
            val end = (written - 1 downTo 0).firstOrNull { bytes[it] == '\n'.code.toByte() }?.plus(1) ?: 0
            RandomAccessFile(file, "rw").use { it.setLength(goodBytes + end) }
            val lines = (0 until end).count { bytes[it] == '\n'.code.toByte() }
            // The first batch starts with the header, which isn't a row.
            savedRows += if (goodBytes == 0L) (lines - 1).coerceAtLeast(0) else lines
        } catch (ignored: IOException) {
            // Left as it is: readers skip a row that's cut short.
        }
    }

    /**
     * Saves what's waiting and closes the file. False when no row was saved, so the file is no use
     * to anyone. Never throws: a problem is in [error].
     */
    fun close(): Boolean {
        if (error == null) try { flush() } catch (ignored: IOException) { }
        try { out.close() } catch (e: IOException) { if (error == null) error = e }
        return savedRows > 0
    }

    companion object {
        /** About five seconds of driving. */
        const val BATCH = 25
    }
}
