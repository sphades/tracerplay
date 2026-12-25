package com.tracerplay.dash

import com.shilapi.xcertplay.airplay.AirPlayKnobState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class KnobTest {
    private val sent = mutableListOf<Pair<AirPlayKnobState, Boolean>>()
    private var nextResult = true
    private lateinit var knob: KnobDispatcher

    @Before fun setup() {
        sent.clear()
        nextResult = true
        knob = KnobDispatcher { state, momentary ->
            sent += state to momentary
            nextResult
        }
    }

    @Test fun arrowDownHoldsUntilUpAndSkipsFollowupPress() {
        assertTrue(knob.edge("PRESET_3", down = true) {})
        assertEquals(listOf(AirPlayKnobState(x = Knob.NUDGE) to false), sent)

        assertTrue(knob.edge("PRESET_3", down = false) {})
        assertEquals(AirPlayKnobState() to false, sent.last())
        assertEquals(2, sent.size)

        assertTrue(knob.dispatch("PRESET_3", "SHORT") {})
        assertEquals(2, sent.size)
    }

    @Test fun backIsLeftToOnButtonPress() {
        assertFalse(knob.edge("PRESET_0", down = true) {})
        assertFalse(knob.edge("PRESET_0", down = false) {})
        assertTrue(sent.isEmpty())

        assertTrue(knob.dispatch("PRESET_0", "SHORT") {})
        assertEquals(listOf(AirPlayKnobState(back = true) to true), sent)
    }

    @Test fun failedEdgeDownDoesNotSuppressFollowupPressOrLeaveHeld() {
        nextResult = false
        assertFalse(knob.edge("PRESET_1", down = true) {})
        assertEquals(1, sent.size)

        nextResult = true
        assertFalse(knob.edge("PRESET_1", down = false) {})
        assertEquals(1, sent.size)

        assertTrue(knob.dispatch("PRESET_1", "SHORT") {})
        assertEquals(AirPlayKnobState(select = true) to true, sent.last())
    }

    @Test fun shortDispatchReleasesHeldButtonIfUpWasLost() {
        assertTrue(knob.edge("PRESET_2", down = true) {})
        assertTrue(knob.dispatch("PRESET_2", "SHORT") {})
        assertEquals(
            listOf(
                AirPlayKnobState(x = -Knob.NUDGE) to false,
                AirPlayKnobState() to false,
            ),
            sent,
        )
    }

    @Test fun longDispatchDoesNotReleasePrematurelyAndLaterShortClearsOrphan() {
        assertTrue(knob.edge("PRESET_1", down = true) {})
        assertTrue(knob.dispatch("PRESET_1", "LONG") {})
        assertEquals(1, sent.size)

        // Lost BUTTONUP followed by a fresh SHORT clears the orphan hold and sends the short select.
        assertTrue(knob.dispatch("PRESET_1", "SHORT") {})
        assertEquals(
            listOf(
                AirPlayKnobState(select = true) to false,
                AirPlayKnobState() to false,
                AirPlayKnobState(select = true) to true,
            ),
            sent,
        )
    }

    @Test fun releasingOlderButtonRestoresNewerHeldButton() {
        assertTrue(knob.edge("PRESET_2", down = true) {})
        assertTrue(knob.edge("PRESET_3", down = true) {})
        assertTrue(knob.edge("PRESET_2", down = false) {})
        assertEquals(AirPlayKnobState(x = Knob.NUDGE) to false, sent.last())

        assertTrue(knob.edge("PRESET_3", down = false) {})
        assertEquals(AirPlayKnobState() to false, sent.last())
    }

    @Test fun resetReleasesHeldButton() {
        assertTrue(knob.edge("PRESET_4", down = true) {})
        knob.reset()
        assertEquals(
            listOf(
                AirPlayKnobState(y = -Knob.NUDGE) to false,
                AirPlayKnobState() to false,
            ),
            sent,
        )
        assertFalse(knob.edge("PRESET_4", down = false) {})
    }
}
