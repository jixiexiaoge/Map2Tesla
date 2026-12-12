package com.navipilot.amap2tesla.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class LocalProjectionServerTest {

    @Test
    fun selectPreferredLanIpv4_prefersWifiOverCellularAndVpn() {
        // Given
        val candidates = listOf(
            "rmnet_data1" to ipv4("10.183.61.25"),
            "vgate0" to ipv4("172.30.224.201"),
            "wlan0" to ipv4("10.0.0.222"),
        )

        // When
        val selected = LocalProjectionServer.selectPreferredLanIpv4(candidates)

        // Then
        assertEquals("10.0.0.222", selected)
    }

    @Test
    fun selectPreferredLanIpv4_excludesTeslaVirtualIp() {
        // Given
        val candidates = listOf(
            "tun0" to ipv4("6.6.6.6"),
        )

        // When
        val selected = LocalProjectionServer.selectPreferredLanIpv4(candidates)

        // Then
        assertNull(selected)
    }

    private fun ipv4(host: String): Inet4Address = InetAddress.getByName(host) as Inet4Address
}
