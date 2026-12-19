package com.navipilot.amap2tesla.projection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchpadSwipeTest {

    @Test
    fun classify_returnsNull_whenDragBelowThreshold() {
        // Given
        val minDistance = 60f

        // When / Then
        assertNull(SwipeDirection.classify(dx = 20f, dy = -45f, minDistancePx = minDistance))
        assertNull(SwipeDirection.classify(dx = -59f, dy = 10f, minDistancePx = minDistance))
    }

    @Test
    fun classify_selectsDominantAxisDirection() {
        // Given
        val minDistance = 60f

        // When / Then
        assertEquals(SwipeDirection.UP, SwipeDirection.classify(dx = 15f, dy = -120f, minDistancePx = minDistance))
        assertEquals(SwipeDirection.DOWN, SwipeDirection.classify(dx = -20f, dy = 110f, minDistancePx = minDistance))
        assertEquals(SwipeDirection.LEFT, SwipeDirection.classify(dx = -130f, dy = 25f, minDistancePx = minDistance))
        assertEquals(SwipeDirection.RIGHT, SwipeDirection.classify(dx = 140f, dy = -30f, minDistancePx = minDistance))
    }

    @Test
    fun buildSwipePoints_interpolatesFromStartToEndWithinNormalizedBounds() {
        // Given
        val direction = SwipeDirection.UP

        // When
        val points = ProjectionService.buildSwipePoints(direction, steps = 10)

        // Then
        assertEquals(11, points.size)
        assertEquals(direction.startX, points.first().first, 0.0001f)
        assertEquals(direction.startY, points.first().second, 0.0001f)
        assertEquals(direction.endX, points.last().first, 0.0001f)
        assertEquals(direction.endY, points.last().second, 0.0001f)
        assertTrue(points.all { (x, y) -> x in 0f..1f && y in 0f..1f })
        assertTrue(points.zipWithNext().all { (a, b) -> b.second < a.second })
    }
}
