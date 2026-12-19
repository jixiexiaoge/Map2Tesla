package com.navipilot.amap2tesla.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubUpdateManagerTest {

    @Test
    fun isRemoteNewer_comparesNumericSegmentsAndStripsLeadingV() {
        // Given / When / Then
        assertTrue(GitHubUpdateManager.isRemoteNewer("6.3", "v7.0"))
        assertTrue(GitHubUpdateManager.isRemoteNewer("7.0", "7.1.0"))
        assertFalse(GitHubUpdateManager.isRemoteNewer("7.0", "v7.0"))
        assertFalse(GitHubUpdateManager.isRemoteNewer("7.0", "6.9"))
    }

    @Test
    fun selectBestApkAsset_prefersMatchingAbiOverUniversal() {
        // Given
        val assets = listOf(
            Triple("map2tesla-7.0-armeabi-v7a.apk", "https://example.com/v7a.apk", 100L),
            Triple("map2tesla-7.0-arm64-v8a.apk", "https://example.com/v8a.apk", 200L),
            Triple("map2tesla-7.0-universal.apk", "https://example.com/universal.apk", 300L),
        )

        // When
        val arm64 = GitHubUpdateManager.selectBestApkAsset(assets, listOf("arm64-v8a", "armeabi-v7a"))
        val x86Fallback = GitHubUpdateManager.selectBestApkAsset(assets, listOf("x86_64"))

        // Then
        assertEquals("https://example.com/v8a.apk", arm64?.second)
        assertEquals("https://example.com/universal.apk", x86Fallback?.second)
    }
}
