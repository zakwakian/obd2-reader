package com.obdreader.app.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdapterListTest {
    private fun e(name: String, id: String = name) = AdapterList.Entry(id, name, Unit)
    private fun list() = AdapterList<Unit> { "OBD" in it }
    private val AdapterList<Unit>.names get() = entries.map { it.name }

    @Test fun nothingEverMoves() {
        val l = list()
        l.addPaired(listOf(e("Car kit"), e("OBDII")))
        assertEquals(listOf("OBDII"), l.names)   // the car kit waits, so a new adapter can come above it
        val steps = mutableListOf(l.names)
        l.found(e("TV")); steps += l.names
        l.found(e("OBDLink")); steps += l.names
        l.showRest(); steps += l.names
        l.found(e("Watch")); steps += l.names
        l.found(e("vOBD late")); steps += l.names
        assertEquals(listOf("OBDII", "OBDLink", "Car kit", "TV", "Watch", "vOBD late"), l.names)
        steps.zipWithNext { a, b -> assertEquals("moved", a, b.take(a.size)) }
    }

    @Test fun othersWaitForLikelyAdapters() {
        val l = list()
        assertFalse(l.found(e("TV")))
        assertTrue(l.found(e("OBDII")))
        assertTrue(l.showRest())
        assertEquals(listOf("OBDII", "TV"), l.names)
        assertFalse(l.showRest())
    }

    @Test fun eachDeviceOnce() {
        val l = list()
        l.addPaired(listOf(e("OBDII", "a")))
        assertFalse(l.found(e("OBDII", "a")))
        l.found(e("TV", "b")); l.found(e("TV", "b"))
        l.showRest()
        assertFalse(l.found(e("TV", "b")))
        assertTrue(l.found(e("OBDII", "c")))   // same name, another device
        assertEquals(3, l.entries.size)
    }
}
