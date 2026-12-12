package com.navipilot.amap2tesla.projection

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.navipilot.amap2tesla.BuildConfig
import com.navipilot.amap2tesla.ConnectionMode
import com.navipilot.amap2tesla.MainActivity
import com.navipilot.amap2tesla.ProjectionState
import com.navipilot.amap2tesla.network.TeslaVirtualIpService
import com.navipilot.amap2tesla.privileged.IPrivilegedDisplayService
import com.navipilot.amap2tesla.privileged.PrivilegedDisplayService
import com.navipilot.amap2tesla.server.ControlSink
import com.navipilot.amap2tesla.server.LocalProjectionServer
import com.navipilot.amap2tesla.video.LatestFrameStore
import com.navipilot.amap2tesla.video.MjpegEncoder
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class ProjectionService : Service() {
    private val frameStore = LatestFrameStore()
    private val pipelineExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "Amap2Tesla-pipeline").apply { isDaemon = true }
        }
    private var encoder: MjpegEncoder? = null
    private var server: LocalProjectionServer? = null
    private var privileged: IPrivilegedDisplayService? = null
    @Volatile
    private var displayId: Int? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var displayWatchdog: ScheduledExecutorService? = null
    private var userServiceBound = false
    private var finalStatus = "已停止"
    private var connectionMode = ConnectionMode.LAN
    @Volatile
    private var requestedWidth = DEFAULT_DISPLAY_WIDTH
    @Volatile
    private var requestedHeight = DEFAULT_DISPLAY_HEIGHT

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(packageName, PrivilegedDisplayService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("privileged")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val userServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            Log.i(TAG, "Privileged service connected: $name")
            userServiceBound = true
            privileged = IPrivilegedDisplayService.Stub.asInterface(binder)
            startProjectionPipeline()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            Log.w(TAG, "Privileged service disconnected: $name")
            userServiceBound = false
            privileged = null
            fail("特权服务连接已断开")
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("正在准备增强投屏"))
        wakeLock = (getSystemService(PowerManager::class.java))
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:projection")
            .apply { acquire() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_STICKY
            }
            ACTION_START, null -> {
                connectionMode = intent?.getStringExtra(EXTRA_CONNECTION_MODE)
                    ?.let { name -> ConnectionMode.entries.firstOrNull { it.name == name } }
                    ?: ConnectionMode.load(this)
                if (connectionMode == ConnectionMode.TESLA && !TeslaVirtualIpService.isReady()) {
                    fail("Tesla 固定访问地址尚未就绪，请重新授权 VPN")
                } else {
                    bindPrivilegedService()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        ProjectionState.status = "正在停止"
        displayWatchdog?.shutdownNow()
        displayWatchdog = null
        displayId?.let { id -> runCatching { privileged?.releaseDisplay(id) } }
        displayId = null
        ProjectionState.displayId = null
        runCatching { server?.stop() }
        server = null
        runCatching { encoder?.close() }
        encoder = null
        pipelineExecutor.shutdownNow()
        if (userServiceBound) {
            runCatching { Shizuku.unbindUserService(userServiceArgs, userServiceConnection, true) }
        }
        userServiceBound = false
        privileged = null
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        ProjectionState.reset(finalStatus)
        if (connectionMode == ConnectionMode.TESLA) {
            TeslaVirtualIpService.stop(this)
        }
        super.onDestroy()
    }

    private fun bindPrivilegedService() {
        Log.i(
            TAG,
            "Binding privileged service: ping=${Shizuku.pingBinder()}, " +
                "permission=${runCatching { Shizuku.checkSelfPermission() }.getOrNull()}, " +
                "version=${runCatching { Shizuku.getVersion() }.getOrNull()}, " +
                "uid=${runCatching { Shizuku.getUid() }.getOrNull()}"
        )
        if (!Shizuku.pingBinder()) {
            fail("Shizuku / Stellar 未运行")
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            fail("尚未授权 Shizuku / Stellar")
            return
        }
        if (userServiceBound || privileged != null) return
        ProjectionState.running = true
        ProjectionState.status = "正在连接特权服务"
        try {
            Shizuku.bindUserService(userServiceArgs, userServiceConnection)
        } catch (error: Throwable) {
            fail("特权服务启动失败：${error.rootMessage()}")
        }
    }

    private fun startProjectionPipeline() {
        if (encoder != null) return
        val remote = privileged ?: return
        pipelineExecutor.execute {
            try {
                ProjectionState.status = "正在检测虚拟屏能力"
                val probe = remote.probeCapabilities()
                Log.i(TAG, "Capability probe: $probe")
                if (!probe.startsWith("可用")) error(probe)

                installDisplay(remote, requestedWidth, requestedHeight)

                val newServer = LocalProjectionServer.startWithFallback(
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
                            return try {
                                remote.injectTouch(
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
                            runCatching {
                                remote.cancelTouch(targetDisplayId, gestureId)
                            }.onFailure { error ->
                                Log.w(TAG, "Pointer cancellation failed", error)
                            }
                        }

                        override fun onKey(keyCode: Int): Boolean {
                            val targetDisplayId = displayId ?: return false
                            return try {
                                remote.injectKey(targetDisplayId, keyCode)
                            } catch (error: Throwable) {
                                Log.w(TAG, "Key injection failed", error)
                                false
                            }
                        }

                        override fun onViewport(width: Int, height: Int): Boolean {
                            return requestViewportResize(width, height)
                        }
                    }
                )
                server = newServer
                ProjectionState.accessUrl = newServer.accessUrl(connectionMode)
                ProjectionState.running = true
                ProjectionState.status = "投屏已启动，等待车机浏览器"
                updateNotification("车机打开 ${ProjectionState.accessUrl}")
            } catch (error: Throwable) {
                fail(error.rootMessage())
            }
        }
    }

    private fun requestViewportResize(width: Int, height: Int): Boolean {
        val size = normalizeViewport(width, height) ?: return false
        if (abs(size.width - requestedWidth) < MIN_RESIZE_DELTA &&
            abs(size.height - requestedHeight) < MIN_RESIZE_DELTA
        ) {
            return true
        }
        requestedWidth = size.width
        requestedHeight = size.height
        pipelineExecutor.execute {
            val remote = privileged ?: return@execute
            if (requestedWidth != size.width || requestedHeight != size.height) {
                return@execute
            }
            if (ProjectionState.width == size.width && ProjectionState.height == size.height) {
                return@execute
            }
            val previousWidth = ProjectionState.width.takeIf { it > 0 } ?: DEFAULT_DISPLAY_WIDTH
            val previousHeight = ProjectionState.height.takeIf { it > 0 } ?: DEFAULT_DISPLAY_HEIGHT
            ProjectionState.status = "正在适配浏览器 ${size.width}×${size.height}"
            try {
                installDisplay(remote, size.width, size.height)
                ProjectionState.status = "投屏已启动，已适配浏览器"
                updateNotification("已适配浏览器 ${size.width}×${size.height}")
            } catch (resizeError: Throwable) {
                Log.e(TAG, "Viewport resize failed; restoring previous display", resizeError)
                requestedWidth = previousWidth
                requestedHeight = previousHeight
                try {
                    installDisplay(remote, previousWidth, previousHeight)
                    ProjectionState.status = "浏览器尺寸适配失败，已恢复原尺寸"
                    updateNotification(ProjectionState.status)
                } catch (restoreError: Throwable) {
                    resizeError.addSuppressed(restoreError)
                    fail("浏览器尺寸适配失败：${resizeError.rootMessage()}")
                }
            }
        }
        return true
    }

    private fun installDisplay(
        remote: IPrivilegedDisplayService,
        width: Int,
        height: Int
    ) {
        displayWatchdog?.shutdownNow()
        displayWatchdog = null
        displayId = null
        ProjectionState.displayId = null
        frameStore.clear()

        val newEncoder = MjpegEncoder(
            width = width,
            height = height,
            frameStore = frameStore,
            fps = DISPLAY_FPS,
            quality = JPEG_QUALITY
        )
        try {
            ProjectionState.status = "正在创建 ${width}×${height} 高德虚拟屏"
            val newDisplayId = remote.createVirtualDisplay(
                "Amap2Tesla",
                width,
                height,
                DISPLAY_DENSITY_DPI,
                DISPLAY_FPS.toFloat(),
                newEncoder.surface
            )
            if (newDisplayId < 0) error("系统未能创建虚拟 Display")

            ProjectionState.status = "正在虚拟屏中启动高德"
            if (!remote.launchPackage(newDisplayId, AMAP_PACKAGE)) {
                remote.releaseDisplay(newDisplayId)
                error("无法在虚拟屏启动高德地图车机版")
            }

            val oldEncoder = encoder
            encoder = newEncoder
            displayId = newDisplayId
            ProjectionState.displayId = newDisplayId
            ProjectionState.width = width
            ProjectionState.height = height
            ProjectionState.densityDpi = DISPLAY_DENSITY_DPI
            ProjectionState.targetFps = DISPLAY_FPS
            runCatching { oldEncoder?.close() }
            Log.i(TAG, "Virtual display ready: id=$newDisplayId ${width}x$height")
            startDisplayWatchdog(newDisplayId, remote)
        } catch (error: Throwable) {
            newEncoder.close()
            throw error
        }
    }

    private fun normalizeViewport(width: Int, height: Int): DisplaySize? {
        if (width < MIN_VIEWPORT_WIDTH || height < MIN_VIEWPORT_HEIGHT) return null
        val scale = minOf(
            1.0,
            MAX_DISPLAY_WIDTH.toDouble() / width,
            MAX_DISPLAY_HEIGHT.toDouble() / height
        )
        val normalizedWidth = ((width * scale).toInt().coerceAtLeast(2) + 1) and -2
        val normalizedHeight = ((height * scale).toInt().coerceAtLeast(2) + 1) and -2
        return DisplaySize(normalizedWidth, normalizedHeight)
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
                    try {
                        when (val result = remote.ensurePackageOnDisplay(
                            expectedDisplayId,
                            AMAP_PACKAGE
                        )) {
                            1 -> {
                                Log.w(TAG, "Amap task returned to display $expectedDisplayId")
                                updateNotification("已自动恢复高德虚拟屏")
                            }
                            0 -> Unit
                            else -> Log.w(TAG, "Amap display watchdog failed: $result")
                        }
                    } catch (error: Throwable) {
                        Log.w(TAG, "Amap display watchdog error", error)
                    }
                },
                WATCHDOG_INITIAL_DELAY_SECONDS,
                WATCHDOG_INTERVAL_SECONDS,
                TimeUnit.SECONDS
            )
        }
    }

    private fun fail(message: String) {
        Log.e(TAG, message)
        finalStatus = "错误：$message"
        ProjectionState.running = false
        ProjectionState.status = finalStatus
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
            .setSmallIcon(com.navipilot.amap2tesla.R.drawable.ic_launcher)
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

    companion object {
        private const val CHANNEL_ID = "amap2tesla_projection"
        private const val TAG = "Amap2TeslaService"
        private const val NOTIFICATION_ID = 7101
        private const val ACTION_START = "com.navipilot.amap2tesla.START"
        private const val ACTION_STOP = "com.navipilot.amap2tesla.STOP"
        private const val EXTRA_CONNECTION_MODE = "connection_mode"
        private const val AMAP_PACKAGE = "com.autonavi.amapauto"
        private const val DEFAULT_DISPLAY_WIDTH = 1180
        private const val DEFAULT_DISPLAY_HEIGHT = 920
        private const val MIN_VIEWPORT_WIDTH = 320
        private const val MIN_VIEWPORT_HEIGHT = 240
        private const val MIN_RESIZE_DELTA = 8
        private const val MAX_DISPLAY_WIDTH = 1920
        private const val MAX_DISPLAY_HEIGHT = 1080
        private const val DISPLAY_DENSITY_DPI = 280
        private const val DISPLAY_FPS = 20
        private const val JPEG_QUALITY = 60
        private const val WATCHDOG_INITIAL_DELAY_SECONDS = 2L
        private const val WATCHDOG_INTERVAL_SECONDS = 3L

        fun start(context: Context, mode: ConnectionMode = ConnectionMode.load(context)) {
            ConnectionMode.save(context, mode)
            ProjectionState.running = true
            ProjectionState.status = "正在启动服务"
            context.startForegroundService(
                Intent(context, ProjectionService::class.java)
                    .setAction(ACTION_START)
                    .putExtra(EXTRA_CONNECTION_MODE, mode.name)
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ProjectionService::class.java))
        }
    }
}

private data class DisplaySize(val width: Int, val height: Int)

private fun Throwable.rootMessage(): String {
    var current: Throwable = this
    while (current.cause != null) current = current.cause!!
    return current.message ?: current.javaClass.simpleName
}
