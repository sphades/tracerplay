package com.tracerplay.bike

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import com.tracerplay.MainActivity
import com.tracerplay.R

/**
 * The foreground service that keeps the ride alive: owns the [RideController] and the runtime
 * receivers (power and screen are never delivered to manifest receivers on API 26+). The receivers
 * run on the ride's own thread: a main thread stuck behind a leaked sync barrier would hold their
 * broadcasts back, and the screen one is what wakes the screen.
 */
class RideService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var controller: RideController? = null
    // Main thread only, so stop/start ordering and foreground notifications cannot race.
    private var stopping = false
    private var lastStartId = 0

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            controller?.post(when (intent.action) {
                Intent.ACTION_POWER_CONNECTED -> RideEvent.PowerIn
                Intent.ACTION_POWER_DISCONNECTED -> RideEvent.PowerOut
                Intent.ACTION_SCREEN_OFF -> RideEvent.ScreenOff
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> RideEvent.ScreenOn
                else -> return
            })
        }
    }

    override fun onCreate() {
        super.onCreate()
        val dash = checkNotNull(Bike.dash) { "Bike.install(dash) must run in Application.onCreate before the ride starts" }
        val c = RideController(this, dash)
        controller = c
        Bike.controller = c
        startInForeground(RideStatus())
        c.addListener { status -> main.post { if (!stopping) startInForeground(status) } }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, receiver, filter, null, c.handler, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val c = controller ?: return START_NOT_STICKY
        lastStartId = startId
        when (intent?.action) {
            ACTION_STOP -> {
                stopping = true
                c.post(RideEvent.RiderStop)
                // Wait for RiderStop to persist on c.handler, then stop on main only if no newer start arrived.
                c.handler.post {
                    main.post {
                        if (stopping && lastStartId == startId) {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf(startId)
                        }
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_START -> {
                stopping = false
                startInForeground(c.status)
                c.post(RideEvent.RiderStart)
            }
            // The boot receiver, or Android restarting the service with no intent: the rider's Stop still wins.
            else -> {
                stopping = false
                startInForeground(c.status)
                c.post(RideEvent.Boot)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopping = true
        runCatching { unregisterReceiver(receiver) }
        controller?.shutdown()
        if (Bike.controller === controller) Bike.controller = null
        controller = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startInForeground(status: RideStatus) {
        if (stopping) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Bike dash", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n: Notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("TracerPlay")
            .setContentText(status.detail.ifBlank { describe(status.phase) })
            .setSmallIcon(R.drawable.ic_stat_tracerplay)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    }

    private fun describe(phase: Phase) = when (phase) {
        Phase.Off -> "Stopped"
        Phase.Joining -> "Looking for the bike's Wi-Fi"
        Phase.Dialling -> "Connecting to the dash"
        Phase.Registered -> "Connected to the dash"
        Phase.Streaming -> "CarPlay on the dash"
        Phase.Stopping -> "Bike off: stopping CarPlay"
    }

    companion object {
        const val ACTION_START = "com.tracerplay.bike.START"
        const val ACTION_STOP = "com.tracerplay.bike.STOP"
        private const val CHANNEL_ID = "tracerplay-bike"
        private const val NOTIFICATION_ID = 0xB1CE
    }
}
