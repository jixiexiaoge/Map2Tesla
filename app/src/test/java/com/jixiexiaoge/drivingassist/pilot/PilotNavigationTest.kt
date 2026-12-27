package com.jixiexiaoge.drivingassist.pilot

import com.jixiexiaoge.drivingassist.CarrotManFields
import com.jixiexiaoge.drivingassist.navigation.NaviSourceTracker
import com.jixiexiaoge.drivingassist.navigation.NaviV2Constants.STALE_TIMEOUT_MS
import com.navipilot.amap2tesla.projection.PilotMapPreference
import com.navipilot.amap2tesla.projection.RunMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PilotNavigationTest {
    private val fields = CarrotManFields(
        isNavigating = true, nTBTTurnType = 2, nTBTDist = 500,
        nRoadLimitSpeed = 60, nSdiSpeedLimit = 80, noaRouteGeneration = 1,
    )
    private val tracker = NaviSourceTracker()

    private fun frame(
        now: Long,
        pref: PilotMapPreference = PilotMapPreference.AUTO,
        tencentAge: Long? = null,
        enabled: Boolean = true,
        reset: Long = 0,
    ) = resolvePilotNavigation(pref, fields, tracker.snapshot(), tencentAge, now, enabled, reset)

    @Test
    fun replayPolicyUsesReceiptNotPreviousOutputOrCamera() {
        // Given
        tracker.update("navigation_status", "guidance_current", nowMs = 100)
        tracker.updateRoadSpeedLimit(40, 1, 100, policyLimitKph = 60)

        // When
        val first = frame(100)
        val repeated = frame(600)
        val disabled = frame(700, enabled = false)
        val reenabled = frame(800, reset = 750)

        // Then
        assertEquals(60, first.amapLimit?.policyLimitKph)
        assertEquals(first.amapLimit, repeated.amapLimit)
        assertEquals(40, disabled.amapLimit?.limitKph)
        assertNull(disabled.amapLimit?.policyLimitKph)
        assertNull(reenabled.amapLimit?.policyLimitKph)
        assertEquals(40, tracker.snapshot().roadSpeedLimit?.limitKph)
        tracker.invalidate("road_limit")
        assertNull(frame(900).amapLimit)
    }

    @Test
    fun replayLocksIgnoreOtherSourceAndStaleTurns() {
        // Given
        tracker.update("navigation_status", nowMs = 100)
        assertNull(frame(100).source)
        assertNull(frame(100, PilotMapPreference.AMAP, tencentAge = 0).source)
        tracker.update("guidance_current", nowMs = 100)
        tracker.updateRoadSpeedLimit(40, 1, 100, policyLimitKph = 60)

        // When
        val locked = frame(200, PilotMapPreference.AMAP, tencentAge = 1)
        val switched = frame(200, tencentAge = 1)
        val idle = frame(300, PilotMapPreference.TENCENT)

        // Then
        assertEquals(RunMode.AMAP, locked.source)
        assertEquals(100L, locked.ageMs)
        assertEquals(RunMode.TENCENT, switched.source)
        assertNull(switched.amapLimit)
        assertNull(idle.source)
        assertNull(idle.ageMs)
        assertNull(idle.amapLimit)
        assertNull(frame(101 + STALE_TIMEOUT_MS, tencentAge = STALE_TIMEOUT_MS + 1).source)
        tracker.stopNavigation(400)
        assertNull(frame(400).source)
    }

    @Test
    fun replayLimitAndPolicyExpireIndependentlyOfNavigation() {
        // Given
        tracker.update("navigation_status", "guidance_current", nowMs = 300)
        tracker.updateRoadSpeedLimit(100, 1, 200, policyLimitKph = 70, policyReceivedAtMs = 100)

        // When
        val rawOnly = frame(101 + STALE_TIMEOUT_MS)
        val expired = frame(201 + STALE_TIMEOUT_MS)

        // Then
        assertNull(rawOnly.amapLimit?.policyLimitKph)
        assertEquals(100, rawOnly.amapLimit?.limitKph)
        assertEquals(RunMode.AMAP, expired.source)
        assertNull(expired.amapLimit)
        fields.noaRouteGeneration = 2
        assertNull(frame(300).amapLimit)
    }
}
