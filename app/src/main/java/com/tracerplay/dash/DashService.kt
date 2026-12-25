package com.tracerplay.dash

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.net.Network
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.MessageQueue
import android.util.Log
import com.tracerplay.sdl.DashEvent
import com.tracerplay.sdl.SdlSession
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import com.tracerplay.MainThreadWatch
import com.tracerplay.R
import com.tracerplay.bike.Bike
import com.tracerplay.bike.BikeSettings
import com.tracerplay.usb.UsbAttachActivity
import com.tracerplay.usb.UsbDashLink
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArraySet

/** Where the dash link is. */
sealed interface DashState {
    data object Idle : DashState
    data class Connecting(val host: String, val port: Int) : DashState
    /** [cable]: the session runs over the USB accessory, not a socket. */
    data class Registered(val cable: Boolean) : DashState
    data class Streaming(val width: Int, val height: Int) : DashState

    /** The session is over; [reason] is the SDL session's or the connect failure's. Sticky until the next start. */
    data class Ended(val reason: String) : DashState
}

/**
 * One SDL session with the dash, in a foreground service. Nothing here runs on the main thread after
 * [onStartCommand] returns: the socket, the SdlSession's threads and DashVideo's threads are all ours.
 *
 * The app drives it with [start] / [stop] and watches [state] (see [observe]); the service stops itself
 * when the session ends, so redialling is another [start].
 */
