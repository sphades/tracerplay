package com.tracerplay.bike

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.WifiNetworkSuggestion
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.PatternMatcher
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.net.Inet4Address
import java.net.InetSocketAddress

/**
 * Gets the phone onto the bike's Wi-Fi and finds the dash on it, the way RabiDash Lite does for the
 * Yamaha SDL head unit (Tracer 9 GT/GT+, TMAX). The decisions are in [JoinPolicy]; this class does
 * them. Everything runs on [handler] (the ride's own thread), the dial loop on its own thread.
 *
 * 1. **Join.** If the phone is already on a Wi-Fi network named `LB#...` (the Yamaha LinkBox), use it.
 *    If a Wi-Fi scan sees networks but no `LB#...`, the bike is off or away: wait without asking.
 *    Otherwise ask Android for the bike's network with a [WifiNetworkSpecifier]: the exact access
 *    point joined last time first (an approved one joins without Android's dialog), then the way
 *    that worked last time. The network is the app's alone: no internet capability, so the phone
 *    keeps mobile data and nothing else is routed over the bike.
 * 2. **Find the dash.** [JoinPolicy.dashCandidates].
 * 3. **Dial** TCP through the network's own socket factory (5 s timeout), again every few seconds
 *    until one address answers. Nothing is bound process-wide (`bindProcessToNetwork`), so wireless
 *    CarPlay keeps its Wi-Fi Direct routes in this same process.
 *
 * Reports through [Listener]; [Listener.onLost] fires when the network goes (it then joins again).
 */
class BikeWifi(private val context: Context, private val handler: Handler, private val listener: Listener) {

    interface Listener {
        fun onFound(network: Network)
        fun onLost(network: Network)
        fun onReachable(network: Network, host: String, port: Int)
        fun onProblem(message: String)
    }

    private val settings = BikeSettings(context)
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val wifi get() = context.applicationContext.getSystemService(WifiManager::class.java)
    private val power by lazy { context.getSystemService(PowerManager::class.java) }
    private val keyguard by lazy { context.getSystemService(android.app.KeyguardManager::class.java) }
    private var running = false
    private var network: Network? = null
    private var requestCallback: ConnectivityManager.NetworkCallback? = null
    private var passiveCallback: ConnectivityManager.NetworkCallback? = null
    /** A network request is waiting for Android's answer (joined, or unavailable after its timeout). */
    private var asking = false
    @Volatile private var dialer: Thread? = null
    private var ways: List<JoinWay> = emptyList()
    private var wayIndex = 0
    private val backoff = JoinBackoff()
    private var waitingForAndroid = false
    private var waitingQuietly = false
    private var scanWarned = false
    private val retryJoin = Runnable { join() }
    private val retryWay = Runnable { requestWay() }

    private fun cancelRetries() {
        handler.removeCallbacks(retryJoin)
        handler.removeCallbacks(retryWay)
    }

    private fun scheduleJoin(delayMs: Long) {
        cancelRetries()
        handler.postDelayed(retryJoin, delayMs)
    }

    /**
     * Until this uptime the bike is likely just switching on (the ride started, power came on, or the bike's
     * network dropped): the remembered access point is asked for every [REMEMBERED_RETRY_MILLIS] with the
     * CPU held awake. After it, every [SLOW_RETRY_MILLIS] and no wake lock, so a phone charging at home does
     * not keep dropping its own Wi-Fi or stay awake all night.
     */
    private var fastUntil = 0L
    private fun hurry() { fastUntil = SystemClock.uptimeMillis() + FAST_WINDOW_MILLIS }
    private fun hurrying() = SystemClock.uptimeMillis() < fastUntil

    fun start() {
        if (running) return
        running = true
        hurry()
        suggestBikeNetwork()
        watchPassive()
        join()
    }

    fun stop() {
        running = false
        searching(false)
        releaseRequest()
        releasePassiveWatcher()
        dialer?.interrupt()
        dialer = null
        network = null
        cancelRetries()
    }

