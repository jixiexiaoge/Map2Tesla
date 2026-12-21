package com.navipilot.amap2tesla.update

import android.app.Notification
import com.navipilot.amap2tesla.projection.CarNotificationStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V83EnhancementsTest {
    @Test
    fun bannerRedactsTitleAndBodyUnlessExplicitlyEnabled() {
        // Given / When
        val hidden = CarNotificationStore.publish("msg.app", "Chat", "Name", "Body")
        val visible = CarNotificationStore.publish("msg.app", "Chat", "Name", "Body", includeContent = true)
        CarNotificationStore.clear()

        // Then
        assertEquals("Chat", hidden.appName)
        assertEquals("", hidden.title)
        assertEquals("", hidden.text)
        assertEquals("Name", visible.title)
        assertEquals("Body", visible.text)
        assertNull(CarNotificationStore.currentActive())
    }

    @Test
    fun buildCandidateDownloadUrls_addsDomesticMirrorsForGithubUrls() {
        // Given
        val raw = "https://github.com/jixiexiaoge/Map2Tesla/releases/download/v8.3/Map2Tesla-v8.3-arm64.apk"

        // When
        val candidates = GitHubUpdateManager.buildCandidateDownloadUrls(raw)

        // Then
        assertEquals(raw, candidates.first())
        assertTrue(candidates.size >= 4)
        assertTrue(candidates.drop(1).all { it.endsWith(raw) })
    }

    @Test
    fun carNotificationStore_filtersOngoingAndSelfAndExpiresAfterTtl() {
        // Given
        CarNotificationStore.clear()
        val own = "com.jixiexiaoge.map2tesla"

        // When / Then: filter checks
        assertFalse(CarNotificationStore.shouldForward(own, own, 0, "Hi", "Self"))
        assertFalse(CarNotificationStore.shouldForward(own, "com.tencent.mm", Notification.FLAG_ONGOING_EVENT, "通话中", ""))
        assertFalse(CarNotificationStore.shouldForward(own, "com.tencent.mm", 0, "", ""))
        assertTrue(CarNotificationStore.shouldForward(own, "com.tencent.mm", 0, "张三", "到哪了？"))

        // When / Then: publish & TTL
        val now = 100_000L
        CarNotificationStore.publish("com.tencent.mm", "微信", "张三", "到哪了？", nowMs = now)
        assertNotNull(CarNotificationStore.currentActive(nowMs = now + 5_000L))
        assertNull(CarNotificationStore.currentActive(nowMs = now + 9_000L))
    }
}
