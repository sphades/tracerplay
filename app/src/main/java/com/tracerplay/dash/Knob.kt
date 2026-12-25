package com.tracerplay.dash

import com.shilapi.xcertplay.CarPlayHostIntegration
import com.shilapi.xcertplay.airplay.AirPlayKnobState
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The dash's joystick and buttons -> CarPlay's knob. Ported from the old app's BikeKnob.
 *
 * Button names are the ones Pillion logged from the Yamaha CCU (`TUNEUP`, `TUNEDOWN`, `SEEKLEFT`,
 * `SEEKRIGHT`, `OK`, `CUSTOM_BUTTON`/`SEARCH`); the `NAV_*` names are SDL's navigation buttons, in case
 * a dash sends those instead. `PRESET_0..5` are Garmin Motorize's (and RabiDash's) names for the same
 * keys: 0 back, 1 enter, 2 left, 3 right, 4 up, 5 down. Arrows nudge the knob in their direction
 * (turning it instead walks the whole list in order, so on a row of icons Up went right on the ride of
 * 2026-12-01). A nudge is a full deflection of the knob's X/Y axes (-127..127, HID Y grows downwards);
 * +-1 was about 1 % of one and CarPlay ignored it. OK selects (long = long select); the back key is
 * Back (long = Home).
 *
 * Speed: OnButtonPress comes only after the rider lets go, so a dash that also sends OnButtonEvent gets
 * the arrows and OK at button down ([edge]) and holds them until the button comes up, so CarPlay
 * times a long select and a held direction itself. Back stays on OnButtonPress, which tells short from long.
 */
object Knob {
    /** One knob report. [holdMillis] > 0 holds it that long before releasing (a long select). */
    data class Action(val state: AirPlayKnobState, val holdMillis: Long = 0)

    private const val LONG_SELECT_MILLIS = 900L
    const val NUDGE = 127

    fun map(name: String?, mode: String?): List<Action> {
        val long = mode == "LONG"
        return when (name) {
            "TUNEUP", "NAV_PAN_UP", "PRESET_4" -> listOf(Action(AirPlayKnobState(y = -NUDGE)))
            "TUNEDOWN", "NAV_PAN_DOWN", "PRESET_5" -> listOf(Action(AirPlayKnobState(y = NUDGE)))
            "SEEKLEFT", "NAV_PAN_LEFT", "PRESET_2" -> listOf(Action(AirPlayKnobState(x = -NUDGE)))
            "SEEKRIGHT", "NAV_PAN_RIGHT", "PRESET_3" -> listOf(Action(AirPlayKnobState(x = NUDGE)))
            "NAV_ZOOM_OUT" -> listOf(Action(AirPlayKnobState(wheel = -1)))
            "NAV_ZOOM_IN" -> listOf(Action(AirPlayKnobState(wheel = 1)))
            "OK", "NAV_CENTER_LOCATION", "PRESET_1" ->
                listOf(Action(AirPlayKnobState(select = true), if (long) LONG_SELECT_MILLIS else 0))
            "CUSTOM_BUTTON", "SEARCH", "PRESET_0" ->
                listOf(Action(if (long) AirPlayKnobState(home = true) else AirPlayKnobState(back = true)))
            else -> emptyList()
        }
    }

    /** Test seam for sending knob reports; production uses [CarPlayHostIntegration.sendKnob]. */
    internal var sender: (AirPlayKnobState, Boolean) -> Boolean = { state, momentary ->
        CarPlayHostIntegration.sendKnob(state, momentary = momentary)
    }

    /** Arrows and OK sent at button down; their OnButtonPress is then only the end of the press. */
    private val sentAtDown = HashSet<String>()
    /** Arrows and OK the iPhone sees as held down, waiting for the button to come up. */
    private val held = HashSet<String>()

    /** A new dash session: nothing is down. */
    @Synchronized fun reset() {
        if (held.isNotEmpty()) sender(AirPlayKnobState(), false)
        sentAtDown.clear(); held.clear()
    }

    /**
     * OnButtonEvent. True if the edge was sent to CarPlay; Back is left to OnButtonPress. The knob stays
     * pushed (or select stays down) until the button comes up, so CarPlay sees a held direction as held.
     */
    @Synchronized fun edge(name: String, down: Boolean, log: (String) -> Unit): Boolean {
        val state = map(name, "SHORT").singleOrNull()?.state ?: return false
        if (!state.select && state.x == 0 && state.y == 0) return false
        if (!down) {
            if (!held.remove(name)) return false
            val sent = sender(AirPlayKnobState(), false)
            log("dash button $name up -> knob released sent=$sent")
            return sent
        }
        val sent = sender(state, false)
        if (sent) {
            sentAtDown += name
            held += name
        }
        log("dash button $name down -> knob $state held sent=$sent")
        return sent
    }

    // The release of a long select is timed here, never on the main looper.
    private val releaser = Executors.newSingleThreadScheduledExecutor { Thread(it, "dash-knob").apply { isDaemon = true } }

    /** Sends [name]'s actions to the running CarPlay session (any thread); false if unmapped or no session. */
    @Synchronized fun dispatch(name: String, mode: String, log: (String) -> Unit): Boolean {
        if (sentAtDown.remove(name)) {
            // A lost button up must not leave the knob pushed on the iPhone.
            if (mode != "LONG" && held.remove(name)) sender(AirPlayKnobState(), false)
            log("dash button $name ($mode): sent at button down")
            return true
        }
        val actions = map(name, mode)
        if (actions.isEmpty()) {
            log("dash button $name ($mode): not mapped")
            return false
        }
        var sent = true
        for (action in actions) {
            sent = if (action.holdMillis > 0) {
                val down = sender(action.state, false)
                releaser.schedule({ sender(AirPlayKnobState(), false) },
                    action.holdMillis, TimeUnit.MILLISECONDS)
                down
            } else {
                sender(action.state, true)
            } && sent
        }
        log("dash button $name ($mode) -> knob ${actions.joinToString { it.state.toString() }} sent=$sent")
        return sent
    }
}
