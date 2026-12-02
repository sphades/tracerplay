package com.tracerplay

import com.shilapi.xcertplay.CarPlayHostIntegration
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * The screen CarPlay draws for: the dash's own shape at exactly [SCALE] times its pixels, so the
 * picture shrinks to the dash by a whole number with nothing stretched or cropped (the old app
 * asked for 854x480 and the decoder delivered 864x480, a 1.8 shape squeezed into the dash's 16:9).
 * The physical size [DIAGONAL_INCHES] sets how large CarPlay draws icons and text.
 */
object DashScreen {
    const val DASH_WIDTH = 640
    const val DASH_HEIGHT = 360
    const val SCALE = 2
    /** Raise if CarPlay's icons look too big on the dash, lower if too small. */
    const val DIAGONAL_INCHES = 7.0

    val width get() = DASH_WIDTH * SCALE
    val height get() = DASH_HEIGHT * SCALE

    fun apply() {
        val diagonalMm = DIAGONAL_INCHES * 25.4
        val d = hypot(width.toDouble(), height.toDouble())
        CarPlayHostIntegration.carPlayScreen = CarPlayHostIntegration.CarPlayScreen(
            width, height, (diagonalMm * width / d).roundToInt(), (diagonalMm * height / d).roundToInt(),
        )
        CarPlayHostIntegration.videoAspect = width.toFloat() / height
        CarPlayHostIntegration.landscapeOnly = true
        CarPlayHostIntegration.headlessHost = true
    }
}
