package com.obdreader.app.obd

/** Tells a phone that has run out of storage from any other reason a file couldn't be saved. */
object StorageFull {

    /** With less than this left, a failed save is put down to storage whatever the error says. */
    const val LOW_BYTES = 1024L * 1024

    /** [freeBytes]: what's left where the file was going, when known. */
    fun isFull(error: Throwable?, freeBytes: Long? = null): Boolean =
        (freeBytes != null && freeBytes < LOW_BYTES) ||
            generateSequence(error) { it.cause }.take(5).any { e ->
                val m = e.message.orEmpty()
                SIGNS.any { m.contains(it, ignoreCase = true) }
            }

    /** Android's own words for it: "write failed: ENOSPC (No space left on device)", or a storage quota used up. */
    private val SIGNS = listOf("ENOSPC", "No space left", "EDQUOT", "Quota exceeded")
}
