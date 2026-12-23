package com.obdreader.app.obd

/**
 * The Bluetooth list while it searches. Once something is on the list it never moves, so a tap
 * always lands on the one that was under the finger. To still get likely adapters near the top,
 * other nearby devices (headphones, TVs) wait for a moment ([HOLD_MS], then [showRest]) before they
 * join, and anything found later goes at the end.
 */
class AdapterList<T>(private val likely: (String) -> Boolean) {

    class Entry<T>(val id: String, val name: String, val item: T)

    private val shown = mutableListOf<Entry<T>>()
    private val held = mutableListOf<Entry<T>>()
    private var holding = true

    val entries: List<Entry<T>> get() = shown

    /** The devices already paired with the phone, before the list is shown: likely adapters first. */
    fun addPaired(paired: List<Entry<T>>) {
        paired.sortedByDescending { likely(it.name) }.forEach { if (isNew(it.id)) shown += it }
    }

    /** A device the search found. True when the list on screen changed. */
    fun found(entry: Entry<T>): Boolean {
        if (!isNew(entry.id)) return false
        if (holding && !likely(entry.name)) { held += entry; return false }
        shown += entry
        return true
    }

    /** Lets the other devices in, at the end. True when the list on screen changed. */
    fun showRest(): Boolean {
        holding = false
        if (held.isEmpty()) return false
        shown += held
        held.clear()
        return true
    }

    private fun isNew(id: String) = shown.none { it.id == id } && held.none { it.id == id }

    companion object {
        const val HOLD_MS = 4_000L
    }
}
