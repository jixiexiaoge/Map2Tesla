package com.jixiexiaoge.drivingassist.pilot

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import com.jixiexiaoge.drivingassist.AmapBroadcastManager
import com.jixiexiaoge.drivingassist.AutoOvertakeManager
import com.jixiexiaoge.drivingassist.CarrotManFields
import com.jixiexiaoge.drivingassist.CarrotParamClient
import com.jixiexiaoge.drivingassist.LocationSensorManager
import com.jixiexiaoge.drivingassist.NetworkManager
import com.jixiexiaoge.drivingassist.SmartSpeedLimiter
import com.jixiexiaoge.drivingassist.data.CarrotDestinationClient
import com.jixiexiaoge.drivingassist.data.CarrotWsClient
import com.jixiexiaoge.drivingassist.data.CommaConnectionDisplay
import com.jixiexiaoge.drivingassist.data.CompactTelemetry
import com.jixiexiaoge.drivingassist.data.ConnectionState
import com.jixiexiaoge.drivingassist.data.DashboardSnapshot
import com.jixiexiaoge.drivingassist.data.DashboardStore
import com.jixiexiaoge.drivingassist.data.parseAtcMode
import com.jixiexiaoge.drivingassist.data.resolveCommaConnectionDisplay
import com.jixiexiaoge.drivingassist.data.roadLimitKph
import com.jixiexiaoge.drivingassist.data.toOvertakeInput
import com.jixiexiaoge.drivingassist.navigation.CoordinateConverter
import com.jixiexiaoge.drivingassist.navigation.DrivingMode
import com.jixiexiaoge.drivingassist.navigation.NaviSourceTracker
import com.jixiexiaoge.drivingassist.navigation.NaviStreamManager
import com.jixiexiaoge.drivingassist.navigation.NaviWebSocketV2Client
import com.jixiexiaoge.drivingassist.navigation.SavedDestinations
import com.jixiexiaoge.drivingassist.navigation.SavedPlace
import com.jixiexiaoge.drivingassist.tencentcar.TencentCarNavCommand
import com.jixiexiaoge.drivingassist.tencentcar.TencentCarReceiver
import com.jixiexiaoge.drivingassist.tencentcar.TencentNaviBridge
import com.jixiexiaoge.drivingassist.tencentcar.logcat.EngineLogProbe
import com.navipilot.amap2tesla.ProjectionState
import com.navipilot.amap2tesla.projection.PilotMapPreference
import com.navipilot.amap2tesla.projection.RunMode
import com.navipilot.amap2tesla.projection.RunModePrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 领航页面统一 UI 状态快照。
 */
internal data class PilotUiState(
    val running: Boolean = false,
    val mapPreference: PilotMapPreference = PilotMapPreference.AUTO,
    val activeMapSource: RunMode? = null,
    val lastNavDataAgeMs: Long? = null,
    val currentRoadName: String = "",
    val nextRoadName: String = "",
    val turnDistanceMeters: Int = 0,
    val turnIcon: Int = -1,
    val destinationName: String = "",
    val deviceIp: String? = null,
    val manualDeviceIp: String = "",
    val ws7000Connected: Boolean = false,
    val ws7714Connected: Boolean = false,
    val udp7706Active: Boolean = false,
    val connectionDisplay: CommaConnectionDisplay = CommaConnectionDisplay.Disconnected,
    val drivingMode: DrivingMode = DrivingMode.REGULAR_NOO,
    val atcMode: Int? = null,
    val dashboard: DashboardSnapshot? = null,
    val autoOvertakeEnabled: Boolean = false,
    val autoOvertakeStatus: String = "",
    val smartSpeedEnabled: Boolean = false,
    val smartSpeedRampEnabled: Boolean = true,
    val smartSpeedTargetKph: Int? = null,
    val smartSpeedReason: String = "",
    val savedPlaces: List<SavedPlace> = emptyList(),
    val voiceEnabled: Boolean = true,
    val locationPermissionGranted: Boolean = false,
    val statusBanner: String = "",
    val statusBannerSeq: Long = 0L,
)

