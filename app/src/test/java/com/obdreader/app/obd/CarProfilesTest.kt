package com.obdreader.app.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files

class CarProfilesTest {

    // The well-known sample VIN from VIN documentation, not any real car of ours.
    private val vin = "1HGBH41JXMN109186"
    private val random = java.util.Random(7)

    private val nissan: Map<String, Any?> = mapOf(
        "car_make" to "Nissan", "car_year" to 2005, "car_model" to "X-Trail",
        "protocol" to "0", "last_protocol" to "6", "user_vin" to vin, "user_vin_car" to "2005 Nissan X-Trail",
        "last_type" to "ble", "last_address" to "00:11:22:33:44:55", "last_name" to "Veepeak OBDCheck BLE+",
        "dash_slots" to "speed,coolant", "custom_readings" to "Trans temp\u001F221E1C\u001F7E0\u001F(A*256+B)/16\u001F°C",
        // Shared by every car.
        "theme" to "asphalt", "units_mph" to false,
    )

    /** The app's settings after applying [changes] (null removes a setting). */
    private fun apply(all: Map<String, Any?>, garage: CarProfiles.Garage, changes: Map<String, Any?>): Map<String, Any?> {
        val out = all.toMutableMap()
        changes.forEach { (k, v) -> if (v == null) out.remove(k) else out[k] = v }
        out[CarProfiles.PREF] = CarProfiles.encode(garage.cars)
        if (garage.active == null) out.remove(CarProfiles.ACTIVE) else out[CarProfiles.ACTIVE] = garage.active
        return out
    }

    private fun saved(all: Map<String, Any?>, garage: CarProfiles.Garage) = apply(all, garage, emptyMap())

    @Test fun firstTimeTheChosenCarJoinsTheList() {
        val g = CarProfiles.load(nissan, random)
        assertEquals(1, g.cars.size)
        assertEquals("2005 Nissan X-Trail", g.current?.title)
        assertEquals("Veepeak OBDCheck BLE+", g.current?.adapter)
        assertNull("units are shared, not kept per car", g.current?.values?.get("units_mph"))
    }

    @Test fun noCarNoList() {
        val g = CarProfiles.load(mapOf("theme" to "asphalt"), random)
        assertTrue(g.cars.isEmpty())
        assertNull(g.active)
    }

    @Test fun addSwitchAndBackKeepsEachCarsSettings() {
        var all = saved(nissan, CarProfiles.load(nissan, random))
        val nissanId = all[CarProfiles.ACTIVE] as String

        // Add a car: every per-car setting is cleared, shared ones stay.
        val (added, cleared) = CarProfiles.addCar(CarProfiles.load(all, random), random)!!
        all = apply(all, added, cleared)
        assertNull(all["car_make"]); assertNull(all["last_address"]); assertNull(all["custom_readings"])
        assertEquals("asphalt", all["theme"])

        // The car sheet and Connect fill in the new car.
        all = all + mapOf("car_make" to "Toyota", "car_year" to 2015, "car_model" to "Hilux",
            "last_type" to "wifi", "wifi_host" to "192.168.0.10", "wifi_port" to 35000, "dash_slots" to "boost,speed",
            "full_wall" to "05,0C", "full_limits" to "05:105.0", "boost_scale" to "0.0:200.0", "full_layout" to "wall")
        val two = CarProfiles.load(all, random)
        assertEquals(2, two.cars.size)
        assertEquals("192.168.0.10", two.current?.adapter)
        all = saved(all, two)

        // Back to the Nissan: its own adapter, VIN and readings come back; the Toyota's are saved.
        val (back, changes) = CarProfiles.switchTo(CarProfiles.load(all, random), nissanId)
        all = apply(all, back, changes)
        assertEquals("Nissan", all["car_make"]); assertEquals(2005, all["car_year"])
        assertEquals("00:11:22:33:44:55", all["last_address"]); assertEquals(vin, all["user_vin"])
        assertEquals("speed,coolant", all["dash_slots"])
        assertNull("the Toyota's Wi-Fi adapter isn't the Nissan's", all["wifi_host"])
        val toyota = CarProfiles.load(all, random).cars.first { it.id != nissanId }
        assertEquals("boost,speed", toyota.values["dash_slots"])
        assertEquals(35000, toyota.values["wifi_port"])
        assertEquals("each car has its own full screen readings", "05,0C", toyota.values["full_wall"])
        assertEquals("and its own limits", "05:105.0", toyota.values["full_limits"])
        assertEquals("and its own boost gauge", "0.0:200.0", toyota.values["boost_scale"])
        assertNull(all["full_wall"]); assertNull(all["full_limits"]); assertNull(all["boost_scale"])
        assertEquals("the full screen layout is one choice for every car", "wall", all["full_layout"])
    }

