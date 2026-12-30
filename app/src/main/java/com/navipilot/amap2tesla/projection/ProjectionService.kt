package com.navipilot.amap2tesla.projection

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.core.content.ContextCompat
import com.navipilot.amap2tesla.ConnectionMode
import com.navipilot.amap2tesla.MapProjectionTarget
import com.navipilot.amap2tesla.ProjectionState
import com.navipilot.amap2tesla.network.TeslaVirtualIpService
import com.navipilot.amap2tesla.privileged.IPrivilegedDisplayService
import com.navipilot.amap2tesla.privileged.PrivilegedBridge
import com.jixiexiaoge.drivingassist.MainActivity
import com.navipilot.amap2tesla.server.ControlSink
import com.navipilot.amap2tesla.server.LocalProjectionServer
import com.navipilot.amap2tesla.server.ProjectionServerStatus
import com.navipilot.amap2tesla.video.LatestFrameStore
import com.navipilot.amap2tesla.video.MjpegEncoder
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred

enum class SwipeDirection(
    val label: String,
    val arrow: String,
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
) {
    UP("上滑", "↑", 0.50f, 0.72f, 0.50f, 0.28f),
    DOWN("下滑", "↓", 0.50f, 0.28f, 0.50f, 0.72f),
    LEFT("左滑", "←", 0.75f, 0.50f, 0.25f, 0.50f),
    RIGHT("右滑", "→", 0.25f, 0.50f, 0.75f, 0.50f);

    companion object {
        fun classify(dx: Float, dy: Float, minDistancePx: Float): SwipeDirection? {
            val absX = abs(dx)
            val absY = abs(dy)
            if (maxOf(absX, absY) < minDistancePx) return null
            return if (absX >= absY) {
                if (dx > 0f) RIGHT else LEFT
            } else {
                if (dy > 0f) DOWN else UP
            }
        }
    }
}

