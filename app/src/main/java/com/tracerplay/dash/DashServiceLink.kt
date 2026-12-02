package com.tracerplay.dash

import android.content.Context
import android.net.Network
import com.tracerplay.bike.DashLink

/**
 * The ride's [DashLink] over [DashService]: start/stop go to the service, and its [DashState]
 * changes become the ride's events. An ending the ride asked for ([stop]) is not reported.
 */
class DashServiceLink(context: Context) : DashLink {
    private val app = context.applicationContext
    override var listener: DashLink.Listener? = null
    @Volatile private var stopping = false
    private var last: DashState = DashService.state

    init {
        DashService.observe(::changed)
    }

    override fun start(host: String, port: Int, network: Network?) {
        stopping = false
        DashService.start(app, host, port, network)
    }

    override fun stop() {
        stopping = true
        DashService.stop(app)
    }

    @Synchronized
    private fun changed(next: DashState) {
        val before = last
        last = next
        val to = listener ?: return
        when (next) {
            is DashState.Registered -> if (before is DashState.Streaming) to.videoStopped() else to.registered(next.cable)
            is DashState.Streaming -> to.streaming()
            is DashState.Ended -> if (!stopping) to.ended(next.reason)
            else -> Unit
        }
    }
}
