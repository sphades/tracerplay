package com.tracerplay.bike

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JoinPolicyTest {
    private val remembered = JoinWay("LB#1234", false, "aa:bb:cc:dd:ee:ff")

    private fun inputs(
        screenOff: Boolean = false, power: Boolean = false, password: String = "pw", sdk: Boolean = true,
        remembered: JoinWay? = this.remembered, scan: Scan = Scan.Unknown, name: String? = null, saved: String = "",
        onScan: () -> Unit = {},
    ) = JoinPolicy.Inputs(screenOff, power, password, sdk, remembered, { onScan(); scan }, name, saved)

    // screen-off start fix: the screen-off gate used to wait forever
    @Test fun screenOffWithPowerAndARememberedAccessPointAsksForItWithoutScanning() {
        var scanned = false
        val move = JoinPolicy.decide(inputs(screenOff = true, power = true, onScan = { scanned = true }))
        assertEquals(JoinPolicy.Move.AskRemembered(remembered), move)
        assertFalse("the scan cache is stale with the screen off", scanned)
    }

    @Test fun screenOffWithoutPowerWaits() =
        assertEquals(JoinPolicy.Move.WaitScreenOff, JoinPolicy.decide(inputs(screenOff = true, power = false)))

    @Test fun screenOffWithNothingRememberedWaits() =
        assertEquals(JoinPolicy.Move.WaitScreenOff, JoinPolicy.decide(inputs(screenOff = true, power = true, remembered = null)))

    @Test fun screenOffWithoutAPasswordIsTheManualJoinCase() =
        assertEquals(JoinPolicy.Move.WaitForManualJoin(needsPassword = true), JoinPolicy.decide(inputs(screenOff = true, password = "")))

    @Test fun noPasswordAsksTheRiderToJoinInAndroidSettings() =
        assertEquals(JoinPolicy.Move.WaitForManualJoin(true), JoinPolicy.decide(inputs(password = "")))

    @Test fun anAndroidWithoutSpecifiersAsksForAManualJoin() =
        assertEquals(JoinPolicy.Move.WaitForManualJoin(false), JoinPolicy.decide(inputs(sdk = false)))

    @Test fun aBikeNotInRangeIsWaitedForWithoutAsking() =
        assertEquals(JoinPolicy.Move.WaitOutOfRange, JoinPolicy.decide(inputs(scan = Scan.NotInRange)))

    @Test fun aScanThatCannotTellStillAsks() =
        assertTrue(JoinPolicy.decide(inputs(scan = Scan.Unknown)) is JoinPolicy.Move.Ask)

    // way order
    @Test fun theRememberedAccessPointIsFirstAndASightedOneNext() {
        val ways = JoinPolicy.ways(remembered, Scan.Seen("LB#1234", "11:22:33:44:55:66"), null, "")
        assertEquals(remembered, ways[0])
        assertEquals(JoinWay("LB#1234", false, "11:22:33:44:55:66"), ways[1])
    }

    @Test fun aSightingOfTheRememberedAccessPointIsNotAskedTwice() =
        assertEquals(1, JoinPolicy.ways(remembered, Scan.Seen("LB#1234", remembered.bssid), null, "").count { it.bssid != null })

    @Test fun theWayThatWorkedLastTimeComesFirstAmongTheDialogWays() {
        val ways = JoinPolicy.ways(null, null, "LB#1234", "|true")
        assertEquals(JoinWay(null, true), ways.first())
        assertEquals(setOf("LB#1234|false", "|false", "LB#1234|true", "|true"), ways.map { it.key() }.toSet())
    }

    // back-off
    @Test fun theWaitAfterFailedRoundsGrowsAndIsCapped() {
        assertEquals(listOf(15_000L, 30_000L, 60_000L, 120_000L, 120_000L), (1..5).map { JoinPolicy.retryDelayMillis(it) })
    }

    @Test fun joiningResetsTheBackoffSoALossRetriesAtFifteenSeconds() {
        val b = JoinBackoff()
        b.failed(); b.failed(); assertEquals(60_000L, b.failed())
        b.reset()
        assertEquals(15_000L, b.failed())
    }

    // finding the dash
    @Test fun dashAddressesAreTriedInOrderWithoutDuplicatesOrLoopback() {
        val c = JoinPolicy.dashCandidates("", "10.0.0.5", "192.168.0.1", "127.0.0.1").map { it.first }
        assertEquals(listOf("10.0.0.5", "192.168.0.1"), c)
        assertEquals("192.168.0.1", JoinPolicy.dashCandidates("", "", null, null).single().first)
        assertEquals("10.1.1.1", JoinPolicy.dashCandidates("10.1.1.1", "", "9.9.9.9", null).first().first)
    }

    // ssidOf fallback: the matcher it feeds
    @Test fun theBikeIsRecognisedByThePrefixOrTheConfiguredName() {
        assertTrue(JoinPolicy.isBikeSsid("LB#7f3a", null))
        assertTrue(JoinPolicy.isBikeSsid("MyHomeWifi", "MyHomeWifi"))
        assertFalse(JoinPolicy.isBikeSsid("MyHomeWifi", null))
        assertFalse(JoinPolicy.isBikeSsid(null, "x"))
    }

    @Test fun aRememberedAccessPointNeedsBothHalves() {
        assertNull(JoinPolicy.remembered("LB#1|", false)); assertNull(JoinPolicy.remembered("", false))
        assertEquals(JoinWay("LB#1", true, "aa"), JoinPolicy.remembered("LB#1|aa", true))
    }

    // idle backoff
    @Test fun screenOffWaitBacksOffWhenUnpluggedOrPastHurry() {
        assertEquals(60_000L, JoinPolicy.waitMillis(JoinPolicy.Move.WaitScreenOff, hurrying = false, externalPower = false))
        assertEquals(60_000L, JoinPolicy.waitMillis(JoinPolicy.Move.WaitScreenOff, hurrying = true, externalPower = false))
        assertEquals(3_000L, JoinPolicy.waitMillis(JoinPolicy.Move.WaitScreenOff, hurrying = true, externalPower = true))
        assertEquals(30_000L, JoinPolicy.waitMillis(JoinPolicy.Move.WaitScreenOff, hurrying = false, externalPower = true))
    }

    @Test fun manualJoinAndOutOfRangeBackOffAfterHurryWindow() {
        assertEquals(5_000L, JoinPolicy.waitMillis(JoinPolicy.Move.WaitForManualJoin(false), hurrying = true, externalPower = false))
        assertEquals(30_000L, JoinPolicy.waitMillis(JoinPolicy.Move.WaitForManualJoin(false), hurrying = false, externalPower = false))
        assertEquals(3_000L, JoinPolicy.waitMillis(JoinPolicy.Move.WaitOutOfRange, hurrying = true, externalPower = false))
        assertEquals(30_000L, JoinPolicy.waitMillis(JoinPolicy.Move.WaitOutOfRange, hurrying = false, externalPower = false))
    }
}