/**
 * 领航功能进程级协调中枢（解耦于 MainActivity）。
 *
 * 统一编排：
 * - 高德车机版广播 + 腾讯车机版（广播 / AIDL / 特权 Logcat）双源自动识别；
 * - 局域网 OpenPilot 自动发现与 7000（遥测/参数/目的地）/ 7714（导航正文）/ 7706（心跳/控车/GPS兜底）三端口通信；
 * - 智能调速（SmartSpeedLimiter）、自动超车（AutoOvertakeManager）与常用地点管理。
 */
object PilotCoordinator {
    private const val TAG = "PilotCoordinator"
    private const val LOOP_INTERVAL_MS = 500L
    private const val PREFS_PILOT = "navipilot_pilot_prefs"
    private const val KEY_MANUAL_IP = "manual_device_ip"
    private const val KEY_SMART_SPEED = "smart_speed_enabled"
    private const val KEY_SMART_RAMP = "smart_speed_ramp"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var carrotManFields = mutableStateOf(CarrotManFields())
    private var naviSources = NaviSourceTracker()

    private val _uiState = MutableStateFlow(PilotUiState())
    internal val uiState: StateFlow<PilotUiState> = _uiState.asStateFlow()

    @Volatile private var appContext: Context? = null
    @Volatile private var started = false
    @Volatile private var tencentDestination = ""
    @Volatile private var activeSource: RunMode? = null
    @Volatile private var mapPreference: PilotMapPreference = PilotMapPreference.AUTO
    @Volatile private var connectedHost: String? = null
    @Volatile private var currentAtcMode: Int? = null
    @Volatile private var autoOvertakeEnabled = false
    @Volatile private var smartSpeedEnabled = false
    @Volatile private var smartSpeedRampEnabled = true
    private var policyResetMs = Long.MIN_VALUE
    @Volatile private var statusBanner: String = ""
    @Volatile private var statusBannerSeq: Long = 0L
    @Volatile private var lastOvertakeMessage: String = ""

    private fun isEn(): Boolean = appContext?.let { com.jixiexiaoge.drivingassist.AppLocale.isEnglish(it) } == true
    private fun tr(zh: String, en: String): String = if (isEn()) en else zh
    private fun setBanner(zh: String, en: String) {
        statusBanner = tr(zh, en)
        statusBannerSeq += 1L
    }

    fun getCurrentWgs84Location(): Pair<Double, Double>? {
        val f = carrotManFields.value
        if (f.vpPosPointLat != 0.0 && f.vpPosPointLon != 0.0 &&
            f.vpPosPointLat in -90.0..90.0 && f.vpPosPointLon in -180.0..180.0
        ) {
            return f.vpPosPointLat to f.vpPosPointLon
        }
        return null
    }

    private var networkManager: NetworkManager? = null
    private var amapBroadcastManager: AmapBroadcastManager? = null
    private var tencentReceiver: TencentCarReceiver? = null
    private var locationSensorManager: LocationSensorManager? = null
    private var carrotWsClient: CarrotWsClient? = null
    private var naviWsClient: NaviWebSocketV2Client? = null
    private var naviStreamManager: NaviStreamManager? = null
    private var autoOvertakeManager: AutoOvertakeManager? = null
    private var carrotParamClient: CarrotParamClient? = null
    private var carrotDestinationClient: CarrotDestinationClient? = null
    private var loopJob: Job? = null
    private var atcPollJob: Job? = null

    fun isRunning(): Boolean = started

