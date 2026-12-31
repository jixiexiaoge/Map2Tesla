package com.jixiexiaoge.drivingassist.pilot

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jixiexiaoge.drivingassist.AppLocale
import com.jixiexiaoge.drivingassist.data.CarrotDisplaySnapshot
import com.jixiexiaoge.drivingassist.data.CommaConnectionDisplay
import com.jixiexiaoge.drivingassist.data.NavigationReception
import com.jixiexiaoge.drivingassist.data.atcModeLabel
import com.jixiexiaoge.drivingassist.navigation.SavedDestinations
import com.jixiexiaoge.drivingassist.navigation.SavedPlace
import com.jixiexiaoge.drivingassist.tripcenter.TripArchiveStore
import com.jixiexiaoge.drivingassist.tripcenter.TripCenterPage
import com.jixiexiaoge.drivingassist.ui.theme.MinimalAccent
import com.jixiexiaoge.drivingassist.ui.theme.AppShapes
import com.jixiexiaoge.drivingassist.ui.theme.CardElevation
import com.jixiexiaoge.drivingassist.ui.theme.Hairline
import com.jixiexiaoge.drivingassist.ui.theme.ItemGap
import com.jixiexiaoge.drivingassist.ui.theme.PageInset
import com.jixiexiaoge.drivingassist.ui.theme.TouchTarget
import com.jixiexiaoge.drivingassist.ui.theme.MinimalCanvas
import com.jixiexiaoge.drivingassist.ui.theme.MinimalCard
import com.jixiexiaoge.drivingassist.ui.theme.MinimalCardBorder
import com.jixiexiaoge.drivingassist.ui.theme.MinimalContainer
import com.jixiexiaoge.drivingassist.ui.theme.MinimalInk
import com.jixiexiaoge.drivingassist.ui.theme.MinimalSecondaryInk
import com.jixiexiaoge.drivingassist.ui.theme.MinimalSuccess
import com.jixiexiaoge.drivingassist.ui.theme.MinimalWarning
import com.navipilot.amap2tesla.projection.PilotMapPreference
import com.navipilot.amap2tesla.projection.RunMode
import kotlinx.coroutines.delay

