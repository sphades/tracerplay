package com.tracerplay.bike

import android.net.Network

/**
 * What the ride needs from the dash session (phase 3's DashService implements it): run one SDL
 * session to [host]:[port] over [network] (a socket from `network.socketFactory`, never the process
 * default route, which is mobile data), and tell the ride how it goes through [Listener].
 *
 * [Listener] methods may be called from any thread. [stop] must not report [Listener.ended]: the
 * ride only wants to hear about endings it did not ask for.
 */
interface DashLink {
    interface Listener {
        /** The dash accepted the app (SDL registered); [cable] when the session runs over USB, not Wi-Fi. */
        fun registered(cable: Boolean)
        /** The dash is showing the video. */
        fun streaming()
        /** The dash left the app (its own screen); the session stays up. */
        fun videoStopped()
        /** The session ended on its own (peer closed, error, silence). */
        fun ended(reason: String)
    }

    var listener: Listener?
    fun start(host: String, port: Int, network: Network?)
    fun stop()
}
