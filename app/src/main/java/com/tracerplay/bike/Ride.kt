package com.tracerplay.bike

/**
 * The ride as one state machine: pure, no Android, no clocks, no threads. [Ride.reduce] takes the
 * current [RideState] and one [RideEvent] and returns the next state plus the [RideEffect]s for the
 * Android adapters ([RideController]) to carry out. Timers are effects ([RideEffect.SetTimer]) that
 * come back as [RideEvent.Timer], so every scenario below runs in a JVM test with no waiting.
 *
 * Phases (what the rider sees):
 * - [Phase.Off]        the link is not running: before the first start, or after the rider's Stop.
 * - [Phase.Joining]    looking for / joining the bike's Wi-Fi (LinkBox, `LB#...`).
 * - [Phase.Dialling]   on the bike's Wi-Fi, looking for the dash's TCP port, or the dash session is
 *                      starting / redialling after it ended.
 * - [Phase.Registered] the dash accepted the app (SDL registered). CarPlay is started here.
 * - [Phase.Streaming]  the dash is showing the video.
 * - [Phase.Stopping]   the bike is off: CarPlay is being stopped. Ends on [RideEvent.CarPlayStopped]
 *                      (or [Ride.STOP_TIMEOUT_MILLIS], so a lost callback cannot wedge the ride).
 *
 * Hard-won rules kept from the old app:
 * - The bike's Wi-Fi going away stops CarPlay at once, with no grace. The SDL socket usually closes
 *   BEFORE Android reports the network lost, so [RideEvent.DashEnded] carries `networkGone`, read by
 *   the adapter at that instant (before it tears anything down); a late [RideEvent.WifiLost] after
 *   the grace started still stops at once.
 * - Any other dash loss (session ended, a redial) and power loss (charger unplugged = ignition off)
 *   get a [Ride.GRACE_MILLIS] grace, so a redial or a brief power blip does not end CarPlay. Only
 *   the dash coming back / power coming back inside the grace cancels it.
 * - Rider Stop is a deliberate opt-out: nothing but an explicit rider Start brings the ride back.
 *   Boot, power, Wi-Fi and the dash never override it.
 * - CarPlay is started only when the ride is "armed" (the dash registered the first time), and then
 *   retried every [Ride.CARPLAY_RETRY_MILLIS] while armed (the iPhone may not have answered).
 */
enum class Phase { Off, Joining, Dialling, Registered, Streaming, Stopping }

/** An Android `Network` as the machine sees it: opaque, compared by equality. */
@JvmInline
value class NetRef(val raw: Any)

data class RideState(
    val phase: Phase = Phase.Off,
    /** The rider pressed Stop; persisted. Only [RideEvent.RiderStart] clears it. */
    val riderStopped: Boolean = false,
    /** The rider pressed Start once and has not stopped since; persisted. Boot restarts the ride only if set. */
    val autoStart: Boolean = false,
    /** The bike's Wi-Fi network the phone is on, if any. */
    val network: NetRef? = null,
    /** The dash address that answered, remembered once the session registers. */
    val host: String? = null,
    /** The SDL session is registered with the dash. */
    val dashUp: Boolean = false,
    /**
     * That session runs over the USB cable, not the bike's Wi-Fi. The cable wins: the dash service
     * takes it whenever it is plugged in, and the bike's Wi-Fi coming or going does not matter meanwhile.
     */
    val cable: Boolean = false,
    /** The dash registered and CarPlay is wanted until the bike goes off. */
    val armed: Boolean = false,
    /** A [Ride.GRACE_MILLIS] countdown to bike-off is running. */
    val graceRunning: Boolean = false,
    /** The dash (re)registered while stopping: arm and start CarPlay as soon as the stop completes. */
    val armAfterStop: Boolean = false,
)

sealed interface RideEvent {
    /** The rider pressed Start (auto = false) on the screen. */
    data object RiderStart : RideEvent
    /** The rider pressed Stop. */
    data object RiderStop : RideEvent
    /** The phone booted or the app was updated (or the service restarted with no intent). */
    data object Boot : RideEvent

    /** The charger / the bike's USB power came on (ignition). */
    data object PowerIn : RideEvent
    /** The charger went (ignition off, or the cable). */
    data object PowerOut : RideEvent
    /** The screen turned off. */
    data object ScreenOff : RideEvent
    /** The screen turned on or unlocked. */
    data object ScreenOn : RideEvent

    /** The phone is on the bike's Wi-Fi [net] (joined by itself, by suggestion, or by request). */
    data class WifiFound(val net: NetRef) : RideEvent
    /** Android reports the bike's Wi-Fi [net] gone. */
    data class WifiLost(val net: NetRef) : RideEvent
    /** The dash answers on [host]:[port] over [net]. */
    data class DashReachable(val net: NetRef, val host: String, val port: Int) : RideEvent