    /** The bike's network this link was on is gone: Android no longer has it. Read it before tearing anything down. */
    fun networkGone(): Boolean {
        val net = network ?: return false
        return cm.getNetworkCapabilities(net) == null
    }

    /**
     * Try the bike's network now instead of waiting out the retry back-off. Only [hurry] (power on,
     * ride start, network drop) extends the 5-minute fast window and partial wake lock.
     */
    fun retryNow(hurry: Boolean = true) {
        if (hurry) hurry()
        if (!running || network != null || asking) return
        Log.i(TAG, "wifi: ${if (hurry) "power came on" else "screen on"} -- trying the bike's network now")
        backoff.reset()
        cancelRetries()
        join()
    }

    /** Probe the dash over [net] until an address answers; replaces any probe in flight (a redial on the same network). */
    fun dial(net: Network) {
        network = net
        val port = settings.wifiPort
        dialer?.interrupt()
        dialer = Thread({ dialLoop(net, port) }, "BikeWifiDial").also { it.start() }
    }

    // ---- 1. Join ----

    /**
     * Gives Android the bike's network as a suggestion: once the rider allows it (Android's one-time
     * notification), Android joins it by itself whenever it is in range. Idempotent.
     */
    private fun suggestBikeNetwork() {
        val ssid = settings.wifiSsid.ifBlank { settings.wifiAccessPoint.substringBefore('|') }.takeIf { it.isNotBlank() } ?: return
        val password = settings.wifiPassword.takeIf { it.isNotBlank() } ?: return
        val suggestion = runCatching {
            WifiNetworkSuggestion.Builder().setSsid(ssid).setWpa2Passphrase(password)
                .setIsAppInteractionRequired(false).setIsUserInteractionRequired(false).build()
        }.getOrNull() ?: return
        val status = runCatching { wifi?.addNetworkSuggestions(listOf(suggestion)) }.getOrNull() ?: -1
        when (status) {
            WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS ->
                Log.i(TAG, "wifi: suggested \"$ssid\" to Android -- allow it once in Android's notification and the phone joins the bike by itself")
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_DUPLICATE -> Unit
            else -> Log.i(TAG, "wifi: Android refused the suggestion for \"$ssid\" (status $status)")
        }
    }

    private fun join() {
        if (!running) return
        searching(true)
        val existing = findJoinedBikeNetwork()
        if (existing != null) {
            Log.i(TAG, "wifi: already on the bike's network (${ssidOf(existing) ?: "name hidden"}) -- using it")
            onNetwork(existing)
            return
        }
        val externalPower = onExternalPower()
        val hurry = hurrying()
        val inputs = JoinPolicy.Inputs(
            // Locked counts as off: nobody is there to answer Android's network dialog on the lock screen
            // (2026-12-03: three dialog requests timed out at 30 s each while the bike waited).
            screenOff = power?.isInteractive == false || keyguard?.isKeyguardLocked == true,
            externalPower = externalPower,
            password = settings.wifiPassword,
            sdkSupportsSpecifier = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
            remembered = JoinPolicy.remembered(settings.wifiAccessPoint, savedWpa3()),
            scan = ::scanForBike,
            configuredSsid = settings.wifiSsid.takeIf { it.isNotBlank() },
            savedMethod = settings.wifiMethod,
        )
        when (val move = JoinPolicy.decide(inputs)) {
            JoinPolicy.Move.WaitScreenOff -> {
                searching(false)
                // Android blocklists the bike suggestion (no internet), so it never auto-joins; the old
                // gate waited for it forever. Plugging in (ignition) wakes the screen ~10 s and asks.
                if (!waitingForAndroid) Log.i(TAG, "wifi: screen off -- waiting for the bike's power or Android to join the bike's network by itself")
                waitingForAndroid = true
                listener.onProblem("Waiting for the phone to join the bike's Wi-Fi")
                scheduleJoin(JoinPolicy.waitMillis(move, hurry, externalPower))
            }
            is JoinPolicy.Move.WaitForManualJoin -> {
                searching(false)
                waitingForAndroid = false
                listener.onProblem(if (move.needsPassword) "Join the bike's Wi-Fi (LB#...) in Android settings, or save its password"
                    else "Join the bike's Wi-Fi (LB#...) in Android settings")
                Log.i(TAG, "wifi: waiting for the phone to join the bike's network")
                scheduleJoin(JoinPolicy.waitMillis(move, hurry, externalPower))
            }
            is JoinPolicy.Move.AskRemembered -> {
                waitingForAndroid = false
                Log.i(TAG, "wifi: screen off -- asking for the remembered access point (no dialog needed)")
                waitingQuietly = false
                ask(listOf(move.way))
            }
            JoinPolicy.Move.WaitOutOfRange -> {
                searching(false)
                waitingForAndroid = false
                if (!waitingQuietly) Log.i(TAG, "wifi: the bike's network is not in range -- waiting without asking Android")
                waitingQuietly = true
                backoff.reset()
                listener.onProblem("Waiting for the bike's Wi-Fi (switch the bike on)")
                scheduleJoin(JoinPolicy.waitMillis(move, hurry, externalPower))
            }
            is JoinPolicy.Move.Ask -> {
                waitingForAndroid = false
                waitingQuietly = false
                ask(move.ways)
            }
        }
    }

