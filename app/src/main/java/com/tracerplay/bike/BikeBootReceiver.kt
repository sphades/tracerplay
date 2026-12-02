package com.tracerplay.bike

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * Starts the ride when the phone boots or TracerPlay is updated, if the rider started it once and
 * has not pressed Stop since (the bike's Wi-Fi is only found while the ride runs). The machine
 * makes the same decision again from its saved state; this check just avoids a pointless service.
 */
class BikeBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val settings = BikeSettings(context)
        val start = settings.autoStart && !settings.riderStopped
        Log.i("BikeBoot", "${intent.action}: ${if (start) "starting the ride" else "not started (never started, or stopped by the rider)"}")
        if (start) runCatching { Bike.boot(context) }.onFailure { Log.e("BikeBoot", "could not start the ride", it) }
    }
}
