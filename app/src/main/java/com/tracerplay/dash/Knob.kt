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
    data class Action(val state: AirPlayKnobState, val holdMillis: Long = 0, val sendOnDown: Boolean = false)

    private const val LONG_SELECT_MILLIS = 900L
    const val NUDGE = 127

    fun map(name: String?, mode: String?): List<Action> {
        val long = mode == "LONG"
        return when (name) {
            "TUNEUP", "NAV_PAN_UP", "PRESET_4" -> listOf(Action(AirPlayKnobState(y = -NUDGE), sendOnDown = true))
            "TUNEDOWN", "NAV_PAN_DOWN", "PRESET_5" -> listOf(Action(AirPlayKnobState(y = NUDGE), sendOnDown = true))
            "SEEKLEFT", "NAV_PAN_LEFT", "PRESET_2" -> listOf(Action(AirPlayKnobState(x = -NUDGE), sendOnDown = true))
            "SEEKRIGHT", "NAV_PAN_RIGHT", "PRESET_3" -> listOf(Action(AirPlayKnobState(x = NUDGE), sendOnDown = true))
            "NAV_ZOOM_OUT" -> listOf(Action(AirPlayKnobState(wheel = -1)))
            "NAV_ZOOM_IN" -> listOf(Action(AirPlayKnobState(wheel = 1)))
            "OK", "NAV_CENTER_LOCATION", "PRESET_1" ->
                listOf(Action(AirPlayKnobState(select = true), if (long) LONG_SELECT_MILLIS else 0, sendOnDown = true))
            "CUSTOM_BUTTON", "SEARCH", "PRESET_0" ->
                listOf(Action(if (long) AirPlayKnobState(home = true) else AirPlayKnobState(back = true)))
            else -> emptyList()
        }
    }

    private val dispatcher = KnobDispatcher { state, momentary ->
        CarPlayHostIntegration.sendKnob(state, momentary = momentary)
    }

    /** A new dash session or video stop: release anything still held. */
    fun reset() = dispatcher.reset()

    /** OnButtonEvent. True if the edge was sent to CarPlay; Back is left to OnButtonPress. */
    fun edge(name: String, down: Boolean, log: (String) -> Unit): Boolean = dispatcher.edge(name, down, log)

    /** Sends [name]'s actions to the running CarPlay session (any thread); false if unmapped or no session. */
    fun dispatch(name: String, mode: String, log: (String) -> Unit): Boolean = dispatcher.dispatch(name, mode, log)
}

/** Per-session button edge/press state machine; instantiated directly in unit tests. */
internal class KnobDispatcher(private val sender: (AirPlayKnobState, Boolean) -> Boolean) {
    private data class EdgeState(var sentAtDown: Boolean, var held: AirPlayKnobState?)

    // Insertion-ordered so releasing an older button restores the most recently still-held button.
    private val edges = LinkedHashMap<String, EdgeState>()
    private val releaser = Executors.newSingleThreadScheduledExecutor { Thread(it, "dash-knob").apply { isDaemon = true } }

    @Synchronized fun reset() {
        if (edges.values.any { it.held != null }) sender(AirPlayKnobState(), false)
        edges.clear()
    }

    @Synchronized fun edge(name: String, down: Boolean, log: (String) -> Unit): Boolean {
        val action = Knob.map(name, "SHORT").singleOrNull() ?: return false
        if (!action.sendOnDown) return false
        if (!down) {
            val entry = edges[name] ?: return false
            if (entry.held == null) return false
            edges.remove(name)
            if (entry.sentAtDown) {
                edges[name] = entry.copy(held = null)
            }
            val next = latestHeld() ?: AirPlayKnobState()
            val sent = sender(next, false)
            log("dash button $name up -> knob ${if (next == AirPlayKnobState()) "released" else "$next restored"} sent=$sent")
            return sent
        }
        val sent = sender(action.state, false)
        if (sent) {
            edges.remove(name)
            edges[name] = EdgeState(sentAtDown = true, held = action.state)
        }
        log("dash button $name down -> knob ${action.state} held sent=$sent")
        return sent
    }

    @Synchronized fun dispatch(name: String, mode: String, log: (String) -> Unit): Boolean {
        val entry = edges[name]
        if (entry != null) {
            if (entry.sentAtDown) {
                if (mode != "LONG" && entry.held != null) {
                    edges.remove(name)
                    sender(latestHeld() ?: AirPlayKnobState(), false)
                } else {
                    entry.sentAtDown = false
                }
                log("dash button $name ($mode): sent at button down")
                return true
            }
            // A prior LONG press lost its BUTTONUP and now a fresh SHORT arrived: clear the orphan hold.
            if (mode != "LONG" && entry.held != null) {
                edges.remove(name)
                sender(latestHeld() ?: AirPlayKnobState(), false)
            }
        }
        val actions = Knob.map(name, mode)
        if (actions.isEmpty()) {
            log("dash button $name ($mode): not mapped")
            return false
        }
        var sent = true
        for (action in actions) {
            sent = if (action.holdMillis > 0) {
                val down = sender(action.state, false)
                releaser.schedule({ synchronized(this) { sender(latestHeld() ?: AirPlayKnobState(), false) } },
                    action.holdMillis, TimeUnit.MILLISECONDS)
                down
            } else {
                sender(action.state, true)
            } && sent
        }
        log("dash button $name ($mode) -> knob ${actions.joinToString { it.state.toString() }} sent=$sent")
        return sent
    }

    private fun latestHeld(): AirPlayKnobState? = edges.values.lastOrNull { it.held != null }?.held
}