    private fun ask(list: List<JoinWay>) {
        ways = list
        wayIndex = 0
        requestWay()
    }

    @Suppress("DEPRECATION")
    private fun scanForBike(): Scan {
        val w = wifi ?: return Scan.Unknown
        runCatching { w.startScan() }
        val results = runCatching { w.scanResults }.getOrNull().orEmpty()
        if (results.isEmpty()) {
            if (!scanWarned) {
                scanWarned = true
                Log.w(TAG, "wifi: no Wi-Fi scan results -- set the location permission to \"Allow all the time\" so the app can see whether the bike is in range")
            }
            return Scan.Unknown
        }
        val name = settings.wifiSsid.takeIf { it.isNotBlank() }
        val bike = results.filter { JoinPolicy.isBikeSsid(it.SSID?.trim('"'), name) }.maxByOrNull { it.level } ?: return Scan.NotInRange
        return Scan.Seen(bike.SSID.trim('"'), bike.BSSID)
    }

    /**
     * While looking for the bike's network on the bike's power, keep the CPU awake: the OnePlus froze the
     * app mid-search for 2 minutes (2026-12-03), so the next attempt never ran. Off the charger (bike off)
     * nothing is held, so a parked phone does not drain.
     */
    private fun searching(on: Boolean) {
        val hold = on && running && onExternalPower() && hurrying()
        val lock = searchLock ?: power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TracerPlay:bike-wifi-search")
            ?.apply { setReferenceCounted(false) }?.also { searchLock = it } ?: return
        if (hold && !lock.isHeld) { lock.acquire(10 * 60_000L); Log.i(TAG, "wifi: on the bike's power -- keeping the CPU awake while looking for its network") }
        if (!hold && lock.isHeld) lock.release()
    }
    private var searchLock: PowerManager.WakeLock? = null