class DashService : Service() {
    private var session: SdlSession? = null
    private var video: DashVideo? = null
    private var socket: Socket? = null
    /** The USB accessory session, while the cable is in: it wins, and Wi-Fi dials are refused meanwhile. */
    @Volatile private var usb: UsbDashLink? = null
    @Volatile private var usbOpening = false
    @Volatile private var generation = 0
    private var benchWatcher: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Dash link", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_tracerplay).setContentTitle("TracerPlay: dash link").build()
        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)

        if (intent?.action == ACTION_STOP) {
            ++generation
            teardown("stopped by the app")
            publish(DashState.Idle)
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == UsbAttachActivity.ACTION_ATTACHED) {
            val accessory = intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
            if (accessory == null || BikeSettings(this).riderStopped) {
                Log.i(TAG, "dash: cable plugged in, not taken (${if (accessory == null) "no accessory" else "the rider stopped the ride"})")
                if (session == null && !usbOpening) stopSelf()
                return START_NOT_STICKY
            }
            teardown("the USB cable is in: it wins over Wi-Fi")
            val mine = ++generation
            usbOpening = true
            MainThreadWatch.acquire("dash")
            publish(DashState.Connecting("usb", 0))
            Thread({ openUsb(mine, accessory) }, "dash-usb-open").apply { isDaemon = true; start() }
            Bike.boot(this) // the ride starts CarPlay when the dash registers, unless the rider stopped it
            startBenchWatcher()
            return START_NOT_STICKY
        }
        if (usb != null || usbOpening) {
            Log.i(TAG, "dash: Wi-Fi dial ignored, the dash is on the USB cable")
            return START_NOT_STICKY
        }
        val host = intent?.getStringExtra(EXTRA_HOST)
        val port = intent?.getIntExtra(EXTRA_PORT, 0) ?: 0
        if (host == null || port == 0) {
            finish("no host:port given")
            return START_NOT_STICKY
        }
        @Suppress("DEPRECATION")
        val network = intent.getParcelableExtra<Network>(EXTRA_NETWORK)
        teardown("restarted")
        val mine = ++generation
        MainThreadWatch.acquire("dash")
        publish(DashState.Connecting(host, port))
        Thread({ connect(mine, host, port, network) }, "dash-connect").apply { isDaemon = true; start() }
        startBenchWatcher()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        teardown("service destroyed")
        super.onDestroy()
    }

    /** Own thread: open the socket, run the session. */
    private fun connect(mine: Int, host: String, port: Int, network: Network?) {
        val s = try {
            (network?.socketFactory?.createSocket() ?: Socket()).also {
                it.tcpNoDelay = true
                it.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            }
        } catch (e: Exception) {
            Log.w(TAG, "dash: connect to $host:$port failed: $e")
            if (mine == generation) finish("connect to $host:$port failed: ${e.message}")
            return
        }
        if (mine != generation) return runCatching { s.close() }.let { }
        socket = s
        Log.i(TAG, "dash: connected to $host:$port${if (network != null) " over $network" else ""}")
        val sdl = SdlSession(s.getInputStream(), s.getOutputStream(), log = { Log.i(TAG, "sdl: $it") }) { onEvent(mine, it) }
        session = sdl
        sdl.start()
    }

    /** Own thread: open the accessory, run the session over its streams. */
    private fun openUsb(mine: Int, accessory: UsbAccessory) {
        val link = try {
            UsbDashLink.open(this, accessory)
        } catch (e: Exception) {
            Log.w(TAG, "dash: opening the USB accessory failed: $e")
            usbOpening = false
            if (mine == generation) finish("USB accessory open failed: ${e.message}")
            return
        }
        usbOpening = false
        if (mine != generation) return link.close()
        usb = link
        Log.i(TAG, "dash: on the USB cable (${accessory.manufacturer}/${accessory.model} ${accessory.version})")
        val sdl = SdlSession(link.input, link.output, log = { Log.i(TAG, "sdl: $it") }) { onEvent(mine, it) }
        session = sdl
        sdl.start()
    }

    // The session's event thread.
    private fun onEvent(mine: Int, event: DashEvent) {
        if (mine != generation) return
        Log.i(TAG, "dash event: $event")
        val sdl = session ?: return
        when (event) {
            is DashEvent.Registered -> { Knob.reset(); publish(DashState.Registered(cable = usb != null)) }
            is DashEvent.HmiLevel -> if (event.isFull) sdl.show(PAGE_APP_ON_TOP)
            is DashEvent.VideoStart -> {
                video?.stop()
                video = DashVideo(event.width, event.height, config) { bytes, pts -> sdl.sendVideo(bytes, pts) }
                    .also { it.start(); it.requestKeyframe() }
                publish(DashState.Streaming(event.width, event.height))
            }
            is DashEvent.VideoStop -> { Knob.reset(); video?.stop(); video = null; publish(DashState.Registered(cable = usb != null)) }
            is DashEvent.ButtonEdge -> Knob.edge(event.name, event.down) { Log.i(TAG, "$it (video queue ${sdl.videoQueued})") }
            is DashEvent.Button -> Knob.dispatch(event.name, event.mode) { Log.i(TAG, "$it (video queue ${sdl.videoQueued})") }
            is DashEvent.Ended -> finish(event.reason)
        }
    }

    private fun finish(reason: String) {
        teardown(reason)
        publish(DashState.Ended(reason))
        stopSelf()
    }

    private fun teardown(why: String) {
        MainThreadWatch.release("dash")
        Knob.reset()
        val v = video; video = null; v?.stop()
        val sdl = session; session = null; sdl?.stop()
        val u = usb; usb = null; u?.close()
        val s = socket; socket = null
        if (s != null) Thread { runCatching { s.close() } }.apply { isDaemon = true; start() }
        if (sdl != null || v != null) Log.i(TAG, "dash: torn down ($why)")
    }

    /** Debug builds: `files/leak-barrier` makes the main thread leak a sync barrier, as the old app's bench did. */
    private fun startBenchWatcher() {
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0 || benchWatcher != null) return
        benchWatcher = Thread({
            val flag = File(filesDir, "leak-barrier")
            val main = Handler(Looper.getMainLooper())
            while (true) {
                if (flag.delete()) main.sendMessage(Message.obtain(main) {
                    runCatching {
                        val token = MessageQueue::class.java.getDeclaredMethod("postSyncBarrier").apply { isAccessible = true }
                            .invoke(Looper.myQueue())
                        Log.i(TAG, "bench: leaked sync barrier $token on the main thread")
                    }.onFailure { Log.e(TAG, "bench: could not post a sync barrier", it) }
                }.apply { isAsynchronous = true })
                Thread.sleep(500)
            }
        }, "dash-bench").apply { isDaemon = true; start() }
    }

    companion object {
        private const val TAG = "TracerPlay"
        private const val CHANNEL = "dash"
        private const val NOTIFICATION_ID = 41
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val ACTION_STOP = "com.tracerplay.dash.STOP"
        private const val EXTRA_HOST = "host"
        private const val EXTRA_PORT = "port"
        private const val EXTRA_NETWORK = "network"

        /** The Motorize page that gives the keys to the app (the old app's PAGE_APP_ON_TOP). */
        private const val PAGE_APP_ON_TOP = "NAV_LEAVE_TOP_PAGE"

        /** Video tuning; set before [start]. */
        @Volatile var config = DashVideoConfig()

        @Volatile var state: DashState = DashState.Idle
            private set

        private val observers = CopyOnWriteArraySet<(DashState) -> Unit>()

        /** Calls [listener] on every change (on whichever thread changed it), and now with the current state. */
        fun observe(listener: (DashState) -> Unit): () -> Unit {
            observers += listener
            listener(state)
            return { observers -= listener }
        }

        private fun publish(next: DashState) {
            state = next
            observers.forEach { it(next) }
        }

        /** Dials host:port, over [network]'s sockets if given, and runs one session. Starting again replaces it. */
        fun start(context: Context, host: String, port: Int, network: Network? = null) {
            context.startForegroundService(
                Intent(context, DashService::class.java).putExtra(EXTRA_HOST, host).putExtra(EXTRA_PORT, port)
                    .putExtra(EXTRA_NETWORK, network),
            )
        }

        fun stop(context: Context) {
            context.startForegroundService(Intent(context, DashService::class.java).setAction(ACTION_STOP))
        }
    }
}
