package com.navipilot.amap2tesla.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QualityControllerTest {

    @Test
    fun onCongestion_stepsDownWithDebounceAndFloorsAtLowestLevel() {
        // Given
        val controller = QualityController(baseFps = 15, baseQuality = 86)

        // When
        val step1 = controller.onCongestion(nowMillis = 2_000L)
        val debounced = controller.onCongestion(nowMillis = 2_500L)
        val step2 = controller.onCongestion(nowMillis = 4_000L)
        val step3 = controller.onCongestion(nowMillis = 6_000L)
        val beyondFloor = controller.onCongestion(nowMillis = 8_000L)

        // Then
        assertEquals(12, step1?.fps)
        assertNull(debounced)
        assertEquals(10, step2?.fps)
        assertEquals(6, step3?.fps)
        assertNull(beyondFloor)
    }

    @Test
    fun tick_recoversOneStepAtATimeAfterQuietWindow() {
        // Given
        val controller = QualityController(baseFps = 15, baseQuality = 86)
        controller.onCongestion(nowMillis = 2_000L)
        controller.onCongestion(nowMillis = 4_000L)

        // When
        val tooEarly = controller.tick(nowMillis = 10_000L)
        val recover1 = controller.tick(nowMillis = 13_000L)
        val recover2 = controller.tick(nowMillis = 22_000L)
        val atTop = controller.tick(nowMillis = 35_000L)

        // Then
        assertNull(tooEarly)
        assertEquals(12, recover1?.fps)
        assertEquals(15, recover2?.fps)
        assertNull(atTop)
    }
}