    @Synchronized
    fun start(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (started) {
            refreshLocationPermission(ctx)
            return
        }
        started = true
        PilotVoiceManager.init(ctx)
        val prefs = ctx.getSharedPreferences(PREFS_PILOT, Context.MODE_PRIVATE)
        mapPreference = RunModePrefs.loadPreference(ctx)
        smartSpeedEnabled = prefs.getBoolean(KEY_SMART_SPEED, false)
        smartSpeedRampEnabled = prefs.getBoolean(KEY_SMART_RAMP, true)
        syncSpeedPreferences(ctx)
        val savedManualIp = prefs.getString(KEY_MANUAL_IP, "")?.trim().orEmpty()

        val net = NetworkManager(ctx, carrotManFields).also { networkManager = it }
        net.initializeNetworkClient()
        if (savedManualIp.isNotBlank()) {
            net.setManualDeviceIp(savedManualIp)
        } else {
            net.searchCarrotDevice(manual = false)
        }

        autoOvertakeManager = AutoOvertakeManager(ctx, net)

        val amap = AmapBroadcastManager(
            context = ctx,
            carrotManFields = carrotManFields,
            networkManager = net,
            naviSources = naviSources,
            isActiveSource = { started && mapPreference != PilotMapPreference.TENCENT },
        ).also { amapBroadcastManager = it }
        amap.registerReceiver()

        // 腾讯三路采集：广播 + AIDL + 特权 Logcat
        runCatching {
            TencentNaviBridge.ensureStarted(ctx)
            EngineLogProbe.ensureStarted(ctx)
            val tr = TencentCarReceiver(
                context = ctx,
                scope = scope,
                onDestination = { dest -> tencentDestination = dest.name },
                onNavigationEnded = { tencentDestination = "" },
            )
            tr.start()
            tencentReceiver = tr
        }.onFailure {
            Log.w(TAG, "Tencent probe init partial failure: ${it.message}")
        }

        // 手机 GPS 兜底（有权限才启动，无权限静默跳过）
        val locMgr = LocationSensorManager(ctx, carrotManFields, naviSources).also {
            locationSensorManager = it
        }
        if (hasLocationPermission(ctx)) {
            runCatching { locMgr.startLocationUpdates() }
        }

        val ws7000 = CarrotWsClient(scope).also { carrotWsClient = it }
        val ws7714 = NaviWebSocketV2Client().also { naviWsClient = it }
        val streamMgr = NaviStreamManager(
            client = ws7714,
            sources = naviSources,
            vehicleSpeedKph = {
                val v = ws7000.vehicleData.value?.carState?.vEgo
                if (v != null && v.isFinite()) v.toDouble() * 3.6 else null
            },
        ).also { naviStreamManager = it }
        streamMgr.start()

        carrotDestinationClient = CarrotDestinationClient()

        loopJob = scope.launch {
            while (isActive) {
                runCatching { tick(ctx, net, ws7000, ws7714, streamMgr) }
                    .onFailure { Log.w(TAG, "Pilot tick error: ${it.message}") }
                delay(LOOP_INTERVAL_MS)
            }
        }

        Log.i(TAG, "PilotCoordinator started (pref=$mapPreference)")
    }

    @Synchronized
    fun stop() {
        if (!started) return
        started = false
        loopJob?.cancel()
        loopJob = null
        atcPollJob?.cancel()
        atcPollJob = null
        resetSpeedPolicy()
        runCatching { naviStreamManager?.update(CarrotManFields(), selected = false) }
        runCatching { amapBroadcastManager?.unregisterReceiver() }
        runCatching { tencentReceiver?.stop() }
        runCatching { TencentNaviBridge.stop() }
        runCatching { EngineLogProbe.stop() }
        runCatching { autoOvertakeManager?.cleanup() }
        runCatching { locationSensorManager?.cleanup() }
        runCatching { naviStreamManager?.stop() }
        runCatching { naviWsClient?.stop() }
        runCatching { carrotWsClient?.disconnect() }
        runCatching { networkManager?.cleanup() }
        connectedHost = null
        activeSource = null
        tencentDestination = ""
        carrotManFields = mutableStateOf(CarrotManFields())
        naviSources = NaviSourceTracker()
        _uiState.value = PilotUiState(mapPreference = mapPreference)
        Log.i(TAG, "PilotCoordinator stopped")
    }