@Composable
internal fun PilotPage(
    onFullscreenChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val isEn = AppLocale.isEnglish(context)
    fun tr(zh: String, en: String) = if (isEn) en else zh

    val state by PilotCoordinator.uiState.collectAsState()

    var showDeviceDialog by remember { mutableStateOf(false) }
    var showSmartSpeedDialog by remember { mutableStateOf(false) }
    var showAtcDialog by remember { mutableStateOf(false) }
    var placesEditKey by remember { mutableStateOf<String?>(null) }
    var showTripCenter by remember { mutableStateOf(false) }
    val tripArchive = remember(context) { TripArchiveStore(context) }

    DisposableEffect(showTripCenter) {
        onFullscreenChange(showTripCenter)
        onDispose { onFullscreenChange(false) }
    }

    if (showTripCenter) {
        BackHandler(enabled = true) { showTripCenter = false }
        TripCenterPage(
            autoIpProvider = { PilotCoordinator.uiState.value.deviceIp },
            archive = tripArchive,
            deviceId = state.deviceIp?.takeIf { it.isNotBlank() } ?: "default",
            onBack = { showTripCenter = false },
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0B1220))
                .statusBarsPadding(),
        )
        return
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        PilotCoordinator.refreshLocationPermission(context)
    }

    // 进入领航页自动拉起前台保活服务（若尚未运行）
    LaunchedEffect(Unit) {
        if (!PilotCoordinator.isRunning()) {
            PilotForegroundService.start(context)
        }
    }

    val ageSeconds = state.lastNavDataAgeMs?.div(1_000L)
    val dataReady = state.activeMapSource != null && ageSeconds != null
    val modeTitle = when (state.activeMapSource) {
        RunMode.AMAP -> tr("高德模式", "Amap Mode")
        RunMode.TENCENT -> tr("腾讯模式", "Tencent Mode")
        null -> tr("未启动导航", "Navigation Inactive")
    }
    val prefChipLabel = when (state.mapPreference) {
        PilotMapPreference.AUTO -> tr("自动 ▾", "Auto ▾")
        PilotMapPreference.AMAP -> tr("锁定高德 ▾", "Amap ▾")
        PilotMapPreference.TENCENT -> tr("锁定腾讯 ▾", "Tencent ▾")
    }
    var visibleBanner by remember { mutableStateOf("") }
    LaunchedEffect(state.statusBanner, state.statusBannerSeq) {
        if (state.statusBanner.isNotBlank()) {
            visibleBanner = state.statusBanner
            delay(3_500L)
            visibleBanner = ""
        } else {
            visibleBanner = ""
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MinimalCanvas)
            .statusBarsPadding()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth()
                .padding(PageInset),
            verticalArrangement = Arrangement.spacedBy(ItemGap),
        ) {
            PilotStatus(
                state = state,
                isEn = isEn,
                onConnectionClick = { showDeviceDialog = true },
            )

            // 地图模式标题与数据获取状态标识
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { PilotCoordinator.cycleMapPreference() }
                        .heightIn(min = TouchTarget),
                ) {
                    Text(
                        text = modeTitle,
                        modifier = Modifier.weight(1f, fill = false),
                        color = MinimalInk,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = prefChipLabel,
                        color = MinimalAccent,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(MinimalAccent.copy(alpha = 0.10f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            if (dataReady) MinimalSuccess.copy(alpha = 0.12f)
                            else MinimalContainer,
                        )
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (dataReady) MinimalSuccess else MinimalSecondaryInk),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (dataReady) tr("地图 $ageSeconds 秒前", "Map ${ageSeconds}s ago")
                            else tr("暂无地图数据", "No map data"),
                        color = if (dataReady) MinimalSuccess else MinimalSecondaryInk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // 定位权限温和提示（无权限时仅影响 GPS 兜底）
            if (!state.locationPermissionGranted) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MinimalCard)
                        .border(Hairline, MinimalCardBorder, AppShapes.Sm)
                        .padding(horizontal = 12.dp, vertical = ItemGap),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = tr(
                            "未授予定位权限（无地图时无法 GPS 兜底）",
                            "Location permission needed for GPS fallback",
                        ),
                        color = MinimalWarning,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = {
                            locationPermissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                )
                            )
                        }
                    ) {
                        Text(tr("去授权", "Grant"), color = MinimalAccent, fontSize = 12.sp)
                    }
                }
            }

            PilotControlGrid(
                state = state,
                isEn = isEn,
                onToggleOvertake = { PilotCoordinator.toggleAutoOvertake() },
                onOpenSmartSpeed = { showSmartSpeedDialog = true },
                onOpenAtc = { showAtcDialog = true },
                onLaneLeft = { PilotCoordinator.requestLaneChange(left = true) },
                onLaneRight = { PilotCoordinator.requestLaneChange(left = false) },
                onToggleVoice = { PilotCoordinator.toggleVoice(context) },
                onHomeClick = {
                    if (!PilotCoordinator.navigateHome(context)) {
                        placesEditKey = SavedDestinations.KEY_HOME
                    }
                },
                onHomeLongClick = { placesEditKey = SavedDestinations.KEY_HOME },
                onCompanyClick = {
                    if (!PilotCoordinator.navigateCompany(context)) {
                        placesEditKey = SavedDestinations.KEY_COMPANY
                    }
                },
                onCompanyLongClick = { placesEditKey = SavedDestinations.KEY_COMPANY },
                onOpenTripCenter = { showTripCenter = true },
            )

            if (visibleBanner.isNotBlank()) {
                Text(
                    text = visibleBanner,
                    color = MinimalAccent,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }

    if (showDeviceDialog) {
        DeviceConnectDialog(
            currentIp = state.deviceIp,
            manualIp = state.manualDeviceIp,
            ws7000 = state.ws7000Connected,
            ws7714 = state.ws7714Connected,
            udp7706 = state.udp7706Active,
            isEn = isEn,
            onScanNow = { PilotCoordinator.triggerScanNow() },
            onSaveManualIp = {
                PilotCoordinator.setManualDeviceIp(it)
                showDeviceDialog = false
            },
            onDismiss = { showDeviceDialog = false },
        )
    }

    if (showSmartSpeedDialog) {
        SmartSpeedDialog(
            enabled = state.smartSpeedEnabled,
            rampEnabled = state.smartSpeedRampEnabled,
            targetKph = state.smartSpeedTargetKph,
            reason = state.smartSpeedReason,
            isEn = isEn,
            onEnabledChange = { PilotCoordinator.setSmartSpeedEnabled(it) },
            onRampChange = { PilotCoordinator.setSmartSpeedRampEnabled(it) },
            onDismiss = { showSmartSpeedDialog = false },
        )
    }

    if (showAtcDialog) {
        AtcModeDialog(
            currentMode = state.atcMode?.let { atcModeLabel(it) } ?: "--",
            isEn = isEn,
            onSelect = { value ->
                PilotCoordinator.setAtcMode(value)
                showAtcDialog = false
            },
            onDismiss = { showAtcDialog = false },
        )
    }

    val editingPlaceKey = placesEditKey
    if (editingPlaceKey != null) {
        SavedPlacesDialog(
            targetKey = editingPlaceKey,
            places = state.savedPlaces,
            isEn = isEn,
            onSend = { place ->
                PilotCoordinator.sendSavedPlace(context, place)
                placesEditKey = null
            },
            onSave = { place -> PilotCoordinator.savePlace(context, place) },
            onDelete = { key -> PilotCoordinator.deletePlace(context, key) },
            onDismiss = { placesEditKey = null },
        )
    }
}