    data class DashRegistered(val cable: Boolean = false) : RideEvent
    data object DashStreaming : RideEvent
    /** The dash left the app (its own screen): video stopped, session still up. */
    data object DashVideoStopped : RideEvent
    /** The SDL session ended. [networkGone] is whether the bike's network was already gone at that instant. */
    data class DashEnded(val reason: String, val networkGone: Boolean) : RideEvent

    data object CarPlayStopped : RideEvent
    data class Timer(val id: TimerId) : RideEvent
}

enum class TimerId { Grace, Redial, CarPlayRetry, StopTimeout }

sealed interface RideEffect {
    data object StartWifi : RideEffect
    data object StopWifi : RideEffect
    /** Look for the bike's Wi-Fi now; [hurry] re-arms the fast retry and wake-lock window (ignition/cable). */
    data class RetryWifiNow(val hurry: Boolean = true) : RideEffect
    /** Probe the dash's address over [net] until it answers (then [RideEvent.DashReachable]). */
    data class Dial(val net: NetRef) : RideEffect

    data class DashStart(val net: NetRef, val host: String, val port: Int) : RideEffect
    data object DashStop : RideEffect

    /** Start CarPlay with the last iPhone unless it already runs (idempotent). */
    data object StartCarPlay : RideEffect
    data object StopCarPlay : RideEffect

    data object AcquireWake : RideEffect
    data object ReleaseWake : RideEffect
    /** Turn the screen back on now, off the main thread. */
    data object WakeScreen : RideEffect

    data class SetTimer(val id: TimerId, val millis: Long) : RideEffect
    data class CancelTimer(val id: TimerId) : RideEffect
    data class Persist(val riderStopped: Boolean, val autoStart: Boolean) : RideEffect
    /** Remember [host] as the address that registered. */
    data class NoteWorked(val host: String) : RideEffect
    data class Note(val text: String) : RideEffect
}

data class Transition(val state: RideState, val effects: List<RideEffect>)

object Ride {
    const val GRACE_MILLIS = 20_000L
    const val REDIAL_MILLIS = 3_000L
    const val CARPLAY_RETRY_MILLIS = 10_000L
    const val STOP_TIMEOUT_MILLIS = 10_000L

    fun initial(autoStart: Boolean, riderStopped: Boolean) = RideState(autoStart = autoStart, riderStopped = riderStopped)

    fun reduce(s: RideState, e: RideEvent): Transition = Step(s).apply { handle(e) }.done()

    private class Step(var s: RideState) {
        val fx = mutableListOf<RideEffect>()
        fun done() = Transition(s, fx)
        fun note(t: String) { fx += RideEffect.Note(t) }
        fun set(f: RideState.() -> RideState) { s = s.f() }

        fun handle(e: RideEvent) {
            when (e) {
                RideEvent.RiderStart -> riderStart()
                RideEvent.RiderStop -> riderStop()
                RideEvent.Boot ->
                    if (s.phase != Phase.Off) Unit
                    else if (s.autoStart && !s.riderStopped) begin("boot")
                    else note("boot: the ride is not started (${if (s.riderStopped) "the rider stopped it" else "never started"})")
                RideEvent.PowerIn -> powerIn()
                RideEvent.PowerOut -> powerOut()
                RideEvent.ScreenOff -> if (s.dashUp) fx += RideEffect.WakeScreen
                RideEvent.ScreenOn -> if (s.phase == Phase.Joining) fx += RideEffect.RetryWifiNow(hurry = false)
                is RideEvent.WifiFound -> wifiFound(e.net)
                is RideEvent.WifiLost -> when {
                    e.net != s.network -> Unit
                    s.cable -> set { copy(network = null) } // the dash is on the cable; only forget the network
                    else -> bikeWifiGone("the bike's Wi-Fi went away")
                }
                is RideEvent.DashReachable -> dashReachable(e)
                is RideEvent.DashRegistered -> dashRegistered(e.cable)
                RideEvent.DashStreaming -> if (s.phase == Phase.Registered) set { copy(phase = Phase.Streaming) }
                RideEvent.DashVideoStopped -> if (s.phase == Phase.Streaming) set { copy(phase = Phase.Registered) }
                is RideEvent.DashEnded -> dashEnded(e)
                RideEvent.CarPlayStopped -> carPlayStopped()
                is RideEvent.Timer -> timer(e.id)
            }
        }

        // ---- start / stop by the rider ----

