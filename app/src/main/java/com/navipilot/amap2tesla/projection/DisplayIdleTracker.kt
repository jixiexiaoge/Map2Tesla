package com.navipilot.amap2tesla.projection

/**
 * Tracks browser client inactivity and triggers virtual-display sleep after [graceMs].
 *
 * When the last browser client disconnects, the virtual display and encoder stay alive during
 * the grace window so quick reloads or brief screen switches recover instantaneously. Once the
 * grace window elapses with no active clients, [shouldRelease] returns `true` so the service can
 * tear down the virtual display, encoder, and WakeLock while keeping the lightweight HTTP server
 * listening for the next browser connection.
 */
class DisplayIdleTracker(
    val graceMs: Long = DEFAULT_GRACE_MS,
) {
    private var idleSinceMs: Long = 0L

    @Synchronized
    fun shouldRelease(nowMs: Long, hasActiveClients: Boolean): Boolean {
        if (hasActiveClients) {
            idleSinceMs = 0L
            return false
        }
        if (idleSinceMs == 0L) {
            idleSinceMs = nowMs
            return false
        }
        return nowMs - idleSinceMs >= graceMs
    }

    @Synchronized
    fun markActive() {
        idleSinceMs = 0L
    }

    @Synchronized
    fun markReleased() {
        idleSinceMs = 0L
    }

    @Synchronized
    fun idleElapsedMs(nowMs: Long): Long {
        if (idleSinceMs == 0L) return 0L
        return (nowMs - idleSinceMs).coerceAtLeast(0L)
    }

    companion object {
        const val DEFAULT_GRACE_MS = 60_000L
    }
}