    @Test fun unfinishedAddDropsOffOnceAnotherCarIsChosen() {
        var all = saved(nissan, CarProfiles.load(nissan, random))
        val nissanId = all[CarProfiles.ACTIVE] as String
        val (added, cleared) = CarProfiles.addCar(CarProfiles.load(all, random), random)!!
        all = apply(all, added, cleared)
        assertEquals("the empty car stays while it's the chosen one", 2, CarProfiles.load(all, random).cars.size)
        val (back, changes) = CarProfiles.switchTo(CarProfiles.load(all, random), nissanId)
        all = apply(all, back, changes)
        assertEquals(listOf(nissanId), CarProfiles.load(all, random).cars.map { it.id })
    }

    @Test fun removingTheChosenCarSwitchesToTheNext() {
        var all = saved(nissan, CarProfiles.load(nissan, random))
        val nissanId = all[CarProfiles.ACTIVE] as String
        val (added, cleared) = CarProfiles.addCar(CarProfiles.load(all, random), random)!!
        all = apply(all, added, cleared) + mapOf("car_make" to "Volvo", "car_year" to 1997, "car_model" to "850")
        all = saved(all, CarProfiles.load(all, random))
        val volvoId = all[CarProfiles.ACTIVE] as String
        val (left, changes) = CarProfiles.remove(CarProfiles.load(all, random), volvoId)
        all = apply(all, left, changes)
        assertEquals(nissanId, all[CarProfiles.ACTIVE])
        assertEquals("Nissan", all["car_make"])
        // And the last one: nothing chosen, every per-car setting gone.
        val (none, gone) = CarProfiles.remove(CarProfiles.load(all, random), nissanId)
        all = apply(all, none, gone)
        assertNull(all["car_make"]); assertNull(all[CarProfiles.ACTIVE])
        assertEquals("asphalt", all["theme"])
    }

    @Test fun listIsCapped() {
        var g = CarProfiles.load(nissan, random)
        var all = saved(nissan, g)
        repeat(CarProfiles.MAX - 1) { i ->
            val (added, cleared) = CarProfiles.addCar(CarProfiles.load(all, random), random)!!
            all = apply(all, added, cleared) + mapOf("car_make" to "Ford", "car_year" to 2000 + i)
            all = saved(all, CarProfiles.load(all, random))
        }
        g = CarProfiles.load(all, random)
        assertEquals(CarProfiles.MAX, g.cars.size)
        assertFalse(g.canAdd)
        assertNull(CarProfiles.addCar(g, random))
    }

    @Test fun nicknamesAreTidied() {
        assertEquals("Dad's ute", CarProfiles.cleanNickname("  Dad's   ute\n"))
        assertEquals("Work car", CarProfiles.cleanNickname("Work car <>{}"))
        assertNull(CarProfiles.cleanNickname("<>{}"))
        assertEquals(CarProfiles.MAX_NICKNAME, CarProfiles.cleanNickname("x".repeat(80))!!.length)
        val g = CarProfiles.rename(CarProfiles.load(nissan, random), CarProfiles.load(nissan, java.util.Random(7)).active!!, "Nipper")
        assertEquals("Nipper", g.current?.title)
    }

    @Test fun savedListSurvivesBadLines() {
        val g = CarProfiles.load(nissan, random)
        val text = CarProfiles.encode(g.cars) + "\nnot a car\nBAD|x|y\n"
        val back = CarProfiles.decode(text)
        assertEquals(g.cars, back)
    }

    @Test fun reloadingAddsNoDuplicateForTheSameCar() {
        // An older backup restored the same car while nothing was marked as chosen.
        val list = CarProfiles.encode(CarProfiles.load(nissan, random).cars)
        val g = CarProfiles.load(nissan + mapOf(CarProfiles.PREF to list), random)
        assertEquals(1, g.cars.size)
    }

    // ---------- Backups ----------

    private fun backup(all: Map<String, Any?>, includeVin: Boolean): BackupFile.Contents {
        val out = ByteArrayOutputStream()
        BackupFile.write(out, all, emptyList(), "2.5.25", 1_700_000_000_000L, includeRoutes = false, includeVin = includeVin)
        return BackupFile.read(ByteArrayInputStream(out.toByteArray()), Files.createTempDirectory("cars").toFile())
    }