    fun refreshLocationPermission(context: Context) {
        if (!started) return
        if (hasLocationPermission(context)) {
            runCatching { locationSensorManager?.startLocationUpdates() }
        }
    }

    @Synchronized
    private fun tick(
        ctx: Context,
        net: NetworkManager,
        ws7000: CarrotWsClient,
        ws7714: NaviWebSocketV2Client,
        streamMgr: NaviStreamManager,
    ) {
        if (!started || net !== networkManager) return

        val discoveredIp = net.getCurrentDeviceIP()
        bindDevice(discoveredIp, ws7000, ws7714)
        val monoMs = System.nanoTime() / 1_000_000L
        val dash = DashboardStore.snapshot(monoMs)
        val telemetry = DashboardStore.telemetry?.copy(observedAtMs = monoMs)
        val (nav, fields) = publishNavigation(streamMgr)
        updateOvertake(telemetry, nav, fields)
        warnBlindspots(telemetry)
        _uiState.value = buildUiState(ctx, discoveredIp, ws7000, ws7714, telemetry, dash, nav, fields)
    }

    private fun bindDevice(discoveredIp: String?, ws7000: CarrotWsClient, ws7714: NaviWebSocketV2Client) {
        if (!discoveredIp.isNullOrBlank() && discoveredIp != connectedHost) {
            connectedHost = discoveredIp
            ws7000.connect(discoveredIp)
            ws7714.setTarget(discoveredIp)
            ws7714.start()
            carrotParamClient = CarrotParamClient(discoveredIp)
            startAtcPoller(discoveredIp)
            Log.i(TAG, "OpenPilot host bound: $discoveredIp (7000/7714/7706)")
        } else if (discoveredIp.isNullOrBlank() && connectedHost != null) {
            connectedHost = null
            ws7000.disconnect()
            ws7714.stop()
            carrotParamClient = null
            atcPollJob?.cancel()
            currentAtcMode = null
        }
    }

    private fun publishNavigation(streamMgr: NaviStreamManager): Pair<PilotNavigation, CarrotManFields> {
        val tencent = runCatching { TencentNaviBridge.mappingSnapshot() }.getOrNull()
            ?.takeIf { it.guidanceUsable && it.verdict != "withdrawn" }
        val now = System.currentTimeMillis()
        val amap = naviSources.publicationSnapshot(now, mapPreference != PilotMapPreference.TENCENT)
        val amapFields = carrotManFields.value
        val nav = resolvePilotNavigation(
            mapPreference, amapFields, amap, tencent?.guideAgeMs, now, smartSpeedEnabled, policyResetMs,
        )
        updateActiveSource(nav)
        val fields = when (nav.source) {
            RunMode.AMAP -> amapFields
            RunMode.TENCENT -> CarrotManFields(
                isNavigating = true,
                szPosRoadName = tencent?.currentRoadName.orEmpty(),
                szTBTMainText = tencent?.nextRoadName.orEmpty(),
                nTBTDist = tencent?.turnDistanceM ?: 0,
                szGoalName = tencentDestination,
            )
            null -> CarrotManFields()
        }
        runCatching {
            when (nav.source) {
                RunMode.TENCENT -> TencentNaviBridge.publish(streamMgr)
                RunMode.AMAP -> streamMgr.update(fields, publication = amap.copy(roadSpeedLimit = nav.amapLimit))
                null -> streamMgr.update(fields, selected = false, publication = amap)
            }
        }.onFailure { Log.w(TAG, "Navigation publish failed: ${it.message}") }
        return nav to fields
    }

