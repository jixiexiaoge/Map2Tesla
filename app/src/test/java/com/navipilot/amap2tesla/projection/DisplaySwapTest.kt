package com.navipilot.amap2tesla.projection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplaySwapTest {
    private val main = DisplayApp("map.app", "map.Main")
    private val pip = DisplayApp("music.app", null)

    @Test
    fun partialFailureRestoresBothOriginalActivities() {
        // Given
        val displays = mutableMapOf(true to main, false to pip)

        // When
        val success = swapDisplays(main, pip) { onMain, app ->
            displays[onMain] = app
            onMain || app != main
        }

        // Then
        assertFalse(success)
        assertEquals(main, displays[true])
        assertEquals(pip, displays[false])
    }

    @Test
    fun successfulSwapDoesNotRelaunchOriginalLayout() {
        // Given
        val launches = mutableListOf<Pair<Boolean, DisplayApp>>()

        // When
        val success = swapDisplays(main, pip) { onMain, app -> launches.add(onMain to app) }

        // Then
        assertTrue(success)
        assertEquals(listOf(true to pip, false to main), launches)
    }
}
