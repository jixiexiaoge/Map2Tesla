package com.navipilot.amap2tesla.projection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayIdleTrackerTest {

    @Test
    fun shouldRelease_staysFalseWhileClientsAreActive() {
        // Given
        val tracker = DisplayIdleTracker(graceMs = 60_000L)

        // When / Then
        assertFalse(tracker.shouldRelease(nowMs = 1_000L, hasActiveClients = true))
        assertFalse(tracker.shouldRelease(nowMs = 120_000L, hasActiveClients = true))
        assertEquals(0L, tracker.idleElapsedMs(120_000L))
    }

    @Test
    fun shouldRelease_triggersOnlyAfterGraceWindowElapses() {
        // Given
        val tracker = DisplayIdleTracker(graceMs = 60_000L)

        // When / Then
        assertFalse(tracker.shouldRelease(nowMs = 10_000L, hasActiveClients = false))
        assertFalse(tracker.shouldRelease(nowMs = 69_999L, hasActiveClients = false))
        assertEquals(59_999L, tracker.idleElapsedMs(69_999L))
        assertTrue(tracker.shouldRelease(nowMs = 70_000L, hasActiveClients = false))
    }

    @Test
    fun shouldRelease_resetsGraceTimerWhenClientReconnects() {
        // Given
        val tracker = DisplayIdleTracker(graceMs = 60_000L)
        assertFalse(tracker.shouldRelease(nowMs = 10_000L, hasActiveClients = false))
        assertFalse(tracker.shouldRelease(nowMs = 55_000L, hasActiveClients = false))

        // When: client returns during grace window, then disconnects again
        assertFalse(tracker.shouldRelease(nowMs = 56_000L, hasActiveClients = true))
        assertFalse(tracker.shouldRelease(nowMs = 60_000L, hasActiveClients = false))

        // Then: full grace window must elapse from 60_000L
        assertFalse(tracker.shouldRelease(nowMs = 119_999L, hasActiveClients = false))
        assertTrue(tracker.shouldRelease(nowMs = 120_000L, hasActiveClients = false))
    }

    @Test
    fun markReleased_clearsIdleTimerForNextCycle() {
        // Given
        val tracker = DisplayIdleTracker(graceMs = 60_000L)
        assertFalse(tracker.shouldRelease(nowMs = 1_000L, hasActiveClients = false))
        assertTrue(tracker.shouldRelease(nowMs = 61_000L, hasActiveClients = false))

        // When
        tracker.markReleased()

        // Then
        assertEquals(0L, tracker.idleElapsedMs(62_000L))
        assertFalse(tracker.shouldRelease(nowMs = 62_000L, hasActiveClients = false))
        assertTrue(tracker.shouldRelease(nowMs = 122_000L, hasActiveClients = false))
    }
}
