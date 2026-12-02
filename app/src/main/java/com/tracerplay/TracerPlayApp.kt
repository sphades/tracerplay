package com.tracerplay

import android.app.Application
import com.tracerplay.bike.Bike
import com.tracerplay.dash.DashServiceLink

class TracerPlayApp : Application() {
    override fun onCreate() {
        super.onCreate()
        RideLog.start(this)
        MainThreadWatch.start()
        CarPlay.watch()
        Bike.install(DashServiceLink(this))
        // However the app was started (opened, a broadcast, Android restarting it): resume a ride the rider
        // started and did not stop. After an update the OnePlus blocked the restart broadcast, and opening
        // the app did not resume it, so nothing looked for the bike (2026-12-03).
        val settings = com.tracerplay.bike.BikeSettings(this)
        if (settings.autoStart && !settings.riderStopped) {
            runCatching { Bike.boot(this) }.onFailure { android.util.Log.w("TracerPlay", "ride: could not resume at app start", it) }
        }
    }
}
