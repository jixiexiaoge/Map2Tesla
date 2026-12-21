package com.jixiexiaoge.drivingassist.tripcenter

import java.io.File
import java.io.IOException
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripArchiveStoreTest {
    private val root = File("build", "trip-archive-test-${UUID.randomUUID()}")
    private val store = TripArchiveStore(root)

    @After
    fun cleanup() {
        root.deleteRecursively()
    }

    @Test
    fun manualConnectionOverridesBroadcastAndOfflineSelectionSurvivesAddressChanges() {
        // Given
        val broadcast = "10.0.0.1"
        val manual = tripArchiveDevice("http://10.0.0.002:7000/", broadcast)
        store.touchRoute(broadcast, "same-route", "first")
        store.touchRoute(manual, "same-route", "second")

        // When
        val devices = store.archivedDevices()

        // Then
        assertEquals(listOf(broadcast, "10.0.0.2"), devices.map { it.deviceId })
        assertEquals(manual, devices.selectArchive(manual)?.deviceId)
        assertEquals(broadcast, devices.selectArchive("unknown")?.deviceId)
        assertEquals("second", store.archivedRouteSummaries(manual).single().startAtLabel)
        assertEquals("first", store.archivedRouteSummaries(broadcast).single().startAtLabel)
    }

    @Test
    fun temporaryCleanupPreservesVideosReportsHudAndOtherDevices() {
        // Given
        val route = File(root, "a").resolve("trip").apply { mkdirs() }
        val saved = listOf("manifest.json", "report.json", "events.json", "seg_1.mp4", "hud_1.json")
        saved.forEach { route.resolve(it).writeText("{}") }
        route.resolve("seg_2.mp4.part").writeText("abc")
        route.resolve("report.json.tmp").writeText("ab")
        val other = root.resolve("b").apply { mkdirs() }.resolve("leftover.part").apply { writeText("def") }

        // When
        val before = store.archivedDevices().selectArchive("a")!!
        val freed = store.cleanTemporaryFiles("a")

        // Then
        assertEquals(1, before.routeCount)
        assertEquals(15L, before.bytes)
        assertEquals(5L, before.temporaryBytes)
        assertEquals(5L, freed)
        assertEquals(10L, store.archivedDevices().selectArchive("a")!!.bytes)
        assertEquals(saved.toSet(), route.list()!!.toSet())
        assertEquals("def", other.readText())
    }

    @Test
    fun deletingSelectedArchiveRefreshesOfflineDevicesAndRoutes() {
        // Given
        store.touchRoute("a", "first", null)
        store.touchRoute("a", "second", null)
        store.cacheReport("b", "report-only", "{}")
        val selected = store.archivedDevices().selectArchive("a")!!

        // When
        val freed = store.deleteOfflineArchive(selected)
        val remaining = store.archivedDevices()

        // Then
        assertEquals(2, selected.routeCount)
        assertEquals(selected.bytes, freed)
        assertTrue(store.archivedRouteSummaries("a").isEmpty())
        assertFalse(root.resolve("a").exists())
        assertEquals("b", remaining.selectArchive("a")?.deviceId)
        assertEquals("report-only", store.archivedRouteSummaries("b").single().routeId)
        store.deleteOfflineArchive(remaining.single())
        assertNull(store.archivedDevices().selectArchive("b"))
    }

    @Test
    fun changedArchiveRejectsStaleConfirmationRatherThanClaimingSuccess() {
        // Given
        store.touchRoute("a", "first", null)
        val confirmed = store.archivedDevices().single()
        store.touchRoute("a", "later", null)

        // When
        val result = runCatching { store.deleteOfflineArchive(confirmed) }

        // Then
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(2, store.archivedDevices().single().routeCount)
    }
}
