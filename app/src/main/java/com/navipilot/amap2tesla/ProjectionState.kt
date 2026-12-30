package com.navipilot.amap2tesla

object ProjectionState {
    private const val HEARTBEAT_EXPIRY_MS = 5_000L
    enum class Phase { IDLE, STARTING, WAITING, DESKTOP, LIVE, SLEEPING, RECOVERING }

    @Volatile
    var sleeping = false

    @Volatile
    var failureStage: String? = null

    fun reportFailure(stage: String, message: String) {
        failureStage = stage
        status = message
    }

    @Volatile
    private var confirmedDisplay: Int? = null

    @Volatile
    private var confirmedAt = -1L

    @Volatile
    private var desktopAt = -1L

    fun confirmDesktop(now: Long) {
        if (running && !sleeping && displayId != null) desktopAt = now
    }

    fun confirmFrame(id: Int, now: Long) {
        if (id != displayId || !running || sleeping) return
        confirmedDisplay = id
        confirmedAt = now
    }

    fun phase(now: Long): Phase = when {
        !running -> Phase.IDLE
        sleeping -> Phase.SLEEPING
        accessUrl == null -> Phase.STARTING
        displayId == null -> Phase.RECOVERING
        desktopAt >= 0 && desktopAt > confirmedAt && now - desktopAt in 0L..HEARTBEAT_EXPIRY_MS -> Phase.DESKTOP
        confirmedDisplay == displayId && now - confirmedAt in 0L..HEARTBEAT_EXPIRY_MS -> Phase.LIVE
        else -> Phase.WAITING
    }

    @Volatile
    var running = false

    @Volatile
    var status = "未启动"

    @Volatile
    var accessUrl: String? = null

    @Volatile
    var displayId: Int? = null
        set(value) {
            if (field != value) {
                confirmedDisplay = null
                desktopAt = -1L
            }
            field = value
        }

    @Volatile
    var width = 0

    @Volatile
    var height = 0

    @Volatile
    var densityDpi = 0

    @Volatile
    var targetFps = 0

    const val trialMode = false

    @Volatile
    var currentPackageName: String? = null

    @Volatile
    var currentActivityClassName: String? = null

    @Volatile
    var pipDisplayId: Int? = null

    @Volatile
    var pipPackageName: String? = null

    fun reset(statusText: String = "未启动", stage: String? = null) {
        running = false
        failureStage = stage
        sleeping = false
        confirmedDisplay = null
        confirmedAt = -1L
        status = statusText
        accessUrl = null
        displayId = null
        width = 0
        height = 0
        densityDpi = 0
        targetFps = 0
        currentPackageName = null
        currentActivityClassName = null
        pipDisplayId = null
        pipPackageName = null
    }
}