    private fun updateActiveSource(nav: PilotNavigation) {
        val leftAmap = activeSource == RunMode.AMAP && nav.source != RunMode.AMAP
        val policyExpired = _uiState.value.smartSpeedTargetKph != null && nav.amapLimit?.policyLimitKph == null
        if (leftAmap || policyExpired) resetSpeedPolicy()
        activeSource = nav.source
    }

    private fun speedReason(nav: PilotNavigation): String {
        val target = nav.amapLimit?.policyLimitKph
        return when {
            target == null -> ""
            target == nav.amapLimit.limitKph -> tr("跟随导航限速", "Map limit")
            else -> tr("原始限速 ${nav.amapLimit.limitKph} km/h", "Map limit ${nav.amapLimit.limitKph} km/h")
        }
    }

    private fun updateOvertake(telemetry: CompactTelemetry?, nav: PilotNavigation, fields: CarrotManFields) {
        if (autoOvertakeEnabled) {
            val overtakeInput = telemetry?.toOvertakeInput(fields.nTBTDist)
            val roadLimit = telemetry?.roadLimitKph() ?: nav.amapLimit?.limitKph
            val status = runCatching {
                autoOvertakeManager?.update(
                    data = overtakeInput,
                    roadType = fields.roadType.takeIf { nav.source == RunMode.AMAP },
                    tbtMainText = fields.szTBTMainText,
                    roadLimit = roadLimit,
                )
            }.getOrNull()
            lastOvertakeMessage = status?.statusText?.takeIf { it.isNotBlank() }
                ?: tr("运行中", "Active")
        } else {
            lastOvertakeMessage = tr("已关闭", "Off")
        }
    }

    private fun warnBlindspots(telemetry: CompactTelemetry?) {
        val carValues = telemetry?.fresh("carState")?.frame?.values
        if (carValues != null) {
            val leftBlinker = carValues["leftBlinker"] == true
            val rightBlinker = carValues["rightBlinker"] == true
            val leftBlindspot = carValues["leftBlindspot"] == true
            val rightBlindspot = carValues["rightBlindspot"] == true
            if (leftBlinker && leftBlindspot) {
                PilotVoiceManager.speakThrottled("blindspot_left", "左侧盲区有车")
            } else if (rightBlinker && rightBlindspot) {
                PilotVoiceManager.speakThrottled("blindspot_right", "右侧盲区有车")
            }
        }
    }

    private fun buildUiState(
        ctx: Context,
        discoveredIp: String?,
        ws7000: CarrotWsClient,
        ws7714: NaviWebSocketV2Client,
        telemetry: CompactTelemetry?,
        dash: DashboardSnapshot,
        nav: PilotNavigation,
        fields: CarrotManFields,
    ): PilotUiState {
        val compactState = ws7000.connectionState.value
        val connDisplay = resolveCommaConnectionDisplay(
            discoveryRunning = started && discoveredIp.isNullOrBlank(),
            deviceSelected = !discoveredIp.isNullOrBlank(),
            compactState = compactState,
            compactTimedOut = ws7000.isDataTimeout.value,
            compactFresh = telemetry?.fresh("carState") != null,
        )
        val prefs = ctx.getSharedPreferences(PREFS_PILOT, Context.MODE_PRIVATE)
        val manualIp = prefs.getString(KEY_MANUAL_IP, "").orEmpty()

        return PilotUiState(
            running = started,
            mapPreference = mapPreference,
            activeMapSource = nav.source,
            lastNavDataAgeMs = nav.ageMs,
            currentRoadName = fields.szPosRoadName,
            nextRoadName = fields.szTBTMainText,
            turnDistanceMeters = fields.nTBTDist,
            turnIcon = fields.amapIcon,
            destinationName = fields.szGoalName,
            deviceIp = discoveredIp,
            manualDeviceIp = manualIp,
            ws7000Connected = compactState == ConnectionState.CONNECTED,
            ws7714Connected = ws7714.isReady(),
            udp7706Active = !discoveredIp.isNullOrBlank(),
            connectionDisplay = connDisplay,
            drivingMode = DrivingMode.REGULAR_NOO,
            atcMode = currentAtcMode,
            dashboard = dash,
            autoOvertakeEnabled = autoOvertakeEnabled,
            autoOvertakeStatus = lastOvertakeMessage,
            smartSpeedEnabled = smartSpeedEnabled,
            smartSpeedRampEnabled = smartSpeedRampEnabled,
            smartSpeedTargetKph = nav.amapLimit?.policyLimitKph,
            smartSpeedReason = speedReason(nav),
            savedPlaces = SavedDestinations.load(ctx),
            voiceEnabled = PilotVoiceManager.isEnabled(),
            locationPermissionGranted = hasLocationPermission(ctx),
            statusBanner = statusBanner,
            statusBannerSeq = statusBannerSeq,
        )
    }

