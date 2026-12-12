package com.navipilot.amap2tesla.privileged

import com.navipilot.amap2tesla.projection.ProjectionService
import org.junit.Assert.assertEquals
import org.junit.Test

class PrivilegedContractTest {
    @Test
    fun daemonTcpPort_isolatesReleaseAndDebugPortsFromCpdazi() {
        // Given / When / Then
        assertEquals(18091, PrivilegedContract.daemonTcpPort("com.jixiexiaoge.map2tesla"))
        assertEquals(18092, PrivilegedContract.daemonTcpPort("com.jixiexiaoge.map2tesla.debug"))
    }

    @Test
    fun parseInterfaceVersion_extractsVersionOrReturnsZero() {
        // Given
        val valid = "可用：uid=2000, sdk=35, iface=2"
        val legacy = "可用：uid=2000, sdk=35"

        // When / Then
        assertEquals(2, parseInterfaceVersion(valid))
        assertEquals(0, parseInterfaceVersion(legacy))
        assertEquals(0, parseInterfaceVersion(""))
    }

    @Test
    fun parseDaemonReply_parsesValidOkReplyAndRejectsMalformedLines() {
        // Given
        val line = "OK pid=4321 uid=2000 iface=2"

        // When
        val parsed = PrivilegedBridge.parseDaemonReply(line)
        val err = PrivilegedBridge.parseDaemonReply("ERR bad_token")
        val stale = PrivilegedBridge.parseDaemonReply("STALE iface=1 uid=2000 pid=99")

        // Then
        assertEquals(true, parsed.ok)
        assertEquals(false, parsed.stale)
        assertEquals(4321, parsed.pid)
        assertEquals(2000, parsed.uid)
        assertEquals(2, parsed.ifaceVersion)
        assertEquals(false, err.ok)
        assertEquals(false, err.stale)
        assertEquals(false, stale.ok)
        assertEquals(true, stale.stale)
        assertEquals(1, stale.ifaceVersion)
    }

    @Test
    fun projectionService_locksDefaultResolutionToTeslaDedicatedDimensions() {
        // Given / When / Then
        assertEquals(1168, ProjectionService.DEFAULT_DISPLAY_WIDTH)
        assertEquals(912, ProjectionService.DEFAULT_DISPLAY_HEIGHT)
        assertEquals(0, ProjectionService.DEFAULT_DISPLAY_WIDTH % 16)
        assertEquals(0, ProjectionService.DEFAULT_DISPLAY_HEIGHT % 16)
    }
}
