package dev.pocket.agent

/**
 * The parts of taking a screenshot that can be tested without a phone.
 *
 * A screenshot has four steps: ask for consent, wait for the owner's answer, capture one frame, and
 * stop. The answer of each step is decided here, so the rules can be read and tested without an
 * Android device.
 */
object ScreenshotPlan {
    /** The long side of a screenshot that is sent, in pixels. */
    const val EDGE = 1024

    /** The value Android gives an accepted consent dialog. */
    const val OK = -1

    const val IDLE = "idle"
    const val ASKING = "asking"
    const val CAPTURING = "capturing"
    const val DONE = "done"
    const val DENIED = "denied"

    const val MESSAGE_DENIED = "Screenshot permission denied"
    const val MESSAGE_FAILED = "Screenshot failed"

    /** What the owner's answer to the consent dialog means. A cancelled dialog grants nothing. */
    @JvmStatic
    fun afterConsent(resultCode: Int, hasData: Boolean): String =
        if (resultCode == OK && hasData) CAPTURING else DENIED

    /** What a capture answer means. A frame is a screenshot; no frame is not. */
    @JvmStatic
    fun afterCapture(hasFrame: Boolean): String = if (hasFrame) DONE else DENIED

    /**
     * The size a captured screen is scaled to.
     *
     * The long side is at most [edge] pixels, and neither side is ever smaller than one pixel. A
     * screen that is already small is not enlarged.
     */
    @JvmStatic
    @JvmOverloads
    fun targetSize(width: Int, height: Int, edge: Int = EDGE): IntArray {
        if (width <= 0 || height <= 0 || edge <= 0) return intArrayOf(0, 0)
        val longest = maxOf(width, height)
        if (longest <= edge) return intArrayOf(width, height)
        val ratio = edge.toDouble() / longest
        return intArrayOf(maxOf(1, (width * ratio).toInt()), maxOf(1, (height * ratio).toInt()))
    }

    /** What the owner is told, or nothing when it worked. */
    @JvmStatic
    fun message(state: String): String? = when (state) {
        DENIED -> MESSAGE_DENIED
        else -> null
    }

    /** A screenshot may start when no other one is in flight. */
    @JvmStatic
    fun canStart(state: String): Boolean = state != ASKING && state != CAPTURING
}