    private fun syncSpeedPreferences(ctx: Context) {
        // AmapBroadcastHandlers 是唯一的调速计算入口，读取 SmartSpeedLimiter 的共享配置。
        ctx.getSharedPreferences("CarrotAmap", Context.MODE_PRIVATE).edit()
            .putBoolean(SmartSpeedLimiter.KEY_ENABLED, smartSpeedEnabled)
            .putBoolean(SmartSpeedLimiter.KEY_DECEL_TO_RAMP, smartSpeedRampEnabled)
            .apply()
    }

    private fun resetSpeedPolicy() {
        policyResetMs = System.currentTimeMillis()
        amapBroadcastManager?.resetSpeedRecovery()
        _uiState.value = _uiState.value.copy(
            smartSpeedEnabled = smartSpeedEnabled,
            smartSpeedRampEnabled = smartSpeedRampEnabled,
            smartSpeedTargetKph = null,
            smartSpeedReason = "",
        )
    }

    private fun startAtcPoller(host: String) {
        atcPollJob?.cancel()
        atcPollJob = scope.launch {
            while (isActive && connectedHost == host) {
                val client = carrotParamClient ?: break
                val raw = runCatching { client.getParam("AutoTurnControl") }.getOrNull()
                parseAtcMode(raw)?.let { currentAtcMode = it }
                delay(4_000L)
            }
        }
    }

    // ── 用户交互控制 ──

    fun cycleMapPreference() {
        val ctx = appContext ?: return
        val next = when (mapPreference) {
            PilotMapPreference.AUTO -> PilotMapPreference.AMAP
            PilotMapPreference.AMAP -> PilotMapPreference.TENCENT
            PilotMapPreference.TENCENT -> PilotMapPreference.AUTO
        }
        setMapPreference(next)
    }

    @Synchronized
    fun setMapPreference(pref: PilotMapPreference) {
        val ctx = appContext ?: return
        if (mapPreference == pref) return
        mapPreference = pref
        if (pref == PilotMapPreference.TENCENT) {
            naviSources.publicationSnapshot(System.currentTimeMillis(), amapSelected = false)
        }
        if (pref != PilotMapPreference.AUTO && activeSource?.storageKey != pref.storageKey) {
            activeSource = null
            resetSpeedPolicy()
            _uiState.value = _uiState.value.copy(
                activeMapSource = null,
                lastNavDataAgeMs = null,
                currentRoadName = "",
                nextRoadName = "",
                turnDistanceMeters = 0,
                turnIcon = -1,
                destinationName = "",
            )
        }
        _uiState.value = _uiState.value.copy(mapPreference = pref)
        RunModePrefs.savePreference(ctx, pref)
        when (pref) {
            PilotMapPreference.AUTO -> setBanner("已切换：自动识别地图源", "Switched to Auto map detection")
            PilotMapPreference.AMAP -> setBanner("已锁定：高德车机版", "Locked to Amap Auto")
            PilotMapPreference.TENCENT -> setBanner("已锁定：腾讯车机版", "Locked to Tencent Auto")
        }
    }

