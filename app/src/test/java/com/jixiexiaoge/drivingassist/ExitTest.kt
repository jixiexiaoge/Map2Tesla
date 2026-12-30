package com.jixiexiaoge.drivingassist

import org.junit.Assert.assertEquals
import org.junit.Test

class ExitTest {
    @Test
    fun closesMainAndPipWithoutStoppingHostOrBlankPackages() {
        // Given
        val closed = mutableListOf<String>()
        val targets = setOf("app.maps", "app.host", " ", "app.music")

        // When
        val failures = closeProjectedApps(targets, "app.host", closed::add)

        // Then
        assertEquals(listOf("app.maps", "app.music"), closed)
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun reportsRejectedAndDisconnectedAppsAndContinuesCleanup() {
        // Given
        val attempted = mutableListOf<String>()

        // When
        val failures = closeProjectedApps(setOf("app.one", "app.two", "app.three"), "app.host") {
            attempted.add(it)
            if (it == "app.one") error("disconnected")
            it == "app.three"
        }

        // Then
        assertEquals(listOf("app.one", "app.two", "app.three"), attempted)
        assertEquals(listOf("app.one", "app.two"), failures)
    }
}
