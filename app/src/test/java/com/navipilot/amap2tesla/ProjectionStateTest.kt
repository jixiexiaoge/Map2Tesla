package com.navipilot.amap2tesla

import com.navipilot.amap2tesla.ProjectionState.Phase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ProjectionStateTest {
    @After
    fun cleanup() = ProjectionState.reset()

    @Test
    fun desktopHeartbeatIsNotAVideoConfirmationAndExpires() {
        // Given
        ProjectionState.running = true
        ProjectionState.accessUrl = "local"
        ProjectionState.displayId = 2
        ProjectionState.confirmFrame(2, 100)

        // When
        ProjectionState.confirmDesktop(200)

        // Then
        assertEquals(Phase.DESKTOP, ProjectionState.phase(300))
        assertEquals(Phase.WAITING, ProjectionState.phase(6_000))
        ProjectionState.confirmFrame(2, 6_100)
        assertEquals(Phase.LIVE, ProjectionState.phase(6_200))
    }

    @Test
    fun liveRequiresRecentBrowserConfirmationForCurrentDisplay() {
        // Given
        ProjectionState.running = true
        assertEquals(Phase.STARTING, ProjectionState.phase(0))
        ProjectionState.accessUrl = "local"
        ProjectionState.displayId = 2

        // When
        ProjectionState.confirmFrame(1, 100)
        assertEquals(Phase.WAITING, ProjectionState.phase(100))
        ProjectionState.confirmFrame(2, 200)

        // Then
        assertEquals(Phase.LIVE, ProjectionState.phase(300))
        assertEquals(Phase.WAITING, ProjectionState.phase(6_000))
        ProjectionState.displayId = null
        assertEquals(Phase.RECOVERING, ProjectionState.phase(6_000))
        ProjectionState.sleeping = true
        assertEquals(Phase.SLEEPING, ProjectionState.phase(6_000))
    }
}
