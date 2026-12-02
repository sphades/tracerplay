package com.tracerplay.bike

import android.content.Context
import android.content.Intent

/**
 * The bike path's entry points. Wire once: `Bike.install(dashLink)` in `Application.onCreate`, then
 * [start] / [stop] from the rider's Start / Stop. Boot, power, Wi-Fi and the dash do the rest.
 */
object Bike {
    /** The dash session the ride drives; set by [install]. */
    @Volatile internal var dash: DashLink? = null

    /** The running ride, while [RideService] is up. */
    @Volatile internal var controller: RideController? = null

    fun install(dash: DashLink) { this.dash = dash }

    /** The rider's Start: clears Stop's opt-out and begins the ride. */
    fun start(context: Context) = launch(context, RideService.ACTION_START)

    /** The rider's Stop: ends the bike link and stays stopped across power cycles and reboots until [start]. */
    fun stop(context: Context) {
        // A stopped service is already stopped; just record the opt-out.
        val c = controller
        if (c != null) context.startService(Intent(context, RideService::class.java).setAction(RideService.ACTION_STOP))
        else BikeSettings(context).apply { riderStopped = true; autoStart = false }
    }

    /** The ride's phase and detail for a screen; the listener runs on the ride thread and is called once at once. */
    fun addListener(listener: (RideStatus) -> Unit) { controller?.addListener(listener) ?: listener(RideStatus()) }
    fun removeListener(listener: (RideStatus) -> Unit) { controller?.removeListener(listener) }

    internal fun boot(context: Context) = launch(context, null)

    private fun launch(context: Context, action: String?) {
        val intent = Intent(context, RideService::class.java).also { if (action != null) it.action = action }
        context.startForegroundService(intent)
    }
}
