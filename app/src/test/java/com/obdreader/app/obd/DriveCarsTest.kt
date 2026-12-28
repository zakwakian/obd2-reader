package com.obdreader.app.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveCarsTest {
    private fun car(make: String, year: Int, model: String) =
        mapOf<String, Any>("car_make" to make, "car_year" to year, "car_model" to model)

    private val forester = CarProfiles.Profile("cfor", values = car("Subaru", 2018, "Forester"))
    private val xtrail = CarProfiles.Profile("cxtr", values = car("Nissan", 2005, "X-Trail"))
    private val ute = CarProfiles.Profile("cute", nickname = "Work ute", values = car("Toyota", 2015, "Hilux"))
    private val garage = CarProfiles.Garage(listOf(forester, xtrail, ute), "cfor")

    private fun drive(start: Long, id: String? = null, name: String? = null) = TripSummary(
        start, start + 600_000, 10.0, 600, 620, 20, 90.0, 40.0, null,
        mapOf(DrivingScore.Style.EVERYDAY to 80, DrivingScore.Style.EFFICIENCY to 70), carId = id, car = name,
    )

    private val trips = listOf(
        drive(6, "cfor", "2018 Subaru Forester"),
        drive(5, "cxtr", "2005 Nissan X-Trail"),
        drive(4, "cute", "2015 Toyota Hilux"),
        drive(3, "cfor", "2018 Subaru Forester"),
        drive(2, null, "2005 Nissan X-Trail"),
        drive(1),
    )

    @Test fun drivesGoWithTheirCar() {
        assertEquals("id:cfor", DriveCars.keyOf(trips[0], garage))
        // No id (saved before the car was on the list): matched by its name.
        assertEquals("id:cxtr", DriveCars.keyOf(trips[4], garage))
        assertNull(DriveCars.keyOf(trips[5], garage))
    }

    @Test fun aRemovedCarKeepsItsName() {
        val gone = drive(9, "cold", "1997 Volvo 850")
        assertEquals("car:1997 Volvo 850", DriveCars.keyOf(gone, garage))
        assertEquals("1997 Volvo 850", DriveCars.titleOf(gone, garage))
    }

    @Test fun nicknamesNameTheCar() {
        assertEquals("Work ute", DriveCars.titleOf(trips[2], garage))
        assertEquals("2018 Subaru Forester", DriveCars.titleOf(trips[0], garage))
        assertNull(DriveCars.titleOf(trips[5], garage))
    }

    @Test fun rowOfCarsMostRecentFirst() {
        val cars = DriveCars.cars(trips, garage)
        assertEquals(listOf("id:cfor", "id:cxtr", "id:cute"), cars.map { it.key })
        assertEquals(listOf("Subaru Forester", "Nissan X-Trail", "Work ute"), cars.map { it.chip })
        assertTrue(DriveCars.showRow(cars))
    }

    @Test fun sameCarTwiceKeepsTheYear() {
        val old = CarProfiles.Profile("cold", values = car("Subaru", 2009, "Forester"))
        val g = garage.copy(cars = garage.cars + old)
        val cars = DriveCars.cars(listOf(drive(2, "cfor", "2018 Subaru Forester"), drive(1, "cold", "2009 Subaru Forester")), g)
        assertEquals(listOf("2018 Subaru Forester", "2009 Subaru Forester"), cars.map { it.chip })
    }

    @Test fun oneCarNeedsNoRow() {
        val one = listOf(drive(2, "cfor", "2018 Subaru Forester"), drive(1))
        assertFalse(DriveCars.showRow(DriveCars.cars(one, garage)))
    }

    @Test fun filterAndOpening() {
        val cars = DriveCars.cars(trips, garage)
        assertEquals("id:cfor", DriveCars.opening(cars, garage))
        assertEquals(listOf(6L, 3L), DriveCars.filter(trips, "id:cfor", garage).map { it.startedAt })
        assertEquals(listOf(5L, 2L), DriveCars.filter(trips, "id:cxtr", garage).map { it.startedAt })
        assertEquals(6, DriveCars.filter(trips, null, garage).size)
        // The car chosen now has no drives yet: All cars.
        assertNull(DriveCars.opening(cars, garage.copy(active = "cnew")))
    }

    @Test fun summaryAndCardNameTheDrivesOwnCar() {
        assertEquals("Work ute", DriveCars.forSummary(trips[2], garage, "2018 Subaru Forester"))
        assertEquals("2015 Toyota Hilux", DriveCars.forCard(trips[2], garage, "2018 Subaru Forester"))
        // An older drive: with several cars it could have been any of them, so none is named.
        assertNull(DriveCars.forSummary(trips[5], garage, "2018 Subaru Forester"))
        assertNull(DriveCars.forCard(trips[5], garage, "2018 Subaru Forester"))
        // With one car it can only have been that one.
        val single = CarProfiles.Garage(listOf(forester), "cfor")
        assertEquals("2018 Subaru Forester", DriveCars.forSummary(trips[5], single, "2018 Subaru Forester"))
        assertEquals("2018 Subaru Forester", DriveCars.forCard(trips[5], single, "2018 Subaru Forester"))
    }

    @Test fun aDriveStaysWithTheCarItBeganIn() {
        fun car(id: String, make: String, model: String) = CarProfiles.Profile(id, values = mapOf("car_make" to make, "car_year" to 2010, "car_model" to model))
        val mazda = car("a", "Mazda", "3"); val subaru = car("b", "Subaru", "Forester")
        val began = mazda.car!!.label
        // Switched to the Subaru before the drive was saved.
        assertEquals("a" to began, DriveCars.atEnd("a", began, CarProfiles.Garage(listOf(mazda, subaru), "b")))
        // The car's details were corrected during the drive.
        val fixed = car("a", "Mazda", "6")
        assertEquals("a" to fixed.car!!.label, DriveCars.atEnd("a", began, CarProfiles.Garage(listOf(fixed), "a")))
        // Removed meanwhile: the drive keeps its name.
        assertEquals("a" to began, DriveCars.atEnd("a", began, CarProfiles.Garage(listOf(subaru), "b")))
        // No car chosen when it began.
        assertEquals("b" to subaru.car!!.label, DriveCars.atEnd(null, null, CarProfiles.Garage(listOf(subaru), "b")))
        assertEquals(null to null, DriveCars.atEnd(null, null, CarProfiles.Garage(emptyList(), null)))
    }
}