        fun begin(why: String) {
            note("ride: starting ($why)")
            set { copy(phase = Phase.Joining) }
            fx += RideEffect.StartWifi
        }

        fun riderStart() {
            // An explicit Start clears the opt-out; a running ride is left alone (idempotent).
            set { copy(riderStopped = false, autoStart = true) }
            fx += RideEffect.Persist(riderStopped = false, autoStart = true)
            if (s.phase == Phase.Off) begin("rider Start")
        }

        fun riderStop() {
            // Deliberate opt-out: nothing automatic brings it back. CarPlay itself is left alone, as in
            // the old app (the rider's Stop ends the bike link, not their CarPlay session).
            note("ride: stopped by the rider -- it stays stopped until Start")
            fx += listOf(
                RideEffect.StopWifi, RideEffect.DashStop, RideEffect.ReleaseWake,
                RideEffect.CancelTimer(TimerId.Grace), RideEffect.CancelTimer(TimerId.Redial),
                RideEffect.CancelTimer(TimerId.CarPlayRetry), RideEffect.CancelTimer(TimerId.StopTimeout),
                RideEffect.Persist(riderStopped = true, autoStart = false),
            )
            s = RideState(riderStopped = true, autoStart = false)
        }

        // ---- power ----

        fun powerIn() {
            when {
                s.phase == Phase.Off -> {
                    // Heals a service that is up but idle; the rider's Stop still wins.
                    if (s.autoStart && !s.riderStopped) begin("power came on")
                }
                s.graceRunning -> {
                    fx += RideEffect.CancelTimer(TimerId.Grace)
                    set { copy(graceRunning = false) }
                    note("bike off check: power is back within the grace -- CarPlay stays")
                }
                s.dashUp && !s.armed && s.phase == Phase.Stopping -> {
                    set { copy(armAfterStop = true) }
                    note("power is back while stopping: CarPlay starts again once it has stopped")
                }
                s.dashUp && !s.armed -> {
                    note("bike off check: power is back and the dash never left -- armed again")
                    arm()
                }
                s.phase == Phase.Joining -> fx += RideEffect.RetryWifiNow(hurry = true)
            }
        }

        fun powerOut() {
            if (!s.armed || s.graceRunning) return
            set { copy(graceRunning = true) }
            note("bike off check: the phone's charger was unplugged -- stopping CarPlay in ${Ride.GRACE_MILLIS / 1000} s unless it comes back")
            fx += RideEffect.SetTimer(TimerId.Grace, Ride.GRACE_MILLIS)
        }

        // ---- the bike's Wi-Fi and the dash ----

        fun wifiFound(net: NetRef) {
            when (s.phase) {
                Phase.Joining -> {
                    set { copy(network = net, phase = Phase.Dialling) }
                    fx += RideEffect.Dial(net)
                }
                // Dialled once CarPlay has stopped, or once the cable comes out.
                Phase.Stopping, Phase.Registered, Phase.Streaming -> if (s.network == null) set { copy(network = net) }
                else -> Unit
            }
        }

        fun dashReachable(e: RideEvent.DashReachable) {
            if (s.phase != Phase.Dialling || e.net != s.network || s.dashUp) return
            set { copy(host = e.host) }
            fx += RideEffect.DashStart(e.net, e.host, e.port)
        }

        fun dashRegistered(cable: Boolean) {
            // Already up: the dash service moved the session to (or off) the cable without a gap.
            if (s.dashUp) return set { copy(cable = cable) }
            when (s.phase) {
                // Over the cable the dash comes without a dial, so it is taken while still joining Wi-Fi.
                Phase.Dialling, Phase.Joining.takeIf { cable } -> {
                    if (cable) note("dash: on the USB cable")
                    set { copy(phase = Phase.Registered, dashUp = true, cable = cable) }
                    registeredCommon()
                    // Back within the grace of a dash loss: CarPlay stays, nothing restarts.
                    if (s.graceRunning) {
                        fx += RideEffect.CancelTimer(TimerId.Grace)
                        set { copy(graceRunning = false) }
                        note("bike off check: the dash is back within the grace -- CarPlay stays")
                    }
                    if (!s.armed) arm()
                }
                Phase.Stopping -> {
                    set { copy(dashUp = true, cable = cable, armAfterStop = true) }
                    registeredCommon()
                }
                else -> Unit
            }
        }

        fun registeredCommon() {
            // The screen must stay on while the dash is connected (the 7T stops drawing with it off).
            fx += RideEffect.AcquireWake
            fx += RideEffect.CancelTimer(TimerId.Redial)
            s.host?.let { fx += RideEffect.NoteWorked(it) }
        }

