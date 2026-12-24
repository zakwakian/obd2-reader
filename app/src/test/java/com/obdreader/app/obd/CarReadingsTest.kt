package com.obdreader.app.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarReadingsTest {
    @Test fun defaultsAreTheOriginalFour() {
        assertEquals(listOf("05", "11", "2F", "VOLT"), CarReadings.decode(null))
        assertEquals(listOf("05", "11", "2F", "VOLT"), CarReadings.decode(""))
    }

    @Test fun choicesLeaveOutSpeedAndEngineSpeed() {
        val keys = CarReadings.ALL.map { it.key }
        assertFalse("0C" in keys)
        assertFalse("0D" in keys)
        assertTrue(Boost.KEY in keys)
        assertTrue("VOLT" in keys)
    }

    @Test fun savedChoicesRoundTrip() {
        val pick = listOf(Boost.KEY, "0F", "05", "VOLT")
        assertEquals(pick, CarReadings.decode(CarReadings.encode(pick)))
    }

    @Test fun alwaysFourWithNoRepeats() {
        val got = CarReadings.decode("BOOST,BOOST,0D,junk")
        assertEquals(4, got.size)
        assertEquals("BOOST", got[0])
        assertEquals(got.distinct(), got)
        assertFalse("0D" in got)
    }

    @Test fun offersWhatADashboardReadoutCanShowExceptGForce() {
        val readouts = Pids.dashboard.map { it.hex } - setOf("0C", "0D") + Boost.KEY + "VOLT" + MakerLive.KEYS + Pids.extraNumbers.map { it.hex }
        assertEquals(readouts.toSet(), CarReadings.ALL.map { it.key }.toSet())
        assertEquals(readouts.size, CarReadings.ALL.size)
        assertTrue(CarReadings.ALL.none { it.key in GForce.KEYS || it.key in Pids.TEXT_ONLY })
    }

    @Test fun gearboxTempIsOfferedOnlyWhereTheMakeHasIt() {
        fun offered(make: String, model: String, year: Int) =
            CarReadings.choices(MakerLive.forCar(make, model, year).map { it.first.key }.toSet()).map { it.key }
        // The car in issue #87.
        assertTrue(MakerLive.TRANS_TEMP in offered("Chevrolet", "Malibu", 2019))
        assertFalse(MakerLive.TRANS_TEMP in offered("Volkswagen", "Golf", 2018))
        assertEquals(CarReadings.ALL.size - MakerLive.KEYS.size, offered("Volkswagen", "Golf", 2018).size)
    }

    @Test fun aChosenGearboxTempIsKeptWhateverTheCar() {
        // The car may only be known once its VIN is read, and the tiles mustn't change with each connection.
        val pick = listOf(Boost.KEY, MakerLive.TRANS_TEMP, "5C", "06")
        assertEquals(pick, CarReadings.decode(CarReadings.encode(pick)))
    }

    @Test fun gapsAreNeverFilledWithAReadingFewCarsHave() {
        assertEquals(listOf(MakerLive.TRANS_TEMP, "05", "11", "2F"), CarReadings.decode(MakerLive.TRANS_TEMP))
    }

    @Test fun titlesFitATileAndTellReadingsApart() {
        val titles = CarReadings.ALL.associate { it.key to CarReadings.title(it.key) }
        titles.forEach { (k, t) -> assertTrue("$k: $t", t.isNotBlank() && t.length <= CarReadings.TITLE_MAX) }
        // Readings there's one of for each bank or sensor share a title, and say which one underneath.
        assertEquals(titles.size, titles.map { (k, t) -> t + CarReadings.sensor(k, emptyMap()).orEmpty() }.distinct().size)
        val sensors = titles.keys.filter { CarReadings.sensor(it, emptyMap()) != null }
        assertEquals(24 + 4 + 4 + 2, sensors.size)
        val rest = titles.filterKeys { it !in sensors }.values.toList()
        assertEquals(rest.distinct(), rest)
        assertEquals("Gearbox temp", titles[MakerLive.TRANS_TEMP])
        assertEquals("Long-term trim" to "Bank 2", titles["09"] to CarReadings.sensor("09", emptyMap()))
        assertEquals("Catalyst temp" to "Bank 1 sensor 2", titles["3E"] to CarReadings.sensor("3E", emptyMap()))
    }

    @Test fun oxygenSensorsAreNamedForTheCar() {
        assertEquals("Bank 1 sensor 3", CarReadings.sensor("16", emptyMap()))
        // A car with four banks lists PID 1D and not 13.
        assertEquals("Bank 2 sensor 1", CarReadings.sensor("16", Pids.o2Relabels(setOf(0x1D))))
        assertEquals(null, CarReadings.sensor("05", emptyMap()))
        assertEquals(null, CarReadings.sensor(MakerLive.TRANS_TEMP, emptyMap()))
    }
}