    private fun twoCars(): Map<String, Any?> {
        var all = saved(nissan, CarProfiles.load(nissan, random))
        val (added, cleared) = CarProfiles.addCar(CarProfiles.load(all, random), random)!!
        all = apply(all, added, cleared) + mapOf("car_make" to "Toyota", "car_year" to 2015, "car_model" to "Hilux",
            "last_type" to "classic", "last_address" to "66:77:88:99:AA:BB", "last_name" to "OBDLink MX+")
        return saved(all, CarProfiles.load(all, random))
    }

    @Test fun backupCarriesTheCarsButNotTheirBluetoothAdapters() {
        val c = backup(twoCars(), includeVin = true)
        val cars = CarProfiles.decode(c.value(CarProfiles.PREF) as String)
        assertEquals(2, cars.size)
        assertTrue(cars.none { it.values.containsKey("last_address") || it.values.containsKey("last_name") })
        assertEquals(vin, cars.first { it.car?.make == "Nissan" }.values["user_vin"])
        assertNotNull(c.value(CarProfiles.ACTIVE))
        assertTrue(c.info.hasVin)
    }

    @Test fun backupLeavesEachCarsVinOutUnlessAsked() {
        val c = backup(twoCars(), includeVin = false)
        val cars = CarProfiles.decode(c.value(CarProfiles.PREF) as String)
        assertTrue(cars.none { it.values.containsKey("user_vin") || it.values.containsKey("user_vin_car") })
        assertFalse(c.info.hasVin)
    }

    @Test fun backupChecksEachCarsValues() {
        // A crafted list: a public Wi-Fi address and a custom reading that isn't a read-only request are dropped.
        val bad = CarProfiles.encode(listOf(CarProfiles.Profile("cabc", "Mine", mapOf(
            "car_make" to "Ford", "car_year" to 2010, "wifi_host" to "8.8.8.8",
            "custom_readings" to "Clear\u001F04\u001F7E0\u001FA\u001F",
        ))))
        assertEquals(bad, CarProfiles.encode(CarProfiles.decode(bad)))
        val checked = CarProfiles.decode(BackupFile.check(CarProfiles.PREF, bad) as String).single()
        assertEquals("Ford", checked.values["car_make"])
        assertNull(checked.values["wifi_host"])
        assertNull(checked.values["custom_readings"])
    }

    @Test fun restoreKeepsThisPhonesAdapterForTheSameCar() {
        val phone = twoCars()
        val c = backup(phone, includeVin = false)
        val merged = CarProfiles.decode(BackupFile.merge(CarProfiles.PREF, phone[CarProfiles.PREF] as String, c.value(CarProfiles.PREF) as String))
        assertEquals(2, merged.size)
        assertEquals("66:77:88:99:AA:BB", merged.first { it.car?.make == "Toyota" }.values["last_address"])
        // The chosen car's Bluetooth adapter goes back into the app's settings.
        val active = phone[CarProfiles.ACTIVE] as String
        assertEquals("66:77:88:99:AA:BB", CarProfiles.localSettings(CarProfiles.Garage(merged, active))["last_address"])
    }

    @Test fun restoreKeepsCarsOnlyOnThisPhone() {
        val other = CarProfiles.encode(listOf(CarProfiles.Profile("cother", null, mapOf("car_make" to "Volvo", "car_year" to 1997))))
        val phone = twoCars()[CarProfiles.PREF] as String
        val merged = CarProfiles.decode(BackupFile.merge(CarProfiles.PREF, phone, other))
        assertEquals(3, merged.size)
    }

    @Test fun aFullBackupNeverPushesOutCarsOnlyOnThisPhone() {
        val full = CarProfiles.encode((1..CarProfiles.MAX).map { CarProfiles.Profile("cb$it", null, mapOf("car_make" to "Ford", "car_year" to 1990 + it)) })
        val phone = twoCars()[CarProfiles.PREF] as String
        val merged = CarProfiles.decode(BackupFile.merge(CarProfiles.PREF, phone, full))
        assertEquals(CarProfiles.MAX, merged.size)
        assertEquals("66:77:88:99:AA:BB", merged.first { it.car?.make == "Toyota" }.values["last_address"])
        assertTrue(merged.any { it.car?.make == "Nissan" })
    }
}
