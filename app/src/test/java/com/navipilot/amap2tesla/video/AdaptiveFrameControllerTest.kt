package com.navipilot.amap2tesla.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveFrameControllerTest {

    private fun ms(millis: Long): Long = millis * 1_000_000L

    @Test
    fun shouldPublish_throttlesToIdleIntervalAfterStaticFrames() {
        // Given
        val controller = AdaptiveFrameController(
            idleFps = 2,
            staticFramesBeforeIdle = 3,
        )

        // When: first frame + 2 static frames still publish at active cadence
        assertTrue(controller.shouldPublish(fingerprint = 100L, nowNanos = ms(0L)))
        assertTrue(controller.shouldPublish(fingerprint = 100L, nowNanos = ms(70L)))
        assertTrue(controller.shouldPublish(fingerprint = 100L, nowNanos = ms(140L)))

        // Then: 3rd unchanged frame enters idle mode (500ms interval)
        assertFalse(controller.shouldPublish(fingerprint = 100L, nowNanos = ms(210L)))
        assertFalse(controller.shouldPublish(fingerprint = 100L, nowNanos = ms(500L)))
        assertTrue(controller.shouldPublish(fingerprint = 100L, nowNanos = ms(640L)))
    }

    @Test
    fun shouldPublish_wakesImmediatelyOnVisualChangeOrInputActivity() {
        // Given
        val controller = AdaptiveFrameController(
            idleFps = 2,
            staticFramesBeforeIdle = 2,
        )
        assertTrue(controller.shouldPublish(fingerprint = 42L, nowNanos = ms(0L)))
        assertTrue(controller.shouldPublish(fingerprint = 42L, nowNanos = ms(70L)))
        assertFalse(controller.shouldPublish(fingerprint = 42L, nowNanos = ms(140L)))

        // When: pixel fingerprint changes
        val changedResult = controller.shouldPublish(fingerprint = 99L, nowNanos = ms(150L))

        // Then: immediately publishes without waiting for idle interval
        assertTrue(changedResult)

        // When: enters idle again and user touches the screen
        assertTrue(controller.shouldPublish(fingerprint = 99L, nowNanos = ms(220L)))
        assertFalse(controller.shouldPublish(fingerprint = 99L, nowNanos = ms(290L)))
        controller.notifyActivity()

        // Then: next frame wakes up immediately even with the same fingerprint
        assertTrue(controller.shouldPublish(fingerprint = 99L, nowNanos = ms(300L)))
    }
}