@Composable
private fun PilotStatus(state: PilotUiState, isEn: Boolean, onConnectionClick: () -> Unit) {
    fun tr(zh: String, en: String) = if (isEn) en else zh

    val (connection, tint) = when (state.connectionDisplay) {
        CommaConnectionDisplay.Compact -> tr("遥测在线", "Telemetry online") to MinimalSuccess
        CommaConnectionDisplay.Searching -> tr("搜索设备中", "Searching") to MinimalAccent
        CommaConnectionDisplay.Connecting -> tr("连接中", "Connecting") to MinimalAccent
        CommaConnectionDisplay.Waiting -> tr("等待车辆数据", "Waiting for data") to MinimalSecondaryInk
        CommaConnectionDisplay.Timeout -> tr("遥测超时", "Telemetry timeout") to MinimalWarning
        CommaConnectionDisplay.Disconnected -> tr("未连接", "Disconnected") to MinimalSecondaryInk
    }
    val vehicle = state.vehicle
    val target = state.smartSpeedTargetKph?.takeIf { state.smartSpeedEnabled }
    Column(
        Modifier.fillMaxWidth().clip(AppShapes.Md)
            .background(MinimalCard).border(Hairline, MinimalCardBorder, AppShapes.Md),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onConnectionClick)
                .heightIn(min = TouchTarget).padding(horizontal = PageInset),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("OpenPilot", color = MinimalInk, fontWeight = FontWeight.Bold)
            Box(Modifier.size(8.dp).background(tint, CircleShape))
            Text(connection, Modifier.weight(1f), color = tint, fontSize = 14.sp)
            Text(tr("设备 ›", "Device ›"), color = MinimalAccent, fontSize = 14.sp)
        }
        VehicleStatusRow(vehicle, isEn)
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(vertical = ItemGap),
        ) {
            SpeedReading(
                tr("手机调速目标", "Phone target"), target,
                when {
                    !state.smartSpeedEnabled -> tr("智能调速已关闭", "Smart speed off")
                    target == null -> tr("等待高德限速", "Waiting for Amap limit")
                    else -> state.smartSpeedReason
                },
                Modifier.weight(1f),
            )
            Spacer(Modifier.width(Hairline).fillMaxHeight().background(MinimalCardBorder))
            SpeedReading(
                tr("车端建议", "Vehicle suggestion"), vehicle?.desiredSpeedKph,
                vehicle.speedSourceLabel(isEn), Modifier.weight(1f),
            )
        }
        vehicle?.pilotNotice(isEn)?.let { notice ->
            Text(
                notice,
                modifier = Modifier.fillMaxWidth().background(MinimalWarning.copy(alpha = 0.08f))
                    .padding(horizontal = PageInset, vertical = 8.dp),
                color = MinimalWarning,
                fontSize = 14.sp,
            )
        }
    }
}

