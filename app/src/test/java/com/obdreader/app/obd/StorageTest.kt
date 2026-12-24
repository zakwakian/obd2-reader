package com.obdreader.app.obd

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A phone that runs out of storage while a drive is recorded. */
class StorageTest {
    private val file: File = File.createTempFile("drive", ".csv").apply { deleteOnExit() }

    /** A disk with [room] bytes left: takes what fits, then fails as Android does. */
    private class Disk(f: File, private var room: Int) : OutputStream() {
        private val out = FileOutputStream(f)
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            val n = minOf(len, room)
            out.write(b, off, n); room -= n
            if (n < len) throw IOException("write failed: ENOSPC (No space left on device)")
        }
        override fun close() = out.close()
    }

    private fun record(room: Int, rows: Int): Pair<DriveFile, Boolean> {
        val d = DriveFile(file, "Time,Seconds") { Disk(it, room) }
        try { repeat(rows) { d.row("row,%04d".format(it)) } } catch (e: IOException) { assertTrue(StorageFull.isFull(e)) }
        return d to d.close()
    }

    @Test fun everythingIsSavedWithRoom() {
        val (d, kept) = record(100_000, 60)
        assertTrue(kept); assertNull(d.error); assertEquals(60, d.savedRows)
        assertEquals(listOf("Time,Seconds") + (0 until 60).map { "row,%04d".format(it) }, file.readLines())
    }

    @Test fun aFullPhoneKeepsTheWholeRowsSoFar() {
        // Header 13 bytes, rows 9 bytes each: 300 bytes is the header, 31 rows and part of the 32nd.
        val (d, kept) = record(300, 60)
        assertTrue(kept); assertNotNull(d.error)
        val lines = file.readText()
        assertTrue(lines.endsWith("row,0030\n"))
        assertEquals(31, d.savedRows)
        assertEquals(32, file.readLines().size)
    }

    @Test fun fullInTheFirstBatch() {
        val (d, kept) = record(13 + 9 * 3 + 4, 60)
        assertTrue(kept); assertEquals(3, d.savedRows)
        assertEquals(listOf("Time,Seconds", "row,0000", "row,0001", "row,0002"), file.readLines())
    }

    @Test fun nothingWorthKeeping() {
        assertFalse(record(5, 60).second)          // not even the header fitted
        assertFalse(record(100_000, 0).second)     // never connected
        assertFalse(record(13, 10).second)         // the header and no rows, found out on closing
    }

    @Test fun fullOnlyWhenClosing() {
        val (d, kept) = record(13 + 9 * 26, 30)
        assertTrue(kept); assertNotNull(d.error); assertEquals(26, d.savedRows)
    }

    @Test fun nothingMoreIsWrittenAfterAFailure() {
        val d = DriveFile(file, "Time") { Disk(it, 100) }
        try { repeat(100) { d.row("0123456789") }; fail() } catch (e: IOException) { }
        val size = file.length()
        try { repeat(100) { d.row("0123456789") }; fail() } catch (e: IOException) { }
        d.close()
        assertEquals(size, file.length())
    }

    @Test fun tellsAFullPhoneFromOtherProblems() {
        assertTrue(StorageFull.isFull(IOException("write failed: ENOSPC (No space left on device)")))
        assertTrue(StorageFull.isFull(IOException("couldn't write", IOException("write failed: EDQUOT (Quota exceeded)"))))
        assertFalse(StorageFull.isFull(IOException("open failed: EACCES (Permission denied)")))
        assertTrue(StorageFull.isFull(IllegalStateException(), freeBytes = 1000))
        assertFalse(StorageFull.isFull(IllegalStateException(), freeBytes = 500_000_000))
        assertFalse(StorageFull.isFull(null))
    }
}