    private fun onExternalPower(): Boolean =
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)?.let { it != 0 } ?: false

    private fun savedWpa3() = settings.wifiMethod.substringAfter('|', "false") == "true"

    private fun requestWay() {
        if (!running) return
        releaseRequest()
        if (wayIndex >= ways.size) {
            // Only remembered access points (no dialog): retry soon, the dash's Wi-Fi may still be starting.
            val wait = when {
                ways.any { it.bssid == null } -> backoff.failed()
                hurrying() -> REMEMBERED_RETRY_MILLIS
                else -> SLOW_RETRY_MILLIS
            }
            Log.e(TAG, "wifi: the bike's network was not joined by any of ${ways.size} way(s) -- wrong password, declined, or not in range; trying again in ${wait / 1000} s")
            listener.onProblem("Couldn't join the bike's Wi-Fi: check the password and that the bike is on")
            scheduleJoin(wait)
            return
        }
        val way = ways[wayIndex]
        val spec = WifiNetworkSpecifier.Builder().apply {
            if (way.ssid != null) setSsid(way.ssid) else setSsidPattern(PatternMatcher(JoinPolicy.LINKBOX_PREFIX, PatternMatcher.PATTERN_PREFIX))
            way.bssid?.let { b -> runCatching { MacAddress.fromString(b) }.getOrNull()?.let(::setBssid) }
            if (way.wpa3) setWpa3Passphrase(settings.wifiPassword) else setWpa2Passphrase(settings.wifiPassword)
        }.build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
        val asked = System.currentTimeMillis()
        val callback = object : ConnectivityManager.NetworkCallback(callbackFlags()) {
            override fun onCapabilitiesChanged(net: Network, caps: NetworkCapabilities) = rememberAccessPoint(caps)

            override fun onAvailable(net: Network) {
                asking = false
                if (!running) return
                Log.i(TAG, "wifi: joined the bike's network ($way)")
                settings.wifiMethod = way.key()
                onNetwork(net)
            }

            override fun onLost(net: Network) { if (net == network) lost() }

            override fun onUnavailable() {
                asking = false
                if (!running) return
                Log.i(TAG, "wifi: \"$way\" unavailable after ${System.currentTimeMillis() - asked} ms -- trying the next way")
                wayIndex++
                requestWay()
            }
        }
        Log.i(TAG, "wifi: asking Android for the bike's network ($way)")
        try {
            // A remembered access point joins in ~3 s when it is there (no dialog): give up fast and ask again.
            cm.requestNetwork(request, callback, handler, if (way.bssid != null) REMEMBERED_TIMEOUT_MILLIS else JOIN_TIMEOUT_MILLIS)
            requestCallback = callback
            asking = true
        } catch (t: Throwable) {
            Log.e(TAG, "wifi: Android refused the network request", t)
            wayIndex++
            handler.removeCallbacks(retryWay)
            handler.postDelayed(retryWay, 1000)
        }
    }

    private fun callbackFlags(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO else 0

    /** Keep the joined access point's name and BSSID for the dialog-free request next time. */
    private fun rememberAccessPoint(caps: NetworkCapabilities) {
        val info = caps.transportInfo as? WifiInfo ?: return
        val ssid = known(info.ssid) ?: return
        val bssid = info.bssid?.takeIf { it.isNotBlank() && it != "02:00:00:00:00:00" } ?: return
        val value = "$ssid|$bssid"
        if (value != settings.wifiAccessPoint) {
            settings.wifiAccessPoint = value
            Log.i(TAG, "wifi: remembered the bike's access point $ssid at $bssid (joined without Android's dialog next time)")
        }
    }

    private fun releaseRequest() {
        requestCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        requestCallback = null
        asking = false
    }

    @Suppress("DEPRECATION")
    private fun findJoinedBikeNetwork(): Network? =
        cm.allNetworks.firstOrNull { isBikeNetwork(it) }

    private fun isBikeNetwork(net: Network, caps: NetworkCapabilities? = cm.getNetworkCapabilities(net)): Boolean =
        caps != null &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            cm.getLinkProperties(net)?.interfaceName?.startsWith("p2p") != true &&
            JoinPolicy.isBikeSsid(ssidOf(net, caps), settings.wifiSsid)

    @Suppress("DEPRECATION")
    private fun ssidOf(net: Network, caps: NetworkCapabilities? = null): String? {
        val info = (caps ?: cm.getNetworkCapabilities(net))?.transportInfo as? WifiInfo
        // A WifiInfo from getNetworkCapabilities has its SSID redacted ("<unknown ssid>"), so
        // findJoinedBikeNetwork never matched; the connection info, with location permission, still
        // names the network the phone is on.
        return known(info?.ssid) ?: known(wifi?.connectionInfo?.ssid)
    }

    private fun known(raw: String?): String? = raw?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }

    private fun lost() {
        Log.i(TAG, "wifi: the bike's network went away -- joining again")
        hurry()
        releaseRequest()
        val gone = network
        network = null
        dialer?.interrupt()
        dialer = null
        if (gone != null) listener.onLost(gone)
        if (running) scheduleJoin(REJOIN_MILLIS)
    }

    private fun onNetwork(net: Network) {
        searching(false)
        network = net
        backoff.reset() // joined: the next loss retries at the shortest wait
        listener.onFound(net)
    }

    /** Watch for a bike Wi-Fi network joined outside our request (suggestion or Android settings) and notice when it goes. */
    private fun watchPassive() {
        if (passiveCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback(callbackFlags()) {
            override fun onAvailable(net: Network) = noticePassive(net, cm.getNetworkCapabilities(net))

            override fun onCapabilitiesChanged(net: Network, caps: NetworkCapabilities) = noticePassive(net, caps)

            override fun onLost(lostNet: Network) {
                if (lostNet == network) lost()
            }
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching { cm.registerNetworkCallback(request, callback, handler) }
            .onSuccess { passiveCallback = callback }
            .onFailure { Log.w(TAG, "wifi: could not watch passive Wi-Fi networks", it) }
    }

    private fun noticePassive(net: Network, caps: NetworkCapabilities?) {
        if (!running || network != null || asking) return
        if (!isBikeNetwork(net, caps)) return
        releaseRequest()
        cancelRetries()
        Log.i(TAG, "wifi: noticed the bike's network (${ssidOf(net, caps) ?: "name hidden"}) -- using it")
        onNetwork(net)
    }

    private fun releasePassiveWatcher() {
        passiveCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        passiveCallback = null
    }

    // ---- 2. Find the dash, 3. Dial ----

    private fun dialLoop(net: Network, port: Int) {
        var round = 0
        while (running && !Thread.currentThread().isInterrupted && network == net) {
            round++
            for ((host, why) in candidates(net)) {
                if (Thread.currentThread().isInterrupted) return
                try {
                    net.socketFactory.createSocket().use { s ->
                        s.tcpNoDelay = true
                        s.connect(InetSocketAddress(host, port), DIAL_TIMEOUT_MILLIS)
                    }
                    Log.i(TAG, "wifi: the dash answers at $host:$port ($why)")
                    handler.post { if (running && network == net) listener.onReachable(net, host, port) }
                    return
                } catch (t: Throwable) {
                    if (round == 1 || round % 10 == 0) Log.i(TAG, "wifi: dial $host:$port ($why) refused: ${t.message}")
                }
            }
            if (round == 1) listener.onProblem("On the bike's Wi-Fi; waiting for the dash to answer (open its navigation screen)")
            try { Thread.sleep(REDIAL_MILLIS) } catch (_: InterruptedException) { return }
        }
    }

    private fun candidates(net: Network): List<Pair<String, String>> {
        val lp: LinkProperties? = cm.getLinkProperties(net)
        val gateway = lp?.routes?.firstOrNull { r -> r.isDefaultRoute && r.gateway is Inet4Address && r.gateway?.isAnyLocalAddress == false }
            ?.gateway?.hostAddress
        val dhcp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) lp?.dhcpServerAddress?.hostAddress else null
        return JoinPolicy.dashCandidates(settings.wifiHost, settings.wifiLastHost, gateway, dhcp)
    }

    companion object {
        private const val TAG = "BikeWifi"
        private const val JOIN_TIMEOUT_MILLIS = 30_000
        private const val DIAL_TIMEOUT_MILLIS = 5_000
        private const val REDIAL_MILLIS = 3_000L
        private const val REJOIN_MILLIS = 2_000L
        private const val REMEMBERED_RETRY_MILLIS = 1_000L
        private const val FAST_WINDOW_MILLIS = 5 * 60_000L
        private const val SLOW_RETRY_MILLIS = 30_000L
        private const val REMEMBERED_TIMEOUT_MILLIS = 8_000
    }
}