@Composable
private fun VehicleStatusRow(vehicle: CarrotDisplaySnapshot?, isEn: Boolean) {
    fun tr(zh: String, en: String) = if (isEn) en else zh
    val navigation = when (vehicle?.navigation) {
        NavigationReception.Guiding -> tr("引导中", "Guiding")
        NavigationReception.Idle -> tr("待机", "Idle")
        NavigationReception.OffRoute -> tr("偏航", "Off route")
        NavigationReception.Disconnected -> tr("未连接", "Offline")
        NavigationReception.Unsupported -> tr("不支持", "Unsupported")
        NavigationReception.Unknown, null -> "—"
    }
    fun assist(active: Boolean?) = when (active) {
        true -> tr("已激活", "Active")
        false -> tr("未激活", "Inactive")
        null -> "—"
    }
    Row(Modifier.fillMaxWidth().background(MinimalContainer).padding(vertical = ItemGap)) {
        listOf(
            tr("转向辅助", "Steering") to assist(vehicle?.latActive),
            tr("纵向辅助", "Longitudinal") to assist(vehicle?.longActive),
            tr("车端导航", "Navigation") to navigation,
        ).forEach { (label, value) ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, color = MinimalSecondaryInk, fontSize = 12.sp, textAlign = TextAlign.Center)
                Text(value, color = MinimalInk, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun SpeedReading(title: String, speed: Int?, reason: String, modifier: Modifier) {
    Column(modifier.padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, color = MinimalInk, fontSize = 14.sp, textAlign = TextAlign.Center)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                speed?.toString() ?: "—",
                color = if (speed == null) MinimalSecondaryInk else MinimalAccent,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            if (speed != null) Text(" km/h", color = MinimalSecondaryInk, fontSize = 12.sp)
        }
        Text(reason, color = MinimalSecondaryInk, fontSize = 12.sp, textAlign = TextAlign.Center)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PilotControlGrid(
    state: PilotUiState,
    isEn: Boolean,
    onToggleOvertake: () -> Unit,
    onOpenSmartSpeed: () -> Unit,
    onOpenAtc: () -> Unit,
    onLaneLeft: () -> Unit,
    onLaneRight: () -> Unit,
    onToggleVoice: () -> Unit,
    onHomeClick: () -> Unit,
    onHomeLongClick: () -> Unit,
    onCompanyClick: () -> Unit,
    onCompanyLongClick: () -> Unit,
    onOpenTripCenter: () -> Unit,
) {
    fun tr(zh: String, en: String) = if (isEn) en else zh

    Column(verticalArrangement = Arrangement.spacedBy(ItemGap)) {
        // Row 1: 自动超车 | 智能调速 | ATC 档位
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(ItemGap),
        ) {
            GridCell(
                title = tr("自动超车", "Overtake"),
                subtitle = if (state.autoOvertakeEnabled) tr("已开启", "ON") else tr("已关闭", "OFF"),
                active = state.autoOvertakeEnabled,
                enabled = true,
                modifier = Modifier.weight(1f),
                onClick = onToggleOvertake,
            )
            GridCell(
                title = tr("智能调速", "Smart Speed"),
                subtitle = if (state.smartSpeedEnabled) tr("已开启", "ON") else tr("已关闭", "OFF"),
                active = state.smartSpeedEnabled,
                enabled = true,
                modifier = Modifier.weight(1f),
                onClick = onOpenSmartSpeed,
            )
            GridCell(
                title = tr("ATC 档位", "ATC Mode"),
                subtitle = state.atcMode?.let { atcModeLabel(it) } ?: tr("点击设置", "Tap set"),
                active = state.atcMode != null,
                enabled = true,
                modifier = Modifier.weight(1f),
                onClick = onOpenAtc,
            )
        }

        // Row 2: 向左变道 | 向右变道 | 语音播报
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(ItemGap),
        ) {
            GridCell(
                title = tr("← 向左变道", "← Lane Left"),
                subtitle = "UDP 7706",
                active = false,
                enabled = true,
                modifier = Modifier.weight(1f),
                onClick = onLaneLeft,
            )
            GridCell(
                title = tr("向右变道 →", "Lane Right →"),
                subtitle = "UDP 7706",
                active = false,
                enabled = true,
                modifier = Modifier.weight(1f),
                onClick = onLaneRight,
            )
            GridCell(
                title = tr("语音播报", "Voice"),
                subtitle = if (state.voiceEnabled) tr("已开启", "ON") else tr("已静音", "Muted"),
                active = state.voiceEnabled,
                enabled = true,
                modifier = Modifier.weight(1f),
                onClick = onToggleVoice,
            )
        }

        // Row 3: 一键回家 | 一键去公司 | 行车记录
        Row(
            modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(ItemGap),
        ) {
            GridCell(
                title = tr("一键回家", "Go Home"),
                subtitle = tr("长按编辑", "Hold edit"),
                active = state.savedPlaces.any { it.key == SavedDestinations.KEY_HOME },
                enabled = true,
                modifier = Modifier.weight(1f),
                onClick = onHomeClick,
                onLongClick = onHomeLongClick,
            )
            GridCell(
                title = tr("一键去公司", "Go Work"),
                subtitle = tr("长按编辑", "Hold edit"),
                active = state.savedPlaces.any { it.key == SavedDestinations.KEY_COMPANY },
                enabled = true,
                modifier = Modifier.weight(1f),
                onClick = onCompanyClick,
                onLongClick = onCompanyLongClick,
            )
            GridCell(
                title = tr("行车记录", "Trip Replay"),
                subtitle = tr("视频回放", "Videos"),
                active = false,
                enabled = true,
                modifier = Modifier.weight(1f),
                onClick = onOpenTripCenter,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GridCell(
    title: String,
    subtitle: String,
    active: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val bg = when {
        !enabled -> MinimalContainer
        active -> MaterialTheme.colorScheme.primaryContainer
        else -> MinimalCard
    }
    val borderColor = when {
        !enabled -> MinimalCardBorder
        active -> MinimalAccent.copy(alpha = 0.35f)
        else -> MinimalCardBorder
    }
    Column(
        modifier = modifier
            .fillMaxHeight()
            .heightIn(min = 80.dp)
            .shadow(CardElevation, AppShapes.Md)
            .background(bg)
            .border(Hairline, borderColor, AppShapes.Md)
            .then(
                if (enabled) {
                    Modifier.combinedClickable(
                        onClick = onClick,
                        onLongClick = onLongClick,
                    )
                } else {
                    Modifier
                }
            )
            .padding(horizontal = ItemGap, vertical = 12.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            color = if (enabled) MinimalInk else MinimalSecondaryInk,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = subtitle,
            color = when {
                !enabled -> MinimalSecondaryInk.copy(alpha = 0.8f)
                active -> MinimalAccent
                else -> MinimalSecondaryInk
            },
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun DeviceConnectDialog(
    currentIp: String?,
    manualIp: String,
    ws7000: Boolean,
    ws7714: Boolean,
    udp7706: Boolean,
    isEn: Boolean,
    onScanNow: () -> Unit,
    onSaveManualIp: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    fun tr(zh: String, en: String) = if (isEn) en else zh
    var ipInput by remember { mutableStateOf(manualIp) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("OpenPilot 连接与端口", "OpenPilot Link & Ports")) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ItemGap),
            ) {
                Text(
                    text = tr(
                        "当前连接：${currentIp ?: "未发现"}\n7000 遥测：${if (ws7000) "已连" else "未连"} | 7714 导航：${if (ws7714) "已连" else "未连"} | 7706 控车：${if (udp7706) "就绪" else "待机"}",
                        "Current: ${currentIp ?: "None"}\n7000 WS: $ws7000 | 7714 Nav: $ws7714 | 7706 UDP: $udp7706",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = ipInput,
                    onValueChange = { ipInput = it },
                    label = { Text(tr("手动指定 IP（留空自动扫描）", "Manual IP (blank = auto)")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = onScanNow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(tr("立即重扫局域网", "Scan LAN Now"))
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSaveManualIp(ipInput) }, shape = AppShapes.Sm) {
                Text(tr("保存", "Save"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(tr("关闭", "Close"))
            }
        },
    )
}

@Composable
private fun SmartSpeedDialog(
    enabled: Boolean,
    rampEnabled: Boolean,
    targetKph: Int?,
    reason: String,
    isEn: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onRampChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    fun tr(zh: String, en: String) = if (isEn) en else zh
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("智能调速设置", "Smart Speed Limiter")) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ItemGap),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(tr("启用智能调速", "Enable Smart Speed"), modifier = Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = onEnabledChange)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(tr("高速匝道提前减速", "Highway Ramp Pre-Decel"), modifier = Modifier.weight(1f))
                    Switch(checked = rampEnabled, onCheckedChange = onRampChange)
                }
                if (targetKph != null) {
                    Text(
                        text = tr("当前策略目标：$targetKph km/h ($reason)", "Target: $targetKph km/h ($reason)"),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(tr("完成", "Done")) }
        },
    )
}

@Composable
private fun AtcModeDialog(
    currentMode: String,
    isEn: Boolean,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    fun tr(zh: String, en: String) = if (isEn) en else zh
    val options = listOf(
        0 to tr("0 · 关闭 (Off)", "0 · Off"),
        1 to tr("1 · 自动变道 (Lane)", "1 · Lane"),
        2 to tr("2 · 自动变道+转向 (Turn)", "2 · Turn"),
        3 to tr("3 · 全自动领航 (Full)", "3 · Full"),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("切换 ATC 档位 (当前: $currentMode)", "ATC Mode (Current: $currentMode)")) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ItemGap),
            ) {
                options.forEach { (value, label) ->
                    Button(
                        onClick = { onSelect(value) },
                        shape = AppShapes.Sm,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = MinimalAccent),
                    ) {
                        Text(label, color = Color.White)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(tr("取消", "Cancel")) }
        },
    )
}

@Composable
private fun SavedPlacesDialog(
    targetKey: String,
    places: List<SavedPlace>,
    isEn: Boolean,
    onSend: (SavedPlace) -> Unit,
    onSave: (SavedPlace) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    fun tr(zh: String, en: String) = if (isEn) en else zh
    val isCompany = targetKey == SavedDestinations.KEY_COMPANY
    val defaultName = if (isCompany) tr("公司", "Work") else tr("家", "Home")
    val existing = places.firstOrNull { it.key == targetKey }
    var label by remember(targetKey) { mutableStateOf(existing?.label ?: defaultName) }
    var latText by remember(targetKey) { mutableStateOf(existing?.latitude?.toString() ?: "") }
    var lonText by remember(targetKey) { mutableStateOf(existing?.longitude?.toString() ?: "") }
    var errorMsg by remember(targetKey) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (isCompany) tr("常用地点（一键去公司）", "Saved Places (Go Work)")
                else tr("常用地点（一键回家）", "Saved Places (Go Home)"),
            )
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(ItemGap),
            ) {
                places.forEach { place ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${place.label} (${String.format("%.4f, %.4f", place.latitude, place.longitude)})",
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { onSend(place) }) { Text(tr("导航", "Go")) }
                        TextButton(onClick = { onDelete(place.key) }) {
                            Text(tr("删", "Del"), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = {
                        Text(
                            if (isCompany) tr("名称（存为「公司」）", "Label (saved as Work)")
                            else tr("名称（存为「家」）", "Label (saved as Home)"),
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = latText,
                        onValueChange = { latText = it; errorMsg = "" },
                        label = { Text("WGS84 Lat") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = lonText,
                        onValueChange = { lonText = it; errorMsg = "" },
                        label = { Text("WGS84 Lon") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedButton(
                    onClick = {
                        val loc = PilotCoordinator.getCurrentWgs84Location()
                        if (loc != null) {
                            latText = String.format(java.util.Locale.US, "%.6f", loc.first)
                            lonText = String.format(java.util.Locale.US, "%.6f", loc.second)
                            errorMsg = ""
                        } else {
                            errorMsg = tr("暂未获取到当前 GPS 坐标", "Current GPS location unavailable")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(tr("使用当前定位填入", "Fill Current GPS Location"))
                }
                if (errorMsg.isNotBlank()) {
                    Text(
                        text = errorMsg,
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                shape = AppShapes.Sm,
                onClick = {
                    val lat = latText.trim().toDoubleOrNull()
                    val lon = lonText.trim().toDoubleOrNull()
                    if (lat == null || lon == null || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
                        errorMsg = tr("请输入有效的 WGS84 经纬度", "Please enter valid WGS84 coordinates")
                        return@Button
                    }
                    onSave(
                        SavedPlace(
                            key = targetKey,
                            label = label.trim().ifBlank { defaultName },
                            latitude = lat,
                            longitude = lon,
                            updatedAtMs = System.currentTimeMillis(),
                        )
                    )
                    onDismiss()
                }
            ) {
                Text(if (isCompany) tr("保存「公司」", "Save Work") else tr("保存「家」", "Save Home"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr("关闭", "Close")) }
        },
    )
}