class ProjectionService : Service() {
    private val slotPrefs by lazy { getSharedPreferences("custom_projection_apps", Context.MODE_PRIVATE) }
    private val appCacheLock = Any()
    private var cachedApps: String? = null
    private val slotListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        synchronized(appCacheLock) { cachedApps = null }
    }
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            synchronized(appCacheLock) { cachedApps = null }
        }
    }
    private val frameStore = LatestFrameStore()
    private val pipFrameStore = LatestFrameStore()
    private val pipelineExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "Amap2Tesla-pipeline").apply { isDaemon = true }
        }
    private val pipExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "Amap2Tesla-pip").apply { isDaemon = true }
        }
    private val inputExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "Amap2Tesla-touchpad").apply { isDaemon = true }
        }
    private val touchpadGestureSeq = AtomicInteger(TOUCHPAD_GESTURE_ID_BASE)
    private var encoder: MjpegEncoder? = null
    private var pipEncoder: MjpegEncoder? = null
    private var server: LocalProjectionServer? = null
    @Volatile
    private var privileged: IPrivilegedDisplayService? = null
    private var privilegedBinder: IBinder? = null
    private var privilegedDeathRecipient: IBinder.DeathRecipient? = null
    @Volatile
    private var displayId: Int? = null
    @Volatile
    private var pipDisplayId: Int? = null
    @Volatile
    private var pipPackageName: String? = null
    @Volatile
    private var pipActivityClassName: String? = null
    @Volatile
    private var pipLandscape = false
    @Volatile
    private var pipStreamClientCount = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var quietSpeakerGuard: QuietSpeakerGuard? = null
    private var displayWatchdog: ScheduledExecutorService? = null
    private var privilegedReconnect: ScheduledExecutorService? = null
    private var autoStopExecutor: ScheduledExecutorService? = null
    private var autoStopFuture: java.util.concurrent.ScheduledFuture<*>? = null
    private val autoStopLock = Any()
    private val packageSwitchLock = Any()
    private val pipLock = Any()
    private val recentPackagesLock = Any()
    private val recentPackages = LinkedHashSet<String>()
    private val stopped = CompletableDeferred<Unit>()
    private val displayIdleTracker = DisplayIdleTracker()
    @Volatile
    private var displaySleeping = false
    @Volatile
    private var wakingDisplay = false
    @Volatile
    private var selfHealAttempts = 0
    @Volatile
    private var lastSelfHealAtMillis = 0L
    @Volatile
    private var connectingPrivileged = false
    @Volatile
    private var destroyed = false
    private var finalStatus = "已停止"
    private var finalFailureStage: String? = null
    private var startupStage = "DAEMON"
    private var connectionMode = ConnectionMode.LAN
    private var projectionTarget = MapProjectionTarget.AMAP_AUTO
    private var projectionPackageName = MapProjectionTarget.AMAP_AUTO.packageName
    private var projectionDisplayName = MapProjectionTarget.AMAP_AUTO.displayName
    private var projectionActivityClassName: String? = null
    @Volatile
    private var requestedWidth = DEFAULT_DISPLAY_WIDTH
    @Volatile
    private var requestedHeight = DEFAULT_DISPLAY_HEIGHT

    private fun detachPrivilegedBinder() {
        val binder = privilegedBinder
        val recipient = privilegedDeathRecipient
        privilegedBinder = null
        privilegedDeathRecipient = null
        privileged = null
        if (binder != null && recipient != null) {
            runCatching { binder.unlinkToDeath(recipient, 0) }
        }
    }

    private fun handlePrivilegedDeath() {
        if (destroyed) {
            Log.i(TAG, "Ignoring privileged daemon death after projection service stopped")
            return
        }
        Log.w(TAG, "Privileged daemon binder died; tearing down display and scheduling reconnect")
        detachPrivilegedBinder()
        connectingPrivileged = false
        displaySleeping = false
        ProjectionState.sleeping = false
        wakingDisplay = false
        displayIdleTracker.markReleased()
        displayWatchdog?.shutdownNow()
        displayWatchdog = null
        displayId = null
        ProjectionState.displayId = null
        CarNotificationStore.clear()
        runCatching { encoder?.close() }
        encoder = null
        teardownPipDisplay(remote = null)
        ProjectionState.status = "特权守护进程已断开，正在自动恢复"
        updateNotification(ProjectionState.status)
        schedulePrivilegedReconnect()
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = WeakReference(this)
        destroyed = false
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("正在准备增强投屏"))
        slotPrefs.registerOnSharedPreferenceChangeListener(slotListener)
        ContextCompat.registerReceiver(this, packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        wakeLock = (getSystemService(PowerManager::class.java))
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:projection")
            ?.apply { setReferenceCounted(false) }
        renewWakeLock()
        val wifiLockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = runCatching {
            applicationContext.getSystemService(WifiManager::class.java)
                ?.createWifiLock(wifiLockMode, "$packageName:projection-wifi")
                ?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
        }.onFailure { error ->
            Log.w(TAG, "Could not acquire Wi-Fi lock", error)
        }.getOrNull()
        quietSpeakerGuard = runCatching {
            QuietSpeakerGuard(applicationContext).also { it.start() }
        }.onFailure { error ->
            Log.w(TAG, "Could not start QuietSpeakerGuard", error)
        }.getOrNull()
    }

    private fun renewWakeLock() {
        runCatching {
            wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
        }.onFailure { error ->
            Log.w(TAG, "Could not acquire/renew wake lock", error)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
            fail("虚拟屏投屏仅支持 Android 10 及更高版本")
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                cancelAutoStopInternal()
                connectionMode = intent?.getStringExtra(EXTRA_CONNECTION_MODE)
                    ?.let { name -> ConnectionMode.entries.firstOrNull { it.name == name } }
                    ?: ConnectionMode.load(this)
                projectionTarget = intent?.getStringExtra(EXTRA_PROJECTION_TARGET)
                    ?.let { name -> MapProjectionTarget.entries.firstOrNull { it.name == name } }
                    ?: MapProjectionTarget.load(this)
                projectionPackageName = intent?.getStringExtra(EXTRA_TARGET_PACKAGE)
                    ?.takeIf { it.isNotBlank() }
                    ?: projectionTarget.packageName
                projectionDisplayName = intent?.getStringExtra(EXTRA_TARGET_DISPLAY_NAME)
                    ?.takeIf { it.isNotBlank() }
                    ?: projectionTarget.displayName
                projectionActivityClassName = intent?.getStringExtra(EXTRA_TARGET_ACTIVITY_CLASS)
                    ?.takeIf { it.isNotBlank() }
                ProjectionState.currentPackageName = projectionPackageName
                ProjectionState.currentActivityClassName = projectionActivityClassName
                requestedWidth = intent?.getIntExtra(EXTRA_DISPLAY_WIDTH, DEFAULT_DISPLAY_WIDTH)
                    ?.takeIf { it >= MIN_VIEWPORT_WIDTH }
                    ?: DEFAULT_DISPLAY_WIDTH
                requestedHeight = intent?.getIntExtra(EXTRA_DISPLAY_HEIGHT, DEFAULT_DISPLAY_HEIGHT)
                    ?.takeIf { it >= MIN_VIEWPORT_HEIGHT }
                    ?: DEFAULT_DISPLAY_HEIGHT
                if (connectionMode == ConnectionMode.TESLA && !TeslaVirtualIpService.isReady()) {
                    startupStage = "VPN_SETUP"
                    fail("Tesla 固定访问地址尚未就绪，请重新授权 VPN")
                } else {
                    bindPrivilegedService()
                }
            }
        }
        return START_REDELIVER_INTENT
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        destroyed = true
        CarNotificationStore.clear()
        slotPrefs.unregisterOnSharedPreferenceChangeListener(slotListener)
        unregisterReceiver(packageReceiver)
        if (activeInstance?.get() === this) {
            activeInstance = null
        }
        ProjectionState.status = "正在停止"
        displayWatchdog?.shutdownNow()
        displayWatchdog = null
        privilegedReconnect?.shutdownNow()
        privilegedReconnect = null
        synchronized(autoStopLock) {
            autoStopFuture?.cancel(false)
            autoStopFuture = null
            autoStopExecutor?.shutdownNow()
            autoStopExecutor = null
        }
        inputExecutor.shutdownNow()
        pipExecutor.shutdownNow()
        teardownPipDisplay(remote = privileged)
        displayId?.let { id -> runCatching { privileged?.releaseDisplay(id) } }
        displayId = null
        ProjectionState.displayId = null
        runCatching { server?.stop() }
        server = null
        runCatching { encoder?.close() }
        encoder = null
        pipelineExecutor.shutdownNow()
        connectingPrivileged = false
        detachPrivilegedBinder()
        runCatching { quietSpeakerGuard?.close() }
        quietSpeakerGuard = null
        wifiLock?.let { lock -> runCatching { if (lock.isHeld) lock.release() } }
        wifiLock = null
        wakeLock?.let { lock -> runCatching { if (lock.isHeld) lock.release() } }
        wakeLock = null
        ProjectionState.reset(finalStatus, finalFailureStage)
        if (connectionMode == ConnectionMode.TESLA) {
            TeslaVirtualIpService.stop(this)
        }
        super.onDestroy()
        stopped.complete(Unit)
    }

    private fun bindPrivilegedService(failIfUnavailable: Boolean = true) {
        if (destroyed || connectingPrivileged || privileged != null) return
        if (pipelineExecutor.isShutdown) return
        ProjectionState.running = true
        startupStage = "DAEMON"
        ProjectionState.status = "正在连接内置特权守护进程"
        connectingPrivileged = true
        try {
            pipelineExecutor.execute {
                try {
                    if (destroyed) return@execute
                    val binders = PrivilegedBridge.acquireDaemonBinders(
                        this,
                        timeoutMs = 4_000L
                    )
                    if (destroyed) return@execute
                    if (binders == null) {
                        connectingPrivileged = false
                        if (failIfUnavailable) {
                            fail("未激活内置虚拟屏服务，请先在首页开启无线调试并点击激活")
                        } else {
                            Log.w(TAG, "Privileged daemon unavailable during reconnect")
                        }
                        return@execute
                    }
                    val binder = binders.display.asBinder()
                    val deathRecipient = IBinder.DeathRecipient { handlePrivilegedDeath() }
                    runCatching { binder.linkToDeath(deathRecipient, 0) }
                    privilegedBinder = binder
                    privilegedDeathRecipient = deathRecipient
                    privileged = binders.display
                    connectingPrivileged = false
                    privilegedReconnect?.shutdownNow()
                    privilegedReconnect = null
                    Log.i(TAG, "Privileged daemon connected via PrivilegedBridge")
                    startProjectionPipeline()
                } catch (error: Throwable) {
                    connectingPrivileged = false
                    if (failIfUnavailable && !destroyed) {
                        fail("特权服务连接失败：${error.rootMessage()}")
                    } else {
                        Log.w(TAG, "Privileged daemon reconnect failed", error)
                    }
                }
            }
        } catch (error: RejectedExecutionException) {
            connectingPrivileged = false
            if (failIfUnavailable && !destroyed) {
                fail("特权服务连接任务未能提交：${error.rootMessage()}")
            }
        }
    }

    private fun schedulePrivilegedReconnect() {
        if (destroyed || privilegedReconnect != null) return
        privilegedReconnect = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "Amap2Tesla-privileged-reconnect").apply { isDaemon = true }
        }.also { executor ->
            executor.scheduleWithFixedDelay(
                {
                    if (destroyed || privileged != null) return@scheduleWithFixedDelay
                    bindPrivilegedService(failIfUnavailable = false)
                },
                PRIVILEGED_RECONNECT_DELAY_SECONDS,
                PRIVILEGED_RECONNECT_INTERVAL_SECONDS,
                TimeUnit.SECONDS,
            )
        }
    }

    private fun startProjectionPipeline() {
        if (destroyed || encoder != null || pipelineExecutor.isShutdown) return
        val remote = privileged ?: return
        try {
            pipelineExecutor.execute {
                if (destroyed) return@execute
                try {
                    if (connectionMode == ConnectionMode.TESLA) {
                        startupStage = "HOTSPOT"
                        ProjectionState.status = "正在自动开启手机热点"
                        updateNotification(ProjectionState.status)
                        val hotspotResult = remote.ensureWifiHotspotEnabled()
                        Log.i(TAG, "Hotspot preparation: $hotspotResult")
                        if (!hotspotResult.startsWith("READY:")) {
                            error(hotspotResult.removePrefix("ERROR:"))
                        }
                    }
                    startupStage = "DISPLAY_CHECK"
                    ProjectionState.status = "正在检测虚拟屏能力"
                    val probe = remote.probeCapabilities()
                    Log.i(TAG, "Capability probe: $probe")
                    if (!probe.startsWith("可用")) error(probe)

                    installDisplay(remote, requestedWidth, requestedHeight)

                    val activeServer = server ?: LocalProjectionServer.startWithFallback(
                        this,
                        frameStore,
                        object : ControlSink {
                            override fun onPointer(
                                gestureId: Int,
                                action: Int,
                                x: Float,
                                y: Float,
                                pointerId: Int
                            ): Boolean {
                                val targetDisplayId = displayId ?: return false
                                val activeRemote = privileged ?: return false
                                encoder?.notifyActivity()
                                return try {
                                    activeRemote.injectTouch(
                                        targetDisplayId,
                                        gestureId,
                                        action,
                                        x,
                                        y,
                                        pointerId
                                    )
                                } catch (error: Throwable) {
                                    Log.w(TAG, "Pointer injection failed", error)
                                    false
                                }
                            }

                            override fun onCancel(gestureId: Int) {
                                val targetDisplayId = displayId ?: return
                                val activeRemote = privileged ?: return
                                runCatching {
                                    activeRemote.cancelTouch(targetDisplayId, gestureId)
                                }.onFailure { error ->
                                    Log.w(TAG, "Pointer cancellation failed", error)
                                }
                            }

                            override fun onKey(keyCode: Int): Boolean {
                                val targetDisplayId = displayId ?: return false
                                val activeRemote = privileged ?: return false
                                encoder?.notifyActivity()
                                return try {
                                    activeRemote.injectKey(targetDisplayId, keyCode)
                                } catch (error: Throwable) {
                                    Log.w(TAG, "Key injection failed", error)
                                    false
                                }
                            }

                            override fun onViewport(width: Int, height: Int): Boolean {
                                return requestViewportResize(width, height)
                            }

                            override fun onLaunchPackage(
                                packageName: String,
                                activityClassName: String?,
                            ): Boolean {
                                return switchProjectionPackage(packageName, activityClassName)
                            }

                            override fun onPipPointer(
                                gestureId: Int,
                                action: Int,
                                x: Float,
                                y: Float,
                                pointerId: Int,
                            ): Boolean {
                                val targetDisplayId = pipDisplayId ?: return false
                                val activeRemote = privileged ?: return false
                                pipEncoder?.notifyActivity()
                                return try {
                                    activeRemote.injectTouch(
                                        targetDisplayId,
                                        gestureId + PIP_GESTURE_ID_OFFSET,
                                        action,
                                        x,
                                        y,
                                        pointerId,
                                    )
                                } catch (error: Throwable) {
                                    Log.w(TAG, "PiP pointer injection failed", error)
                                    false
                                }
                            }

                            override fun onPipCancel(gestureId: Int) {
                                val targetDisplayId = pipDisplayId ?: return
                                val activeRemote = privileged ?: return
                                runCatching {
                                    activeRemote.cancelTouch(
                                        targetDisplayId,
                                        gestureId + PIP_GESTURE_ID_OFFSET,
                                    )
                                }
                            }

                            override fun onPipKey(keyCode: Int): Boolean {
                                val targetDisplayId = pipDisplayId ?: return false
                                val activeRemote = privileged ?: return false
                                pipEncoder?.notifyActivity()
                                return try {
                                    activeRemote.injectKey(targetDisplayId, keyCode)
                                } catch (error: Throwable) {
                                    Log.w(TAG, "PiP key injection failed", error)
                                    false
                                }
                            }

                            override fun onOpenPipPackage(
                                packageName: String,
                                activityClassName: String?,
                            ): Boolean {
                                return openPipPackage(packageName, activityClassName)
                            }

                            override fun onClosePip(): Boolean {
                                return closePip()
                            }

                            override fun onSwapPip(): Boolean {
                                return swapMainAndPip()
                            }

                            override fun onTogglePipOrientation(): Boolean {
                                return togglePipOrientation()
                            }

                            override fun onForceStopPackage(packageName: String): Boolean {
                                return forceStopProjectedPackage(packageName)
                            }
                        },
                        statusProvider = {
                            ProjectionServerStatus(
                                running = ProjectionState.running,
                                message = ProjectionState.status,
                                displayId = ProjectionState.displayId,
                                width = ProjectionState.width,
                                height = ProjectionState.height,
                                densityDpi = ProjectionState.densityDpi,
                                targetFps = ProjectionState.targetFps,
                                trialMode = ProjectionState.trialMode,
                                interactive = true,
                                currentPackageName = projectionPackageName,
                                currentActivityClassName = projectionActivityClassName,
                                appsJson = synchronized(appCacheLock) {
                                    cachedApps ?: buildProjectionAppsJson().also { cachedApps = it }
                                },
                                pipDisplayId = pipDisplayId,
                                pipPackageName = pipPackageName,
                                pipWidth = if (pipDisplayId != null) pipDisplayWidth() else 0,
                                pipHeight = if (pipDisplayId != null) pipDisplayHeight() else 0,
                                pipLandscape = pipLandscape,
                                recentPackages = snapshotRecentPackages(),
                            )
                        },
                        pipFrameStore = pipFrameStore,
                        onPipStreamClientsChanged = { activeClients ->
                            pipStreamClientCount = activeClients
                            pipEncoder?.paused = activeClients <= 0
                        },
                        onStreamCongestion = { encoder?.reportCongestion() },
                        onPipStreamCongestion = { pipEncoder?.reportCongestion() },
                        onClientActivity = { wakeDisplayIfIdle() },
                    )
                    if (destroyed) {
                        activeServer.stop()
                        return@execute
                    }
                    server = activeServer
                    ProjectionState.accessUrl = activeServer.accessUrl(connectionMode)
                    ProjectionState.running = true
                    ProjectionState.status = "投屏已启动，等待车机浏览器"
                    StartupApp.rememberSuccess(this, projectionPackageName)
                    updateNotification("车机打开 ${ProjectionState.accessUrl}")
                } catch (error: Throwable) {
                    if (!destroyed) {
                        fail(error.rootMessage())
                    }
                }
            }
        } catch (error: RejectedExecutionException) {
            if (!destroyed) {
                fail("投屏启动任务未能提交：${error.rootMessage()}")
            }
        }
    }

    private fun requestViewportResize(width: Int, height: Int): Boolean {
        if (width < MIN_VIEWPORT_WIDTH || height < MIN_VIEWPORT_HEIGHT) return false
        Log.i(
            TAG,
            "Ignoring viewport resize ${width}x${height}; display is locked at " +
                "${requestedWidth}x${requestedHeight} @ ${DISPLAY_DENSITY_DPI}dpi"
        )
        return true
    }

    private fun installDisplay(
        remote: IPrivilegedDisplayService,
        width: Int,
        height: Int
    ) {
        displayWatchdog?.shutdownNow()
        displayWatchdog = null
        val previousMainId = displayId
        displayId = null
        ProjectionState.displayId = null
        CarNotificationStore.clear()
        if (previousMainId != null) {
            runCatching { remote.releaseDisplay(previousMainId) }
        }
        frameStore.clear()

        val newEncoder = MjpegEncoder(
            width = width,
            height = height,
            frameStore = frameStore,
            fps = DISPLAY_FPS,
            quality = JPEG_QUALITY
        )
        try {
            startupStage = "DISPLAY_CREATE"
            ProjectionState.status = "正在创建 ${width}×${height} ${projectionDisplayName}虚拟屏"
            val newDisplayId = remote.createVirtualDisplay(
                "MapProjection",
                width,
                height,
                DISPLAY_DENSITY_DPI,
                DISPLAY_FPS.toFloat(),
                newEncoder.surface
            )
            if (newDisplayId < 0) error("系统未能创建虚拟 Display")

            startupStage = "APP_LAUNCH"
            ProjectionState.status = "正在虚拟屏中启动${projectionDisplayName}"
            ProjectionState.densityDpi = DISPLAY_DENSITY_DPI
            applySlotDensity(remote, newDisplayId, projectionPackageName)
            if (!launchProjectionTarget(remote, newDisplayId)) {
                val detail = runCatching { remote.lastLaunchError }.getOrNull()?.takeIf { it.isNotBlank() }
                remote.releaseDisplay(newDisplayId)
                val msg = if (detail != null) {
                    "无法在虚拟屏启动${projectionDisplayName}：$detail"
                } else {
                    "无法在虚拟屏启动${projectionDisplayName}"
                }
                error(msg)
            }

            recordRecentPackage(projectionPackageName)
            val oldEncoder = encoder
            encoder = newEncoder
            displayId = newDisplayId
            ProjectionState.displayId = newDisplayId
            ProjectionState.width = width
            ProjectionState.height = height
            ProjectionState.targetFps = DISPLAY_FPS
            runCatching { oldEncoder?.close() }
            displaySleeping = false
            ProjectionState.sleeping = false
            displayIdleTracker.markActive()
            Log.i(TAG, "Virtual display ready: id=$newDisplayId ${width}x$height")
            startDisplayWatchdog(newDisplayId, remote)
            startupStage = "SERVER"
        } catch (error: Throwable) {
            newEncoder.close()
            throw error
        }
    }

    private fun startDisplayWatchdog(
        expectedDisplayId: Int,
        remote: IPrivilegedDisplayService
    ) {
        displayWatchdog?.shutdownNow()
        displayWatchdog = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "Amap2Tesla-display-watchdog").apply { isDaemon = true }
        }.also { executor ->
            executor.scheduleWithFixedDelay(
                {
                    if (!ProjectionState.running || displayId != expectedDisplayId) {
                        return@scheduleWithFixedDelay
                    }
                    val activeServer = server
                    if (activeServer != null &&
                        displayIdleTracker.shouldRelease(
                            nowMs = SystemClock.elapsedRealtime(),
                            hasActiveClients = activeServer.hasActiveClients(),
                        )
                    ) {
                        enterIdleSleep(remote)
                        return@scheduleWithFixedDelay
                    }
                    renewWakeLock()
                    encoder?.tickQuality()
                    pipEncoder?.tickQuality()
                    checkStreamHealthAndSelfHeal(expectedDisplayId, remote)
                    try {
                        val result = projectionActivityClassName?.let { className ->
                            remote.ensureActivityOnDisplay(
                                expectedDisplayId,
                                projectionPackageName,
                                className,
                            )
                        } ?: remote.ensurePackageOnDisplay(
                            expectedDisplayId,
                            projectionPackageName,
                        )
                        when (result) {
                            1 -> {
                                Log.w(TAG, "$projectionDisplayName task returned to display $expectedDisplayId")
                                updateNotification("已自动恢复${projectionDisplayName}虚拟屏")
                            }
                            0 -> Unit
                            else -> Log.w(TAG, "$projectionDisplayName display watchdog failed: $result")
                        }
                    } catch (error: Throwable) {
                        Log.w(TAG, "$projectionDisplayName display watchdog error", error)
                    }
                    val activePipId = pipDisplayId
                    val activePipPkg = pipPackageName
                    if (activePipId != null && !activePipPkg.isNullOrBlank()) {
                        runCatching {
                            val pipAct = pipActivityClassName
                            if (pipAct != null) {
                                remote.ensureActivityOnDisplay(activePipId, activePipPkg, pipAct)
                            } else {
                                remote.ensurePackageOnDisplay(activePipId, activePipPkg)
                            }
                        }.onFailure { error ->
                            Log.w(TAG, "PiP display watchdog error", error)
                        }
                    }
                },
                WATCHDOG_INITIAL_DELAY_SECONDS,
                WATCHDOG_INTERVAL_SECONDS,
                TimeUnit.SECONDS
            )
        }
    }

    private fun enterIdleSleep(remote: IPrivilegedDisplayService) {
        if (destroyed || displaySleeping || !ProjectionState.running) return
        runCatching {
            pipelineExecutor.execute {
                if (destroyed || displaySleeping || !ProjectionState.running) return@execute
                if (server?.hasActiveClients() == true) {
                    displayIdleTracker.markActive()
                    return@execute
                }
                displaySleeping = true
                ProjectionState.sleeping = true
                displayIdleTracker.markReleased()
                displayWatchdog?.shutdownNow()
                displayWatchdog = null
                teardownPipDisplay(remote)
                runCatching { encoder?.close() }
                encoder = null
                frameStore.clear()
                val activeDisplayId = displayId
                displayId = null
                ProjectionState.displayId = null
                CarNotificationStore.clear()
                if (activeDisplayId != null) {
                    runCatching { remote.releaseDisplay(activeDisplayId) }.onFailure { error ->
                        Log.w(TAG, "Idle sleep releaseDisplay failed", error)
                    }
                }
                wakeLock?.let { lock ->
                    runCatching { if (lock.isHeld) lock.release() }
                }
                ProjectionState.status = "待机省电中（车机打开浏览器自动唤醒）"
                updateNotification("待机省电中，车机打开 ${ProjectionState.accessUrl} 自动唤醒")
                Log.i(
                    TAG,
                    "Virtual display released for idle power saving (grace=${displayIdleTracker.graceMs}ms)"
                )
            }
        }
    }

    private fun wakeDisplayIfIdle() {
        displayIdleTracker.markActive()
        if (!displaySleeping || wakingDisplay || destroyed || !ProjectionState.running) return
        wakingDisplay = true
        val submitted = runCatching {
            pipelineExecutor.execute {
                try {
                    if (destroyed || !displaySleeping || !ProjectionState.running) return@execute
                    val activeRemote = privileged ?: return@execute
                    Log.i(TAG, "Waking virtual display on browser client activity")
                    ProjectionState.status = "检测到车机连接，正在唤醒虚拟屏"
                    ProjectionState.sleeping = false
                    renewWakeLock()
                    installDisplay(activeRemote, requestedWidth, requestedHeight)
                    displaySleeping = false
                    ProjectionState.status = "投屏运行中（已自动唤醒）"
                    updateNotification("车机打开 ${ProjectionState.accessUrl}")
                } catch (error: Throwable) {
                    Log.e(TAG, "Failed to wake virtual display from idle sleep", error)
                    if (!destroyed) {
                        ProjectionState.status = "自动唤醒失败：${error.rootMessage()}"
                        updateNotification(ProjectionState.status)
                    }
                } finally {
                    wakingDisplay = false
                }
            }
            true
        }.getOrDefault(false)
        if (!submitted) {
            wakingDisplay = false
        }
    }

    private fun fail(message: String) {
        Log.e(TAG, message)
        finalStatus = "错误：$message"
        finalFailureStage = startupStage
        ProjectionState.running = false
        ProjectionState.reportFailure(startupStage, finalStatus)
        updateNotification("启动失败：$message")
        stopSelf()
    }

    private fun createNotificationChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Amap2Tesla 投屏",
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    private fun buildNotification(content: String): android.app.Notification {
        val activity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, ProjectionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return android.app.Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mapmode)
            .setContentTitle("Amap2Tesla")
            .setContentText(content)
            .setContentIntent(activity)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", stop)
            .build()
    }

    private fun updateNotification(content: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(content))
    }

    private fun applySlotDensity(
        remote: IPrivilegedDisplayService,
        targetDisplayId: Int,
        packageName: String,
    ) {
        val prefs = slotPrefs
        var targetDpi = DISPLAY_DENSITY_DPI
        for (slotIndex in StartupApp.slotIndices(prefs.all.keys)) {
            val slotPkg = prefs.getString("slot_${slotIndex}_package", null)
            if (slotPkg == packageName) {
                val customDpi = prefs.getInt("slot_${slotIndex}_dpi", 0)
                if (customDpi in 120..480) {
                    targetDpi = customDpi
                }
                break
            }
        }
        if (ProjectionState.densityDpi == targetDpi) return
        runCatching {
            if (remote.setDisplayDensity(targetDisplayId, targetDpi)) {
                ProjectionState.densityDpi = targetDpi
            } else {
                Log.w(TAG, "Display rejected $targetDpi dpi for $packageName")
            }
        }.onFailure { error ->
            Log.w(TAG, "Could not apply density $targetDpi for $packageName", error)
        }
    }

    private fun launchProjectionTarget(
        remote: IPrivilegedDisplayService,
        targetDisplayId: Int,
    ): Boolean {
        return projectionActivityClassName?.let { className ->
            remote.launchActivity(targetDisplayId, projectionPackageName, className)
        } ?: remote.launchPackage(targetDisplayId, projectionPackageName)
    }

    private fun switchProjectionPackage(
        packageName: String,
        activityClassName: String?,
    ): Boolean {
        synchronized(packageSwitchLock) {
            val targetDisplayId = displayId ?: return false
            val remote = privileged ?: return false
            val previousPackage = projectionPackageName
            if (packageName == previousPackage &&
                activityClassName == projectionActivityClassName
            ) {
                return true
            }
            if (!isPackageInstalled(packageName)) {
                Log.w(TAG, "Cannot launch uninstalled package $packageName")
                return false
            }
            if (packageName == pipPackageName) {
                closePip()
            }

            displayWatchdog?.shutdownNow()
            displayWatchdog = null
            Log.i(
                TAG,
                "Switching projection package from $previousPackage to $packageName " +
                    "on display $targetDisplayId"
            )
            val launched = runCatching {
                applySlotDensity(remote, targetDisplayId, packageName)
                if (activityClassName == null) {
                    remote.launchPackage(targetDisplayId, packageName)
                } else {
                    remote.launchActivity(targetDisplayId, packageName, activityClassName)
                }
            }.onFailure { error ->
                Log.e(TAG, "Could not launch $packageName", error)
            }.getOrDefault(false)
            if (!launched) {
                applySlotDensity(remote, targetDisplayId, previousPackage)
                val detail = runCatching { remote.lastLaunchError }.getOrNull()?.takeIf { it.isNotBlank() }
                if (detail != null) {
                    ProjectionState.status = "切换 $packageName 失败：$detail"
                }
                startDisplayWatchdog(targetDisplayId, remote)
                return false
            }

            projectionPackageName = packageName
            projectionActivityClassName = activityClassName
            StartupApp.rememberSuccess(this, packageName)
            recordRecentPackage(packageName)
            ProjectionState.currentPackageName = packageName
            ProjectionState.currentActivityClassName = activityClassName
            projectionDisplayName = runCatching {
                packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager).toString()
            }.getOrDefault(packageName)
            startDisplayWatchdog(targetDisplayId, remote)

            updateNotification("已在车机虚拟屏切换至 $projectionDisplayName")
            return true
        }
    }

    private fun recordRecentPackage(packageName: String) {
        if (packageName.isBlank() || packageName == this.packageName) return
        projectedApps.add(packageName)
        synchronized(recentPackagesLock) {
            recentPackages.remove(packageName)
            recentPackages.add(packageName)
            while (recentPackages.size > MAX_RECENT_PACKAGES) {
                val oldest = recentPackages.firstOrNull() ?: break
                recentPackages.remove(oldest)
            }
        }
    }

    private fun snapshotRecentPackages(): List<String> =
        synchronized(recentPackagesLock) { recentPackages.toList().reversed() }

    private fun forceStopProjectedPackage(packageName: String): Boolean {
        if (packageName.isBlank() || packageName == this.packageName) return false
        val remote = privileged ?: return false
        synchronized(recentPackagesLock) { recentPackages.remove(packageName) }
        if (packageName == pipPackageName) {
            closePip()
        }
        val stopped = runCatching { remote.forceStopPackage(packageName) }
            .onFailure { error -> Log.w(TAG, "forceStopPackage($packageName) failed", error) }
            .getOrDefault(false)
        if (packageName == projectionPackageName) {
            val fallback = snapshotRecentPackages().firstOrNull { isPackageInstalled(it) }
                ?: projectionTarget.packageName.takeIf { it != packageName && isPackageInstalled(it) }
            if (fallback != null) {
                switchProjectionPackage(fallback, null)
            }
        }
        if (stopped) projectedApps.remove(packageName)
        return stopped
    }

    private fun checkStreamHealthAndSelfHeal(
        expectedDisplayId: Int,
        remote: IPrivilegedDisplayService,
    ) {
        val activeEncoder = encoder ?: return
        val hasClients = server?.hasActiveStreamClients() == true
        if (!hasClients) {
            selfHealAttempts = 0
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        val metrics = frameStore.metrics()
        val blackMs = activeEncoder.blackScreenDurationMillis(now)
        val stalled = metrics.sequence > 0L && metrics.frameAgeMillis > STREAM_STALL_THRESHOLD_MS
        val blackScreen = blackMs >= BLACK_SCREEN_THRESHOLD_MS
        if (!stalled && !blackScreen) {
            selfHealAttempts = 0
            return
        }
        if (selfHealAttempts >= MAX_SELF_HEAL_ATTEMPTS) return
        if (now - lastSelfHealAtMillis < SELF_HEAL_COOLDOWN_MS) return
        selfHealAttempts++
        lastSelfHealAtMillis = now
        val reason = if (blackScreen) "blackScreen=${blackMs}ms" else "frameAge=${metrics.frameAgeMillis}ms"
        Log.w(TAG, "Stream self-heal #$selfHealAttempts triggered ($reason), relaunching $projectionPackageName")
        runCatching {
            activeEncoder.notifyActivity()
            launchProjectionTarget(remote, expectedDisplayId)
        }.onFailure { error ->
            Log.w(TAG, "Stream self-heal relaunch failed", error)
        }
    }

    private fun buildProjectionAppsJson(): String {
        val array = org.json.JSONArray()
        val prefs = slotPrefs
        for (slotIndex in StartupApp.slotIndices(prefs.all.keys)) {
            val pkg = prefs.getString("slot_${slotIndex}_package", null)?.takeIf { it.isNotBlank() }
            if (pkg != null) {
                val installed = isPackageInstalled(pkg)
                val label = if (installed) {
                    runCatching {
                        packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString()
                    }.getOrDefault(prefs.getString("slot_${slotIndex}_label", null) ?: pkg)
                } else {
                    prefs.getString("slot_${slotIndex}_label", null) ?: "自定义 ${slotIndex + 1}"
                }
                array.put(
                    org.json.JSONObject()
                        .put("displayName", label)
                        .put("packageName", pkg)
                        .put("installed", installed)
                        .put("badge", label.take(1).ifBlank { "A" })
                )
            } else {
                array.put(
                    org.json.JSONObject()
                        .put("displayName", "自定义 ${slotIndex + 1}")
                        .put("packageName", "custom.placeholder.$slotIndex")
                        .put("installed", false)
                        .put("badge", "+")
                )
            }
        }
        return array.toString()
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        return runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0)
            }
        }.isSuccess
    }

    private fun openPipPackage(
        packageName: String,
        activityClassName: String?,
    ): Boolean {
        if (destroyed || pipExecutor.isShutdown) return false
        if (packageName.isBlank() || packageName == projectionPackageName) {
            Log.w(TAG, "Rejected PiP launch for $packageName (same as main or blank)")
            return false
        }
        if (!isPackageInstalled(packageName)) {
            Log.w(TAG, "Cannot launch uninstalled PiP package $packageName")
            return false
        }
        val remote = privileged ?: return false
        return try {
            pipExecutor.execute {
                synchronized(pipLock) {
                    if (destroyed) return@synchronized
                    val activeRemote = privileged ?: return@synchronized
                    val existingId = pipDisplayId
                    val targetId = if (existingId != null && pipEncoder != null) {
                        existingId
                    } else {
                        val width = pipDisplayWidth()
                        val height = pipDisplayHeight()
                        pipFrameStore.clear()
                        val newEncoder = MjpegEncoder(
                            width = width,
                            height = height,
                            frameStore = pipFrameStore,
                            fps = PIP_DISPLAY_FPS,
                            quality = PIP_JPEG_QUALITY,
                        )
                        val createdId = try {
                            activeRemote.createVirtualDisplay(
                                "PipProjection",
                                width,
                                height,
                                PIP_DISPLAY_DENSITY_DPI,
                                PIP_DISPLAY_FPS.toFloat(),
                                newEncoder.surface,
                            )
                        } catch (error: Throwable) {
                            Log.e(TAG, "Failed to create PiP virtual display", error)
                            newEncoder.close()
                            return@synchronized
                        }
                        if (createdId < 0) {
                            newEncoder.close()
                            return@synchronized
                        }
                        pipEncoder = newEncoder
                        pipDisplayId = createdId
                        ProjectionState.pipDisplayId = createdId
                        createdId
                    }

                    val launched = runCatching {
                        if (activityClassName == null) {
                            activeRemote.launchPackage(targetId, packageName)
                        } else {
                            activeRemote.launchActivity(targetId, packageName, activityClassName)
                        }
                    }.onFailure { error ->
                        Log.e(TAG, "Could not launch PiP package $packageName", error)
                    }.getOrDefault(false)

                    if (!launched) {
                        if (existingId == null) {
                            teardownPipDisplay(activeRemote)
                        }
                        return@synchronized
                    }
                    recordRecentPackage(packageName)
                    pipPackageName = packageName
                    pipActivityClassName = activityClassName
                    ProjectionState.pipPackageName = packageName
                    pipEncoder?.paused = false
                    Log.i(TAG, "PiP virtual display ready: id=$targetId pkg=$packageName")
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    private fun closePip(): Boolean {
        val remote = privileged
        if (pipExecutor.isShutdown) {
            teardownPipDisplay(remote)
            return true
        }
        return try {
            pipExecutor.execute {
                teardownPipDisplay(privileged ?: remote)
            }
            true
        } catch (_: RejectedExecutionException) {
            teardownPipDisplay(remote)
            true
        }
    }

    private fun pipDisplayWidth(): Int =
        if (pipLandscape) PIP_DISPLAY_HEIGHT else PIP_DISPLAY_WIDTH

    private fun pipDisplayHeight(): Int =
        if (pipLandscape) PIP_DISPLAY_WIDTH else PIP_DISPLAY_HEIGHT

    private data class Layout(
        val remote: IPrivilegedDisplayService,
        val mainId: Int,
        val pipId: Int,
        val main: DisplayApp,
        val pip: DisplayApp,
    )

    private fun currentLayout(): Layout? {
        val remote = privileged
        val mainId = displayId
        val pipId = pipDisplayId
        val pipPkg = pipPackageName
        if (remote == null || mainId == null) return null
        return if (pipId == null || pipPkg == null) null else Layout(
            remote,
            mainId,
            pipId,
            DisplayApp(projectionPackageName, projectionActivityClassName),
            DisplayApp(pipPkg, pipActivityClassName),
        )
    }

    private fun swapMainAndPip(): Boolean {
        if (destroyed || pipExecutor.isShutdown) return false
        val layout = currentLayout() ?: return false
        return try {
            pipExecutor.execute {
                synchronized(packageSwitchLock) {
                    synchronized(pipLock) {
                        if (!destroyed && layout == currentLayout()) performSwap(layout)
                    }
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    private fun performSwap(layout: Layout) {
        val remote = layout.remote
        val mainId = layout.mainId
        val main = layout.main
        val pip = layout.pip
        displayWatchdog?.shutdownNow()
        try {
            val swapped = swapDisplays(main, pip) { onMain, app ->
                val id = if (onMain) mainId else layout.pipId
                runCatching {
                    if (onMain) applySlotDensity(remote, id, app.pkg)
                    app.activity?.let { remote.launchActivity(id, app.pkg, it) }
                        ?: remote.launchPackage(id, app.pkg)
                }.onFailure { Log.e(TAG, "Swap failed on display $id", it) }.getOrDefault(false)
            }
            if (destroyed || currentLayout() != layout) return
            if (swapped) {
                projectionPackageName = pip.pkg
                projectionActivityClassName = pip.activity
                projectionDisplayName = resolveDisplayName(pip.pkg)
                StartupApp.rememberSuccess(this, pip.pkg)
                ProjectionState.currentPackageName = pip.pkg
                ProjectionState.currentActivityClassName = pip.activity
                pipPackageName = main.pkg
                pipActivityClassName = main.activity
                ProjectionState.pipPackageName = main.pkg
                ProjectionState.status = "主副屏已交换"
                encoder?.notifyActivity()
                pipEncoder?.notifyActivity()
            } else {
                ProjectionState.status = "主副屏交换失败，正在恢复原布局"
            }
        } finally {
            if (!destroyed && privileged === remote && displayId == mainId) startDisplayWatchdog(mainId, remote)
        }
    }

    private fun togglePipOrientation(): Boolean {
        if (destroyed || pipExecutor.isShutdown) return false
        val activePkg = pipPackageName ?: return false
        val activeActivity = pipActivityClassName
        if (privileged == null) return false
        return try {
            pipExecutor.execute {
                synchronized(pipLock) {
                    if (destroyed) return@synchronized
                    val remote = privileged ?: return@synchronized
                    val nextLandscape = !pipLandscape
                    val oldId = pipDisplayId
                    val oldEncoder = pipEncoder
                    pipDisplayId = null
                    pipEncoder = null
                    ProjectionState.pipDisplayId = null
                    runCatching { oldEncoder?.close() }
                    pipFrameStore.clear()
                    if (oldId != null) {
                        runCatching { remote.releaseDisplay(oldId) }
                    }
                    pipLandscape = nextLandscape
                    val width = pipDisplayWidth()
                    val height = pipDisplayHeight()
                    val newEncoder = MjpegEncoder(
                        width = width,
                        height = height,
                        frameStore = pipFrameStore,
                        fps = PIP_DISPLAY_FPS,
                        quality = PIP_JPEG_QUALITY,
                    )
                    val createdId = try {
                        remote.createVirtualDisplay(
                            "PipProjection",
                            width,
                            height,
                            PIP_DISPLAY_DENSITY_DPI,
                            PIP_DISPLAY_FPS.toFloat(),
                            newEncoder.surface,
                        )
                    } catch (error: Throwable) {
                        Log.e(TAG, "Failed to recreate PiP virtual display for orientation", error)
                        newEncoder.close()
                        pipLandscape = !nextLandscape
                        return@synchronized
                    }
                    if (createdId < 0) {
                        newEncoder.close()
                        pipLandscape = !nextLandscape
                        return@synchronized
                    }
                    pipEncoder = newEncoder
                    pipDisplayId = createdId
                    ProjectionState.pipDisplayId = createdId
                    runCatching {
                        if (activeActivity == null) {
                            remote.launchPackage(createdId, activePkg)
                        } else {
                            remote.launchActivity(createdId, activePkg, activeActivity)
                        }
                    }.onFailure { error ->
                        Log.e(TAG, "Failed to relaunch $activePkg after PiP orientation toggle", error)
                    }
                    newEncoder.paused = pipStreamClientCount <= 0
                    newEncoder.notifyActivity()
                    Log.i(TAG, "Toggled PiP orientation: landscape=$pipLandscape (${width}x$height)")
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    private fun resolveDisplayName(packageName: String): String {
        return runCatching {
            val appInfo = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString().takeIf { it.isNotBlank() }
        }.getOrNull() ?: packageName
    }

    private fun scheduleAutoStopInternal(delayMs: Long) {
        if (destroyed) return
        val clampedDelay = delayMs.coerceAtLeast(1_000L)
        synchronized(autoStopLock) {
            autoStopFuture?.cancel(false)
            val executor = autoStopExecutor ?: Executors.newSingleThreadScheduledExecutor { task ->
                Thread(task, "Amap2Tesla-autostop").apply { isDaemon = true }
            }.also { autoStopExecutor = it }
            val seconds = (clampedDelay / 1_000L).coerceAtLeast(1L)
            ProjectionState.status = "车机蓝牙已断开，${seconds}秒后自动停止投屏"
            updateNotification(ProjectionState.status)
            autoStopFuture = executor.schedule(
                {
                    if (!destroyed) {
                        Log.i(TAG, "Auto-stopping projection after Bluetooth disconnect grace period")
                        finalStatus = "车机蓝牙已断开，已自动停止"
                        stopSelf()
                    }
                },
                clampedDelay,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun cancelAutoStopInternal() {
        synchronized(autoStopLock) {
            val pending = autoStopFuture
            autoStopFuture = null
            if (pending != null && pending.cancel(false) && !destroyed && ProjectionState.running) {
                ProjectionState.status = "车机蓝牙已重连，继续投屏"
                updateNotification("车机打开 ${ProjectionState.accessUrl}")
            }
        }
    }

    private fun teardownPipDisplay(remote: IPrivilegedDisplayService?) {
        synchronized(pipLock) {
            val id = pipDisplayId
            pipDisplayId = null
            pipPackageName = null
            pipActivityClassName = null
            pipLandscape = false
            ProjectionState.pipDisplayId = null
            ProjectionState.pipPackageName = null
            runCatching { pipEncoder?.close() }
            pipEncoder = null
            pipFrameStore.clear()
            if (id != null && remote != null) {
                runCatching { remote.releaseDisplay(id) }
            }
        }
    }

    private fun performSwipe(
        direction: SwipeDirection,
        targetPip: Boolean = false,
    ): Boolean {
        if (destroyed || inputExecutor.isShutdown) return false
        val targetDisplayId = (if (targetPip) pipDisplayId else displayId) ?: return false
        val activeRemote = privileged ?: return false
        if (targetPip) pipEncoder?.notifyActivity() else encoder?.notifyActivity()
        return try {
            inputExecutor.execute {
                val points = buildSwipePoints(direction)
                val gestureId = touchpadGestureSeq.incrementAndGet()
                var started = false
                try {
                    val first = points.first()
                    started = activeRemote.injectTouch(
                        targetDisplayId,
                        gestureId,
                        MotionEvent.ACTION_DOWN,
                        first.first,
                        first.second,
                        0,
                    )
                    if (!started) return@execute
                    for (index in 1 until points.size - 1) {
                        if (destroyed) {
                            runCatching { activeRemote.cancelTouch(targetDisplayId, gestureId) }
                            return@execute
                        }
                        Thread.sleep(SWIPE_STEP_DELAY_MS)
                        val (x, y) = points[index]
                        activeRemote.injectTouch(
                            targetDisplayId,
                            gestureId,
                            MotionEvent.ACTION_MOVE,
                            x,
                            y,
                            0,
                        )
                    }
                    Thread.sleep(SWIPE_STEP_DELAY_MS)
                    val last = points.last()
                    activeRemote.injectTouch(
                        targetDisplayId,
                        gestureId,
                        MotionEvent.ACTION_UP,
                        last.first,
                        last.second,
                        0,
                    )
                } catch (_: InterruptedException) {
                    if (started) runCatching { activeRemote.cancelTouch(targetDisplayId, gestureId) }
                    Thread.currentThread().interrupt()
                } catch (error: Throwable) {
                    if (started) runCatching { activeRemote.cancelTouch(targetDisplayId, gestureId) }
                    Log.w(TAG, "Touchpad swipe failed: $direction", error)
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    private fun performBack(): Boolean {
        if (destroyed || inputExecutor.isShutdown) return false
        val targetDisplayId = displayId ?: return false
        val activeRemote = privileged ?: return false
        encoder?.notifyActivity()
        return try {
            inputExecutor.execute {
                runCatching {
                    activeRemote.injectKey(targetDisplayId, KeyEvent.KEYCODE_BACK)
                }.onFailure { error ->
                    Log.w(TAG, "Touchpad back key failed", error)
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    companion object {
        @Volatile
        private var activeInstance: WeakReference<ProjectionService>? = null
        // The service can be recreated when switching apps. Keep successful launches until explicit exit.
        private val projectedApps = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

        internal suspend fun stopForExit(context: Context): Set<String> {
            val service = activeInstance?.get()
            stop(context)
            service?.stopped?.await()
            return projectedApps.toSet().also { projectedApps.clear() }
        }
        private const val TOUCHPAD_GESTURE_ID_BASE = 10_000
        private const val PIP_GESTURE_ID_OFFSET = 5_000
        internal const val SWIPE_STEPS = 10
        private const val SWIPE_STEP_DELAY_MS = 16L
        const val PIP_DISPLAY_WIDTH = 432
        const val PIP_DISPLAY_HEIGHT = 768
        private const val PIP_DISPLAY_DENSITY_DPI = 180
        private const val PIP_DISPLAY_FPS = 12
        private const val PIP_JPEG_QUALITY = 76

        internal fun buildSwipePoints(
            direction: SwipeDirection,
            steps: Int = SWIPE_STEPS,
        ): List<Pair<Float, Float>> {
            val count = steps.coerceAtLeast(2)
            return List(count + 1) { index ->
                val t = index.toFloat() / count.toFloat()
                val x = direction.startX + (direction.endX - direction.startX) * t
                val y = direction.startY + (direction.endY - direction.startY) * t
                x to y
            }
        }

        fun swipe(direction: SwipeDirection, targetPip: Boolean = false): Boolean =
            activeInstance?.get()?.performSwipe(direction, targetPip) == true

        fun sendBack(): Boolean =
            activeInstance?.get()?.performBack() == true

        fun scheduleAutoStop(delayMs: Long = 30_000L): Boolean {
            val service = activeInstance?.get() ?: return false
            service.scheduleAutoStopInternal(delayMs)
            return true
        }

        fun cancelAutoStop(): Boolean {
            val service = activeInstance?.get() ?: return false
            service.cancelAutoStopInternal()
            return true
        }

        fun syncQuietSpeaker() {
            activeInstance?.get()?.quietSpeakerGuard?.syncVolumeState()
        }

        private const val CHANNEL_ID = "navipilot_amap_projection"
        private const val TAG = "Amap2TeslaService"
        private const val NOTIFICATION_ID = 7101
        private const val ACTION_START = "com.jixiexiaoge.drivingassist.AMAP_PROJECTION_START"
        private const val ACTION_STOP = "com.jixiexiaoge.drivingassist.AMAP_PROJECTION_STOP"
        private const val EXTRA_CONNECTION_MODE = "connection_mode"
        private const val EXTRA_PROJECTION_TARGET = "projection_target"
        private const val EXTRA_TARGET_PACKAGE = "target_package"
        private const val EXTRA_TARGET_DISPLAY_NAME = "target_display_name"
        private const val EXTRA_TARGET_ACTIVITY_CLASS = "target_activity_class"
        private const val EXTRA_DISPLAY_WIDTH = "display_width"
        private const val EXTRA_DISPLAY_HEIGHT = "display_height"
        const val DEFAULT_DISPLAY_WIDTH = 1168
        const val DEFAULT_DISPLAY_HEIGHT = 912
        private const val MIN_VIEWPORT_WIDTH = 320
        private const val MIN_VIEWPORT_HEIGHT = 240
        private const val DISPLAY_DENSITY_DPI = 240
        private const val DISPLAY_FPS = 15
        private const val JPEG_QUALITY = 86
        private const val WATCHDOG_INITIAL_DELAY_SECONDS = 2L
        private const val WATCHDOG_INTERVAL_SECONDS = 2L
        private const val WAKE_LOCK_TIMEOUT_MS = 4L * 60L * 60L * 1000L
        private const val PRIVILEGED_RECONNECT_DELAY_SECONDS = 1L
        private const val PRIVILEGED_RECONNECT_INTERVAL_SECONDS = 2L
        private const val MAX_RECENT_PACKAGES = 12
        private const val BLACK_SCREEN_THRESHOLD_MS = 6_000L
        private const val STREAM_STALL_THRESHOLD_MS = 5_000L
        private const val SELF_HEAL_COOLDOWN_MS = 20_000L
        private const val MAX_SELF_HEAL_ATTEMPTS = 2

        fun start(
            context: Context,
            mode: ConnectionMode = ConnectionMode.load(context),
            target: MapProjectionTarget = MapProjectionTarget.load(context),
            targetPackageName: String = target.packageName,
            targetDisplayName: String = target.displayName,
            targetActivityClassName: String? = null,
            displayWidth: Int = DEFAULT_DISPLAY_WIDTH,
            displayHeight: Int = DEFAULT_DISPLAY_HEIGHT,
        ) {
            ConnectionMode.save(context, mode)
            ProjectionState.failureStage = null
            MapProjectionTarget.save(context, target)
            context.startForegroundService(
                Intent(context, ProjectionService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_CONNECTION_MODE, mode.name)
                    .putExtra(EXTRA_PROJECTION_TARGET, target.name)
                    .putExtra(EXTRA_TARGET_PACKAGE, targetPackageName)
                    .putExtra(EXTRA_TARGET_DISPLAY_NAME, targetDisplayName)
                    .putExtra(EXTRA_TARGET_ACTIVITY_CLASS, targetActivityClassName)
                    .putExtra(EXTRA_DISPLAY_WIDTH, displayWidth)
                    .putExtra(EXTRA_DISPLAY_HEIGHT, displayHeight)
            )
            ProjectionState.running = true
            ProjectionState.status = "正在启动服务"
            ProjectionState.currentPackageName = targetPackageName
            ProjectionState.currentActivityClassName = targetActivityClassName
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ProjectionService::class.java))
        }

    }
}

private fun Throwable.rootMessage(): String {
    var current: Throwable = this
    while (current.cause != null) current = current.cause!!
    return current.message ?: current.javaClass.simpleName
}

internal data class DisplayApp(val pkg: String, val activity: String?)

internal fun swapDisplays(main: DisplayApp, pip: DisplayApp, launch: (Boolean, DisplayApp) -> Boolean): Boolean {
    if (launch(true, pip) && launch(false, main)) return true
    // Even a failed vendor launch can have moved an existing task.
    launch(true, main)
    launch(false, pip)
    return false
}