        /** The bike is on: CarPlay starts, and is retried while it does not run. */
        fun arm() {
            set { copy(armed = true, armAfterStop = false) }
            note("bike on: starting CarPlay")
            fx += RideEffect.StartCarPlay
            fx += RideEffect.SetTimer(TimerId.CarPlayRetry, Ride.CARPLAY_RETRY_MILLIS)
        }

        fun dashEnded(e: RideEvent.DashEnded) {
            if (s.phase == Phase.Off || s.phase == Phase.Joining) return
            // The session often ends before Android reports the network lost; the adapter read it
            // before tearing down, so this stops at once instead of waiting out the grace.
            val cable = s.cable
            if (e.networkGone && !cable) return bikeWifiGone("the dash session ended (${e.reason}) and the bike's Wi-Fi is gone")
            set { copy(dashUp = false, cable = false) }
            fx += RideEffect.DashStop
            fx += RideEffect.ReleaseWake
            val net = s.network
            if (s.phase != Phase.Stopping) set { copy(phase = if (cable && net == null) Phase.Joining else Phase.Dialling) }
            // The cable came out: back to the bike's Wi-Fi at once, joined already or not.
            if (cable && s.phase == Phase.Dialling && net != null) fx += RideEffect.Dial(net)
            if (cable && s.phase == Phase.Joining) fx += RideEffect.RetryWifiNow(hurry = true)
            if (s.armed && !s.graceRunning) {
                set { copy(graceRunning = true) }
                note("bike off check: the dash went (${e.reason}) -- stopping CarPlay in ${Ride.GRACE_MILLIS / 1000} s unless it comes back")
                fx += RideEffect.SetTimer(TimerId.Grace, Ride.GRACE_MILLIS)
            }
            // Dial again on the same network (RabiDash's redial) instead of giving up.
            fx += RideEffect.SetTimer(TimerId.Redial, Ride.REDIAL_MILLIS)
        }

        /** The bike is off: no grace. Stop the dash, and CarPlay if the ride had started it. */
        fun bikeWifiGone(why: String) {
            fx += listOf(
                RideEffect.DashStop, RideEffect.ReleaseWake,
                RideEffect.CancelTimer(TimerId.Grace), RideEffect.CancelTimer(TimerId.Redial),
                RideEffect.CancelTimer(TimerId.CarPlayRetry),
            )
            val wasArmed = s.armed
            set { copy(network = null, host = null, dashUp = false, cable = false, armed = false, graceRunning = false, armAfterStop = false) }
            when {
                s.phase == Phase.Stopping -> Unit // a stop is already in flight
                wasArmed -> stopCarPlay("bike off: $why -- stopping CarPlay now")
                else -> set { copy(phase = Phase.Joining) }
            }
        }

        fun stopCarPlay(why: String) {
            note(why)
            set { copy(phase = Phase.Stopping) }
            fx += RideEffect.CancelTimer(TimerId.CarPlayRetry)
            fx += RideEffect.StopCarPlay
            fx += RideEffect.SetTimer(TimerId.StopTimeout, Ride.STOP_TIMEOUT_MILLIS)
        }

        fun carPlayStopped() {
            if (s.phase != Phase.Stopping) return
            fx += RideEffect.CancelTimer(TimerId.StopTimeout)
            val net = s.network
            when {
                s.dashUp && s.armAfterStop -> {
                    set { copy(phase = Phase.Registered) }
                    arm()
                }
                // The dash stayed up (power-lost grace): wait for power to come back to arm again.
                s.dashUp -> set { copy(phase = Phase.Registered) }
                net != null -> {
                    set { copy(phase = Phase.Dialling) }
                    fx += RideEffect.Dial(net)
                }
                else -> set { copy(phase = Phase.Joining) }
            }
        }

        fun timer(id: TimerId) {
            when (id) {
                TimerId.Grace -> if (s.graceRunning) {
                    set { copy(graceRunning = false, armed = false) }
                    stopCarPlay("bike off: the dash/power stayed gone for the grace -- stopping CarPlay")
                }
                TimerId.Redial -> {
                    val net = s.network
                    if (s.phase == Phase.Dialling && net != null && !s.dashUp) fx += RideEffect.Dial(net)
                }
                TimerId.CarPlayRetry -> if (s.armed) {
                    fx += RideEffect.StartCarPlay
                    fx += RideEffect.SetTimer(TimerId.CarPlayRetry, Ride.CARPLAY_RETRY_MILLIS)
                }
                TimerId.StopTimeout -> if (s.phase == Phase.Stopping) {
                    note("CarPlay did not report stopped in ${Ride.STOP_TIMEOUT_MILLIS / 1000} s -- carrying on")
                    carPlayStopped()
                }
            }
        }
    }
}
