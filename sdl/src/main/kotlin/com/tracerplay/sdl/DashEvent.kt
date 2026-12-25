package com.tracerplay.sdl

/** What the session tells the app, always on the session's own event thread. */
sealed interface DashEvent {
    /** The dash accepted RegisterAppInterface. */
    data object Registered : DashEvent

    /** OnHMIStatus: [level] is NONE, BACKGROUND, LIMITED or FULL; the dash may leave the video state out. */
    data class HmiLevel(val level: String, val videoStreamingState: String?) : DashEvent {
        val isFull: Boolean get() = level == "FULL"
    }

    /** The dash accepted the video service: frames given to sendVideo now go out. Make a keyframe now. */
    data class VideoStart(val width: Int, val height: Int, val mtu: Int) : DashEvent

    /** The video service is closed; sendVideo drops frames until the next VideoStart. */
    data object VideoStop : DashEvent

    /** OnButtonEvent: [name] went down or up. Dashes that send it send OnButtonPress after the up. */
    data class ButtonEdge(val name: String, val down: Boolean) : DashEvent

    /** OnButtonPress: [mode] is SHORT or LONG. */
    data class Button(val name: String, val mode: String) : DashEvent

    /** The session is over, whatever the cause. The last event. */
    data class Ended(val reason: String) : DashEvent
}
