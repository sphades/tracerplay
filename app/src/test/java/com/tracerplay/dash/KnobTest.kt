package com.tracerplay.dash

import com.shilapi.xcertplay.CarPlayHostIntegration
import com.shilapi.xcertplay.airplay.AirPlayKnobState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class KnobTest {
    private val sent = mutableListOf<Pair<AirPlayKnobState, Boolean>>()
    private var nextResult = true

    @Before fun setup() {
        sent.clear()
        nextResult = true
        Knob.reset()
        Knob.sender = { state, momentary ->
            sent += state to momentary
            nextResult
        }
    }

    @After fun teardown() {
        Knob.sender = { _, _ -> false }
        Knob.reset()
        Knob.sender = { state, momentary -> CarPlayHostIntegration.sendKnob(state, momentary = momentary) }
    }

    @Test fun arrowDownHoldsUntilUpAndSkipsFollowupPress() {
        assertTrue(Knob.edge("PRESET_3", down = true) {})
        assertEquals(listOf(AirPlayKnobState(x = Knob.NUDGE) to false), sent)

        assertTrue(Knob.edge("PRESET_3", down = false) {})
        assertEquals(AirPlayKnobState() to false, sent.last())
        assertEquals(2, sent.size)

        assertTrue(Knob.dispatch("PRESET_3", "SHORT") {})
        assertEquals(2, sent.size)
    }

    @Test fun backIsLeftToOnButtonPress() {
        assertFalse(Knob.edge("PRESET_0", down = true) {})
        assertFalse(Knob.edge("PRESET_0", down = false) {})
        assertTrue(sent.isEmpty())

        assertTrue(Knob.dispatch("PRESET_0", "SHORT") {})
        assertEquals(listOf(AirPlayKnobState(back = true) to true), sent)
    }

    @Test fun failedEdgeDownDoesNotSuppressFollowupPressOrLeaveHeld() {
        nextResult = false
        assertFalse(Knob.edge("PRESET_1", down = true) {})
        assertEquals(1, sent.size)

        nextResult = true
        assertFalse(Knob.edge("PRESET_1", down = false) {})
        assertEquals(1, sent.size)

        assertTrue(Knob.dispatch("PRESET_1", "SHORT") {})
        assertEquals(AirPlayKnobState(select = true) to true, sent.last())
    }

    @Test fun shortDispatchReleasesHeldButtonIfUpWasLost() {
        assertTrue(Knob.edge("PRESET_2", down = true) {})
        assertTrue(Knob.dispatch("PRESET_2", "SHORT") {})
        assertEquals(
            listOf(
                AirPlayKnobState(x = -Knob.NUDGE) to false,
                AirPlayKnobState() to false,
            ),
            sent,
        )
    }

    @Test fun longDispatchDoesNotReleasePrematurely() {
        assertTrue(Knob.edge("PRESET_1", down = true) {})
        assertTrue(Knob.dispatch("PRESET_1", "LONG") {})
        assertEquals(1, sent.size)

        assertTrue(Knob.edge("PRESET_1", down = false) {})
        assertEquals(AirPlayKnobState() to false, sent.last())
    }

    @Test fun resetReleasesHeldButton() {
        assertTrue(Knob.edge("PRESET_4", down = true) {})
        Knob.reset()
        assertEquals(
            listOf(
                AirPlayKnobState(y = -Knob.NUDGE) to false,
                AirPlayKnobState() to false,
            ),
            sent,
        )
        assertFalse(Knob.edge("PRESET_4", down = false) {})
    }
}