    fun triggerScanNow() {
        networkManager?.searchCarrotDevice(manual = true)
        setBanner("正在扫描局域网 OpenPilot 设备...", "Scanning LAN for OpenPilot...")
    }

    fun setManualDeviceIp(ip: String) {
        val ctx = appContext ?: return
        val trimmed = ip.trim()
        ctx.getSharedPreferences(PREFS_PILOT, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MANUAL_IP, trimmed)
            .apply()
        if (trimmed.isNotBlank()) {
            networkManager?.setManualDeviceIp(trimmed)
            setBanner("已指定设备 IP：$trimmed", "Pinned device IP: $trimmed")
        } else {
            networkManager?.forgetCachedDeviceIp()
            networkManager?.searchCarrotDevice(manual = true)
            setBanner("已清除固定 IP，恢复自动发现", "Cleared manual IP, resuming auto-scan")
        }
    }

    fun toggleAutoOvertake() {
        autoOvertakeEnabled = !autoOvertakeEnabled
        if (!autoOvertakeEnabled) {
            autoOvertakeManager?.suspendForIncompleteTelemetry()
        }
        if (autoOvertakeEnabled) {
            setBanner("自动超车已开启", "Auto overtake enabled")
        } else {
            setBanner("自动超车已关闭", "Auto overtake disabled")
        }
    }

    fun requestLaneChange(left: Boolean) {
        val net = networkManager ?: return
        val arg = if (left) "LEFT" else "RIGHT"
        scope.launch {
            net.sendControlCommand("LANECHANGE", arg)
        }
        if (left) {
            setBanner("已发送：向左变道 (7706)", "Sent: Lane Change Left (7706)")
        } else {
            setBanner("已发送：向右变道 (7706)", "Sent: Lane Change Right (7706)")
        }
    }

    fun setAtcMode(value: Int) {
        val client = carrotParamClient ?: run {
            setBanner("未连接车机 7000，无法切换 ATC", "Not connected to 7000; cannot set ATC")
            return
        }
        scope.launch {
            val res = client.setParam("AutoTurnControl", value)
            if (res.isSuccess) {
                val verify = runCatching { client.getParam("AutoTurnControl") }.getOrNull()
                currentAtcMode = parseAtcMode(verify) ?: parseAtcMode(value)
                setBanner("ATC 档位已设为 $value", "ATC mode set to $value")
            } else {
                setBanner("ATC 写入失败", "Failed to write ATC mode")
            }
        }
    }

    @Synchronized
    fun setSmartSpeedEnabled(enabled: Boolean) {
        val ctx = appContext ?: return
        smartSpeedEnabled = enabled
        ctx.getSharedPreferences(PREFS_PILOT, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SMART_SPEED, enabled).apply()
        syncSpeedPreferences(ctx)
        resetSpeedPolicy()
        if (enabled) {
            setBanner("智能调速已开启", "Smart speed enabled")
        } else {
            setBanner("智能调速已关闭", "Smart speed disabled")
        }
    }

    @Synchronized
    fun setSmartSpeedRampEnabled(enabled: Boolean) {
        val ctx = appContext ?: return
        smartSpeedRampEnabled = enabled
        ctx.getSharedPreferences(PREFS_PILOT, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SMART_RAMP, enabled).apply()
        syncSpeedPreferences(ctx)
        resetSpeedPolicy()
    }

    fun toggleVoice(context: Context) {
        val enabled = PilotVoiceManager.toggle(context)
        if (enabled) {
            setBanner("语音播报已开启", "Voice prompts enabled")
        } else {
            setBanner("语音播报已静音", "Voice prompts muted")
        }
        _uiState.value = _uiState.value.copy(
            voiceEnabled = enabled,
            statusBanner = statusBanner,
            statusBannerSeq = statusBannerSeq,
        )
    }

