package dev.pocket.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules of a screenshot, without a phone.
 *
 * The consent dialog, the one frame and the stop are decided in [ScreenshotPlan], so the answers
 * can be checked here. The capture itself needs a device.
 */
class ScreenshotPlanTest {
    @Test
    fun anAcceptedConsentStartsTheCapture() {
        assertEquals(ScreenshotPlan.CAPTURING, ScreenshotPlan.afterConsent(ScreenshotPlan.OK, true))
    }

    @Test
    fun aCancelledConsentGrantsNothing() {
        assertEquals(ScreenshotPlan.DENIED, ScreenshotPlan.afterConsent(0, true))
        assertEquals(ScreenshotPlan.DENIED, ScreenshotPlan.afterConsent(ScreenshotPlan.OK, false))
        assertEquals(ScreenshotPlan.MESSAGE_DENIED, ScreenshotPlan.message(ScreenshotPlan.DENIED))
    }

    @Test
    fun aFrameIsAScreenshotAndNoFrameIsNot() {
        assertEquals(ScreenshotPlan.DONE, ScreenshotPlan.afterCapture(true))
        assertEquals(ScreenshotPlan.DENIED, ScreenshotPlan.afterCapture(false))
    }

    @Test
    fun aBigScreenIsScaledToTheLongestEdge() {
        assertEquals(ScreenshotPlan.EDGE, ScreenshotPlan.targetSize(1080, 2400)[1])
        assertEquals(460, ScreenshotPlan.targetSize(1080, 2400)[0])
        // A small screen is kept as it is.
        assertEquals(600, ScreenshotPlan.targetSize(600, 400)[0])
        assertEquals(400, ScreenshotPlan.targetSize(600, 400)[1])
        // A side is never smaller than one pixel.
        assertTrue(ScreenshotPlan.targetSize(20000, 1).all { it >= 1 })
        // A screen nobody measured is not a picture.
        assertEquals(0, ScreenshotPlan.targetSize(0, 0)[0])
    }

    @Test
    fun oneScreenshotAtATime() {
        assertTrue(ScreenshotPlan.canStart(ScreenshotPlan.IDLE))
        assertFalse(ScreenshotPlan.canStart(ScreenshotPlan.ASKING))
        assertFalse(ScreenshotPlan.canStart(ScreenshotPlan.CAPTURING))
        assertNull(ScreenshotPlan.message(ScreenshotPlan.DONE))
    }
}
