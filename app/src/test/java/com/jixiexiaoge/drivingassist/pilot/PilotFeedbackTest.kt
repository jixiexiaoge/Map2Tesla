package com.jixiexiaoge.drivingassist.pilot

import com.jixiexiaoge.drivingassist.data.CommaConnectionDisplay
import com.jixiexiaoge.drivingassist.data.CompactFrame
import com.jixiexiaoge.drivingassist.data.CompactTelemetryStore
import com.jixiexiaoge.drivingassist.data.NavigationReception
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PilotFeedbackTest {
    @Test
    fun independentExpiryNeverTurnsUnknownIntoInactive() {
        // Given
        val store = CompactTelemetryStore()
        val sample = store.accept(
            listOf(
                CompactFrame("carControl", 1, mapOf("latActive" to true, "longActive" to false)),
                CompactFrame("carrotMan", 1, mapOf("desiredSpeed" to 60, "desiredSource" to "roadLimit")),
                CompactFrame("carrotNavi", 1, mapOf(
                    "schemaVersion" to 1, "connected" to true,
                    "navigationStatus" to mapOf("offRoute" to false, "guidanceActive" to true),
                )),
            ), 0,
        )

        // When
        val online = CommaConnectionDisplay.Compact
        val fresh = requireNotNull(sample.pilotFeedback(online))
        val partial = requireNotNull(store.snapshot(500).pilotFeedback(online))
        val expired = requireNotNull(store.snapshot(1500).pilotFeedback(online))

        // Then
        assertEquals(true, fresh.latActive)
        assertEquals(false, fresh.longActive)
        assertEquals(NavigationReception.Guiding, fresh.navigation)
        assertNull(partial.longActive)
        assertEquals(60, partial.desiredSpeedKph)
        assertEquals("道路限速", partial.speedSourceLabel(false))
        assertNull(expired.desiredSpeedKph)
        assertEquals(NavigationReception.Unknown, expired.navigation)
        assertNull(sample.pilotFeedback(CommaConnectionDisplay.Timeout))
    }

    @Test
    fun alertTakesPriorityOverSectionAndLaneChange() {
        // Given
        val store = CompactTelemetryStore()
        val frames = listOf(
            CompactFrame("lateralPlan", 1, mapOf(
                "laneChangeState" to "preLaneChange", "laneChangeDirection" to "left",
            )),
            CompactFrame("carrotNavi", 1, mapOf(
                "schemaVersion" to 1, "connected" to true,
                "speed" to mapOf(
                    "sectionPresent" to true, "sectionActive" to true, "sectionSuspended" to false,
                    "sectionOffRoute" to false, "sectionAverageKph" to 72f, "sectionRemainingDistanceM" to 500f,
                ),
            )),
            CompactFrame("selfdriveState", 1, mapOf("alertText1" to "车端告警")),
        )

        // When
        val notices = frames.map {
            store.accept(listOf(it), 0).pilotFeedback(CommaConnectionDisplay.Compact)?.pilotNotice(false)
        }

        // Then
        assertEquals(listOf("← 准备变道", "区间测速 · 均速 72 km/h · 剩余 500 m", "车端告警"), notices)
    }
}