    fun navigateHome(context: Context): Boolean {
        val home = SavedDestinations.get(context, SavedDestinations.KEY_HOME)
        if (home == null) {
            setBanner("尚未保存「家」坐标，请先长按编辑", "Home not set; long-press to edit")
            return false
        }
        sendSavedPlace(context, home)
        return true
    }

    fun navigateCompany(context: Context): Boolean {
        val company = SavedDestinations.get(context, SavedDestinations.KEY_COMPANY)
        if (company == null) {
            setBanner("尚未保存「公司」坐标，请先长按编辑", "Work not set; long-press to edit")
            return false
        }
        sendSavedPlace(context, company)
        return true
    }

    fun sendSavedPlace(context: Context, place: SavedPlace) {
        val host = connectedHost
        if (!host.isNullOrBlank()) {
            scope.launch {
                val ok = runCatching {
                    carrotDestinationClient?.setDestination(
                        host = host,
                        latitude = place.latitude,
                        longitude = place.longitude,
                        placeName = place.label,
                    ) != null
                }.getOrDefault(false)
                if (ok) {
                    setBanner(
                        "已推送目的地「${place.label}」至 $host:7000",
                        "Sent destination '${place.label}' to $host:7000",
                    )
                } else {
                    setBanner(
                        "已发给地图；车机 7000 推送失败",
                        "Sent to map; failed to push to 7000",
                    )
                }
            }
        } else {
            setBanner(
                "已向地图发起「${place.label}」导航（车机未在线）",
                "Started map navigation to '${place.label}' (device offline)",
            )
        }

        sendMapDestination(context, place)
    }

    private fun sendMapDestination(context: Context, place: SavedPlace) {
        val gcj = CoordinateConverter.wgs84ToGcj02(place.latitude, place.longitude)
        val destinationMap = when (mapPreference) {
            PilotMapPreference.TENCENT -> RunMode.TENCENT
            PilotMapPreference.AMAP -> RunMode.AMAP
            PilotMapPreference.AUTO -> activeSource ?: RunMode.entries.firstOrNull {
                it.packageName == ProjectionState.currentPackageName
            }
        }
        when (destinationMap) {
            RunMode.TENCENT -> runCatching {
                val intent = Intent(TencentCarNavCommand.ACTION_RECV).apply {
                    putExtra(TencentCarNavCommand.KEY_TYPE, TencentCarNavCommand.TYPE_NAVI_TO_POI)
                    putExtra(TencentCarNavCommand.EXTRA_RPTYPE, 0)
                    putExtra(TencentCarNavCommand.EXTRA_LAT, gcj.first)
                    putExtra(TencentCarNavCommand.EXTRA_LON, gcj.second)
                    putExtra(TencentCarNavCommand.EXTRA_COORD, 1)
                    putExtra(TencentCarNavCommand.EXTRA_POINAME, place.label)
                    putExtra(TencentCarNavCommand.SOURCE_APP, TencentCarNavCommand.SOURCE_VALUE)
                }
                context.sendBroadcast(intent)
            }
            else -> runCatching {
                val intent = Intent("AUTONAVI_STANDARD_BROADCAST_RECV").apply {
                    putExtra("KEY_TYPE", 10038)
                    putExtra("POINAME", place.label)
                    putExtra("LAT", gcj.first)
                    putExtra("LON", gcj.second)
                    putExtra("DEV", 0)
                    putExtra("STYLE", 0)
                    putExtra("SOURCE_APP", "Map2Tesla")
                }
                context.sendBroadcast(intent)
            }
        }
    }

    fun savePlace(context: Context, place: SavedPlace) {
        SavedDestinations.save(context, place)
        _uiState.value = _uiState.value.copy(savedPlaces = SavedDestinations.load(context))
        statusBanner = "已保存地点「${place.label}」"
    }

    fun deletePlace(context: Context, key: String) {
        SavedDestinations.remove(context, key)
        _uiState.value = _uiState.value.copy(savedPlaces = SavedDestinations.load(context))
    }

    fun hasLocationPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
    }
}
