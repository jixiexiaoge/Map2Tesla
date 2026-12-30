package com.navipilot.amap2tesla.projection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothAutoStartTest {
    @Test
    fun desktopGridGrowsAndPreservesSparseSlotsForBluetoothLaunch() {
        // Given
        val keys = (0..5).map { "slot_${it}_package" }.toSet()

        // When / Then
        assertEquals(0..8, StartupApp.slotIndices(keys))
        assertEquals(0..8, StartupApp.slotIndices(setOf("slot_8_package", "slot_9_dpi")))
        assertEquals(0..5, StartupApp.slotIndices(keys - "slot_2_package"))
    }

    @Test
    fun customAppSurvivesBluetoothStartupAndMissingPinNeverLaunchesAnotherApp() {
        // Given
        val slots = listOf("map", "music", "podcast")

        // When / Then
        assertEquals("music", StartupApp.choose(slots, null, "music", "map"))
        assertEquals("podcast", StartupApp.choose(slots, "podcast", "music", "map"))
        assertNull(StartupApp.choose(slots, "removed", "music", "map"))
        assertNull(StartupApp.choose(emptyList(), null, null, "map"))
    }

    @Test
    fun disconnectInvalidatesPendingStartupAndReconnectInvalidatesDelayedStop() {
        // Given
        val sessions = BluetoothSession()
        val start = sessions.advance()

        // When
        val stop = sessions.advance()
        assertFalse(sessions.isCurrent(start))
        assertTrue(sessions.isCurrent(stop))
        val reconnect = sessions.advance()

        // Then
        assertFalse(sessions.isCurrent(stop))
        assertFalse(sessions.isCurrent(start))
        assertTrue(sessions.isCurrent(reconnect))
    }


    @Test
    fun matchesConfiguredDevice_requiresEnabledAndCaseInsensitiveMacMatch() {
        // Given
        val enabledConfig = BluetoothAutoStartConfig(
            enabled = true,
            deviceAddress = "AA:BB:CC:DD:EE:FF",
            deviceName = "Model Y",
        )
        val disabledConfig = enabledConfig.copy(enabled = false)

        // When & Then
        assertTrue(BluetoothAutoStartPrefs.matchesConfiguredDevice(enabledConfig, "aa:bb:cc:dd:ee:ff"))
        assertTrue(BluetoothAutoStartPrefs.matchesConfiguredDevice(enabledConfig, " AA:BB:CC:DD:EE:FF "))
        assertFalse(BluetoothAutoStartPrefs.matchesConfiguredDevice(enabledConfig, "11:22:33:44:55:66"))
        assertFalse(BluetoothAutoStartPrefs.matchesConfiguredDevice(enabledConfig, null))
        assertFalse(BluetoothAutoStartPrefs.matchesConfiguredDevice(disabledConfig, "AA:BB:CC:DD:EE:FF"))
    }
}
