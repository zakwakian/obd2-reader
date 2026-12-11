package com.obdreader.app.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VinPrivacyTest {

    // The well-known sample VIN from VIN documentation, not any real car of ours.
    private val vin = "1HGBH41JXMN109186"

    @Test fun hiddenByDefault() {
        assertEquals(VinPrivacy.Mode.HIDDEN, VinPrivacy.of(null))
        assertEquals(VinPrivacy.Mode.HIDDEN, VinPrivacy.of("nonsense"))
        assertEquals(VinPrivacy.Mode.PARTIAL, VinPrivacy.of("partial"))
        assertEquals("1HGBH41JXMN******", VinPrivacy.mask(vin, VinPrivacy.Mode.PARTIAL))
        assertEquals(vin, VinPrivacy.mask(vin, VinPrivacy.Mode.FULL))
        assertEquals("hidden", VinPrivacy.mask(vin, VinPrivacy.Mode.HIDDEN))
        assertEquals("****", VinPrivacy.mask("AB12", VinPrivacy.Mode.PARTIAL))
    }

    @Test fun scrubsKnownAndVinShapedText() {
        assertEquals("VIN: 1HGBH41JXMN******", VinPrivacy.scrub("VIN: $vin", VinPrivacy.Mode.PARTIAL, listOf(vin)))
        // Not one the app knows, but shaped like a VIN.
        assertEquals("module VIN=JM8YC5XXX5Y******", VinPrivacy.scrub("module VIN=JM8YC5XXX5Y123456", VinPrivacy.Mode.PARTIAL))
        // Hex readings are left alone, however long.
        assertEquals("41 0C 1A F8 0D 3C 0B 64 0F 4E", VinPrivacy.scrub("41 0C 1A F8 0D 3C 0B 64 0F 4E", VinPrivacy.Mode.HIDDEN))
        assertEquals("410C1AF80D3C0B640", VinPrivacy.scrub("410C1AF80D3C0B640", VinPrivacy.Mode.HIDDEN))
        assertEquals("VIN: $vin", VinPrivacy.scrub("VIN: $vin", VinPrivacy.Mode.FULL, listOf(vin)))
    }

    @Test fun adapterLogLosesTheVinReplies() {
        val log = listOf(
            "> 0902  < 014 | 0: 49 02 01 31 46 4D | 1: 43 55 39 33 5A 32 38 | 2: 4B 41 31 32 33 34 35",
            "= VIN: $vin",
            "> 22F190  < 62F190314D...",
            "> 010C  < 410C1AF8",
        )
        val out = VinPrivacy.scrubLog(log, VinPrivacy.Mode.PARTIAL, listOf(vin))
        assertEquals("> 0902  < (reply hidden: it holds the VIN)", out[0])
        assertEquals("= VIN: 1HGBH41JXMN******", out[1])
        assertEquals("> 22F190  < (reply hidden: it holds the VIN)", out[2])
        assertEquals("> 010C  < 410C1AF8", out[3])
        assertFalse(out.any { "109186" in it })
        assertTrue(VinPrivacy.scrubLog(log, VinPrivacy.Mode.FULL, listOf(vin)) == log)
    }

    // Made up for these tests: VINs that use only digits and A to F, with correct check digits.
    private val hexVin = "1FAD3E4C7EA123456"
    private val digitVin = "31415926159265359"

    @Test fun rareVinsMadeOfHexCharactersAreMasked() {
        // After a VIN label, whatever its letters.
        assertEquals("Body: VIN stored in the module=1FAD3E4C7EA******", VinPrivacy.scrub("Body: VIN stored in the module=$hexVin", VinPrivacy.Mode.PARTIAL))
        assertEquals("VIN: hidden", VinPrivacy.scrub("VIN: $digitVin", VinPrivacy.Mode.HIDDEN))
        // With no label, when the check digit fits.
        assertEquals("module said 1FAD3E4C7EA******", VinPrivacy.scrub("module said $hexVin", VinPrivacy.Mode.PARTIAL))
        assertEquals("hidden", VinPrivacy.scrub(digitVin, VinPrivacy.Mode.HIDDEN))
        // Hex that fails the check digit stays as it is.
        assertEquals("1FAD3E4C5EA123456", VinPrivacy.scrub("1FAD3E4C5EA123456", VinPrivacy.Mode.HIDDEN))
        assertEquals("module said $hexVin", VinPrivacy.scrub("module said $hexVin", VinPrivacy.Mode.FULL))
    }

    @Test fun rawRepliesInTheLogKeepTheirHex() {
        // A raw reply that happens to pass the check digit is a reading, so it's left alone...
        val log = listOf("> 2101  < $hexVin", "= VIN stored in the module: $hexVin", "> 1A90  < 5A90314641443345")
        val out = VinPrivacy.scrubLog(log, VinPrivacy.Mode.PARTIAL)
        assertEquals("> 2101  < $hexVin", out[0])
        // ...but the same text anywhere else in the log is masked, and KWP2000 VIN replies are hidden.
        assertEquals("= VIN stored in the module: 1FAD3E4C7EA******", out[1])
        assertEquals("> 1A90  < (reply hidden: it holds the VIN)", out[2])
    }

    @Test fun demoCarVinIsMaskedInItsOwnLog() = kotlinx.coroutines.runBlocking {
        val lines = mutableListOf<String>()
        val demoVin = VinDecoder.sampleVin(null, null)
        val c = ElmClient(DemoTransport(demoVin).apply { open() }) { lines += it }
        c.readVin()
        val out = VinPrivacy.scrubLog(lines, VinPrivacy.Mode.PARTIAL, listOf(demoVin))
        assertFalse(out.any { demoVin in it })
        assertFalse(out.any { demoVin.takeLast(6) in it })
    }

    @Test fun countedRequestsLoseTheOdometerToo() {
        // Faster live data adds how many answers to expect: "01A6" goes as "01A61".
        assertTrue(VinPrivacy.isOdometerCommand("01A61"))
        assertTrue(VinPrivacy.isOdometerCommand("010DA62"))
        assertTrue(VinPrivacy.isOdometerCommand("01 0C 0D A6 1"))
        assertFalse(VinPrivacy.isOdometerCommand("010C1"))
        val log = listOf(
            "> 01A61  < 7E8 06 41 A6 00 0C D9 12",
            "> 010DA62  < 0: 41 0D 3C A6 00 | 1: 32 D0 A4",
            "> 010C1  < 410C1AF8",
        )
        for (mode in listOf(VinPrivacy.Mode.PARTIAL, VinPrivacy.Mode.HIDDEN)) {
            val out = VinPrivacy.scrubLog(log, mode)
            assertEquals("> 01A61  < (reply hidden: it holds the odometer)", out[0])
            assertEquals("> 010DA62  < (reply hidden: it holds the odometer)", out[1])
            assertEquals(log[2], out[2])
        }
    }

    @Test fun adapterLogLosesTheOdometer() {
        val log = listOf(
            "> 01A6  < 41A60032D0A4",
            "= Odometer: 333,343 km",
            "> 010C0DA6  < 0: 41 0C 1A F8 0D | 1: 3C A6 00 32 D0 A4",
            "= Engine RPM: 1,726 rpm, Vehicle speed: 60 km/h, Odometer: 333,343.6 km",
            "> 22DD01  < 62DD01051615",
            "> 2128  < 612805161500",
            "> B903  < 7 B9 03 12 34",
            "= Instrument cluster mileage: 84213 km",
            "> 010C  < 410C1AF8",
            "> 22A6  < 7F2231",
        )
        val out = VinPrivacy.scrubLog(log, VinPrivacy.Mode.PARTIAL)
        assertEquals("> 01A6  < (reply hidden: it holds the odometer)", out[0])
        assertEquals("= Odometer: hidden", out[1])
        assertEquals("> 010C0DA6  < (reply hidden: it holds the odometer)", out[2])
        assertEquals("= Engine RPM: 1,726 rpm, Vehicle speed: 60 km/h, Odometer: hidden", out[3])
        assertEquals("> 22DD01  < (reply hidden: it holds the odometer)", out[4])
        assertEquals("> 2128  < (reply hidden: it holds the odometer)", out[5])
        assertEquals("> B903  < (reply hidden: it holds the odometer)", out[6])
        assertEquals("= Instrument cluster mileage: hidden", out[7])
        // Other readings, and A6 bytes that aren't the standard odometer request, stay as they are.
        assertEquals(log[8], out[8])
        assertEquals(log[9], out[9])
        assertEquals(VinPrivacy.scrubLog(log, VinPrivacy.Mode.HIDDEN)[0], out[0])
        assertTrue(VinPrivacy.scrubLog(log, VinPrivacy.Mode.FULL) == log)
    }
}
