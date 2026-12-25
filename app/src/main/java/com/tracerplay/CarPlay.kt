package com.tracerplay

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import android.util.Log
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.CarPlayHostActivity
import com.shilapi.xcertplay.CarPlayHostIntegration
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode

/** CarPlay through DiPlay: the iPhone is chosen once (a paired Bluetooth device), then started and stopped from here. */
object CarPlay {
    fun chooseIphone(context: Context, address: String, name: String) = CarPlayHostIntegration.selectPhone(context, address, name)

    fun lastIphone(context: Context): String? = CarPlayHostIntegration.selectedPhoneAddress(context)

    /** CarPlay's picture has come (DiPlay's first frame) since the session started; cleared when it drops back. */
    @Volatile var live = false
        private set
    /** When the current start was asked for (uptime ms), or 0. */
    @Volatile private var startedAt = 0L
    /** Bumped on every start/stop so a stale clearStaleGroup or stop callback cannot affect a newer session. */
    @Volatile private var generation = 0

    /** Main thread, once: follows DiPlay's host so [live] says whether the iPhone is really projecting. */
    fun watch() {
        CarPlayHostIntegration.onHostState = { state ->
            when (state) {
                CarPlayHostIntegration.HostState.FirstFrame -> { live = true; Log.i(TAG, "CarPlay: picture is up") }
                CarPlayHostIntegration.HostState.Closed,
                CarPlayHostIntegration.HostState.AuthenticationUnavailable -> {
                    live = false; startedAt = 0L; MainThreadWatch.release("carplay")
                }
                // DiPlay is reconnecting by itself: give it the same time a fresh start gets.
                is CarPlayHostIntegration.HostState.Retrying -> { if (live) startedAt = android.os.SystemClock.uptimeMillis(); live = false }
                is CarPlayHostIntegration.HostState.RetriesStopped -> {
                    live = false; startedAt = 0L; MainThreadWatch.release("carplay")
                }
                else -> Unit
            }
        }
    }

    /** Milliseconds since the current start was asked for without a picture yet; 0 when live or not started. */
    fun startingFor(): Long = if (live || startedAt == 0L) 0L else android.os.SystemClock.uptimeMillis() - startedAt

    /**
     * Opens DiPlay's host, which connects to the selected iPhone wirelessly over Wi-Fi Direct (the
     * phone's own Wi-Fi stays on the bike's network for the dash).
     */
    fun start(context: Context) {
        val mine = ++generation
        MainThreadWatch.acquire("carplay")
        live = false
        startedAt = android.os.SystemClock.uptimeMillis()
        // Audio stays on the iPhone (the rider's helmet headset pairs with it): CarPlay is told
        // this "car" has no audio output, so the iPhone never routes sound to the 7T.
        AirPlayPersistence.saveCarBluetoothAudio(context, true)
        AirPlayPersistence.saveLowLatencyDecoder(context, true)
        DashScreen.apply()
        AirPlayPersistence.saveWirelessEnabled(context, true)
        AirPlayPersistence.saveWirelessHotspotMode(context, WirelessHotspotMode.WIFI_P2P)
        clearStaleGroup(context) {
            if (mine != generation) return@clearStaleGroup
            runCatching { openHost(context) }.onFailure {
                Log.e(TAG, "could not open CarPlay host", it)
                if (mine == generation) {
                    startedAt = 0L
                    MainThreadWatch.release("carplay")
                }
            }
        }
    }

    /**
     * A Wi-Fi Direct group left up by an earlier run (or the old app) makes DiPlay give up ("an
     * existing Wi-Fi Direct connection needs a reset"): it only reclaims groups it remembers making.
     * Nothing else on the bike uses Wi-Fi Direct, so remove it first.
     */
    @SuppressLint("MissingPermission")
    private fun clearStaleGroup(context: Context, then: () -> Unit) {
        val p2p = context.getSystemService(WifiP2pManager::class.java) ?: return then()
        val channel = p2p.initialize(context, Looper.getMainLooper(), null) ?: return then()
        val done = { channel.close(); then() }
        runCatching {
            p2p.requestGroupInfo(channel) { group ->
                if (group == null || CarPlayHostIntegration.hasRunningSession()) return@requestGroupInfo done()
                Log.i(TAG, "removing a stale Wi-Fi Direct group (${group.networkName}) before CarPlay")
                p2p.removeGroup(channel, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() = done()
                    override fun onFailure(reason: Int) { Log.w(TAG, "could not remove it ($reason)"); done() }
                })
            }
        }.onFailure { Log.w(TAG, "Wi-Fi Direct check failed", it); done() }
    }

    private const val TAG = "TracerPlay"

    private fun openHost(context: Context) {
        context.startActivity(
        Intent(context, CarPlayHostActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
    }

    fun stop(done: () -> Unit = {}) {
        val mine = ++generation
        live = false
        startedAt = 0L
        CarPlayHostIntegration.stopSession {
            if (mine == generation) MainThreadWatch.release("carplay")
            done()
        }
    }

    fun running(): Boolean = CarPlayHostIntegration.hasRunningSession()
}
