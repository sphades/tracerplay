package com.tracerplay.bike

import android.content.Context
import android.net.Network
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import com.shilapi.xcertplay.CarPlayHostIntegration
import com.tracerplay.CarPlay
import java.util.concurrent.CopyOnWriteArraySet

/** What the UI shows: the machine's phase and the latest "waiting for..." detail. */
data class RideStatus(val phase: Phase = Phase.Off, val detail: String = "")

/**
 * Runs [Ride] on its own thread ("ride", never the main thread) and carries out its effects. Every
 * event, timer, Wi-Fi callback and dash callback is posted onto that one thread, so the machine
 * never races itself. CarPlay calls go through the main looper (DiPlay's host expects it) and come
 * back as events.
 */
class RideController(
    private val context: Context,
    private val dash: DashLink,
    private val settings: BikeSettings = BikeSettings(context),
) {
    private val thread = HandlerThread("ride").apply { start() }
    val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    private var state = Ride.initial(autoStart = settings.autoStart, riderStopped = settings.riderStopped)
    @Volatile var status = RideStatus(); private set
    private val listeners = CopyOnWriteArraySet<(RideStatus) -> Unit>()
    private val timers = HashMap<TimerId, Runnable>()
    private var wakeLock: PowerManager.WakeLock? = null
    /** The dash session was started and not stopped by us: only then is its end news. */
    private var dashActive = false

    private val wifi = BikeWifi(context, handler, object : BikeWifi.Listener {
        override fun onFound(network: Network) = post(RideEvent.WifiFound(NetRef(network)))
        override fun onLost(network: Network) = post(RideEvent.WifiLost(NetRef(network)))
        override fun onReachable(network: Network, host: String, port: Int) = post(RideEvent.DashReachable(NetRef(network), host, port))
        override fun onProblem(message: String) { handler.post { setStatus(state.phase, message) } }
    })

    init {
        dash.listener = object : DashLink.Listener {
            override fun registered(cable: Boolean) = post(RideEvent.DashRegistered(cable))
            override fun streaming() = post(RideEvent.DashStreaming)
            override fun videoStopped() = post(RideEvent.DashVideoStopped)
            override fun ended(reason: String) {
                handler.post {
                    if (!dashActive) return@post // our own stop, or an end we already handled
                    dashActive = false
                    // Read before anything is torn down: the SDL socket usually closes before Android's onLost.
                    dispatch(RideEvent.DashEnded(reason, networkGone = wifi.networkGone()))
                }
            }
        }
    }

    fun addListener(l: (RideStatus) -> Unit) { listeners += l; l(status) }
    fun removeListener(l: (RideStatus) -> Unit) { listeners -= l }

    /** Any thread. */
    fun post(event: RideEvent) { handler.post { dispatch(event) } }

    fun shutdown() {
        handler.post {
            effect(RideEffect.StopWifi); effect(RideEffect.DashStop); effect(RideEffect.ReleaseWake)
            timers.keys.toList().forEach { effect(RideEffect.CancelTimer(it)) }
            thread.quitSafely()
        }
    }

    private fun dispatch(event: RideEvent) {
        val t = Ride.reduce(state, event)
        if (t.state != state || t.effects.isNotEmpty()) Log.i(TAG, "${event::class.simpleName}: ${state.phase} -> ${t.state.phase}")
        state = t.state
        t.effects.forEach(::effect)
        setStatus(state.phase, if (state.phase == status.phase) status.detail else "")
    }

    private fun setStatus(phase: Phase, detail: String) {
        val next = RideStatus(phase, detail)
        if (next == status) return
        status = next
        listeners.forEach { it(next) }
    }

    private fun effect(e: RideEffect) {
        when (e) {
            RideEffect.StartWifi -> wifi.start()
            RideEffect.StopWifi -> wifi.stop()
            is RideEffect.RetryWifiNow -> wifi.retryNow(hurry = e.hurry)
            is RideEffect.Dial -> wifi.dial(e.net.raw as Network)
            is RideEffect.DashStart -> { dashActive = true; dash.start(e.host, e.port, e.net.raw as Network) }
            RideEffect.DashStop -> if (dashActive) { dashActive = false; dash.stop() }
            RideEffect.StartCarPlay -> main.post { startCarPlay() }
            RideEffect.StopCarPlay -> main.post { stopCarPlay() }
            RideEffect.AcquireWake -> acquireWake()
            RideEffect.ReleaseWake -> releaseWake()
            RideEffect.WakeScreen -> wakeScreen("the screen went off while the dash is connected")
            is RideEffect.SetTimer -> setTimer(e.id, e.millis)
            is RideEffect.CancelTimer -> timers.remove(e.id)?.let(handler::removeCallbacks)
            is RideEffect.Persist -> { settings.riderStopped = e.riderStopped; settings.autoStart = e.autoStart }
            is RideEffect.NoteWorked -> settings.wifiLastHost = e.host
            is RideEffect.Note -> Log.i(TAG, e.text)
        }
    }

    private fun setTimer(id: TimerId, millis: Long) {
        timers.remove(id)?.let(handler::removeCallbacks)
        val r = Runnable { timers.remove(id); dispatch(RideEvent.Timer(id)) }
        timers[id] = r
        handler.postDelayed(r, millis)
    }

    // ---- CarPlay (main thread) ----

    private fun startCarPlay() {
        if (CarPlay.lastIphone(context) == null) {
            Log.i(TAG, "bike on: no iPhone chosen before -- choose it once in the app")
            return
        }
        if (CarPlay.live) return
        if (CarPlay.running() || CarPlayHostIntegration.hasSession()) {
            val waited = CarPlay.startingFor()
            if (waited < CARPLAY_STUCK_MILLIS) return // still connecting
            // Seen 2026-12-03: the iPhone joined Wi-Fi Direct but AirPlay never started; DiPlay waits for good.
            Log.w(TAG, "bike on: CarPlay has shown no picture for ${waited / 1000} s -- restarting it")
            CarPlay.stop { main.post { runCatching { CarPlay.start(context) }.onFailure { Log.e(TAG, "CarPlay.start failed", it) } } }
            return
        }
        Log.i(TAG, "bike on: starting CarPlay with the last iPhone")
        runCatching { CarPlay.start(context) }.onFailure { Log.e(TAG, "CarPlay.start failed", it) }
    }

    private fun stopCarPlay() {
        if (!CarPlay.running()) return post(RideEvent.CarPlayStopped)
        runCatching { CarPlay.stop { post(RideEvent.CarPlayStopped) } }
            .onFailure { Log.e(TAG, "CarPlay.stop failed", it); post(RideEvent.CarPlayStopped) }
    }

    // ---- screen ----

    /**
     * While the dash is connected: keeps the phone's screen on, dimmed, and turns it on if it was off.
     * With the screen off the 7T stops its display signal and the picture freezes (ride of 2026-12-01).
     * The lock screen stays up, so a pocket cannot press anything. Released when the dash goes.
     */
    @Suppress("DEPRECATION")
    private fun acquireWake() {
        if (wakeLock?.isHeld == true) return
        val pm = context.getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "tracerplay:dash")
            .also { it.acquire() }
        Log.i(TAG, "keeping the screen on (dimmed, locked) while the dash is connected")
    }

    private fun releaseWake() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    /**
     * A short wake-up pulse turns the screen back on (the power key or an auto-lock turns it off
     * despite the dash wake lock); the dash wake lock keeps it on. Runs on the ride thread, so a
     * stuck main thread cannot hold it back.
     */
    @Suppress("DEPRECATION")
    private fun wakeScreen(why: String) {
        runCatching {
            val pm = context.getSystemService(PowerManager::class.java)
            pm.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "tracerplay:rewake")
                .acquire(WAKE_PULSE_MILLIS)
            Log.i(TAG, "screen: turned it back on ($why)")
        }.onFailure { Log.e(TAG, "screen: could not turn it back on", it) }
    }

    private companion object {
        /** A CarPlay start with no picture after this long is stuck: stop it and start again. */
        private const val CARPLAY_STUCK_MILLIS = 30_000L
        const val TAG = "Ride"
        const val WAKE_PULSE_MILLIS = 3_000L
    }
}
