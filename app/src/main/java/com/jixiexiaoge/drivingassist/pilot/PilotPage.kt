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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jixiexiaoge.drivingassist.AppLocale
import com.jixiexiaoge.drivingassist.data.DashboardSnapshot
import com.jixiexiaoge.drivingassist.data.DashboardStore
import com.jixiexiaoge.drivingassist.data.atcModeLabel
import com.jixiexiaoge.drivingassist.data.measureLaneGeometry
import com.jixiexiaoge.drivingassist.navigation.SavedDestinations
import com.jixiexiaoge.drivingassist.navigation.SavedPlace
import com.jixiexiaoge.drivingassist.tripcenter.TripArchiveStore
import com.jixiexiaoge.drivingassist.tripcenter.TripCenterPage
import com.jixiexiaoge.drivingassist.ui.components.DeviceBadgeInfo
import com.jixiexiaoge.drivingassist.ui.components.DriveViewCard
import com.jixiexiaoge.drivingassist.ui.theme.MinimalAccent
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
    val laneGeometry = remember(state.dashboard) { measureLaneGeometry(DashboardStore.telemetry) }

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

    val dataReady = state.amapFresh || state.tencentFresh
    val modeTitle = when (state.activeMapSource) {
        RunMode.AMAP -> tr("高德模式", "Amap Mode")
        RunMode.TENCENT -> tr("腾讯模式", "Tencent Mode")
        null -> when (state.mapPreference) {
            PilotMapPreference.AMAP -> tr("高德模式", "Amap Mode")
            PilotMapPreference.TENCENT -> tr("腾讯模式", "Tencent Mode")
            PilotMapPreference.AUTO -> tr("未启动导航", "Navigation Inactive")
        }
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
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 1. 最顶部：深色状态栏无缝衔接全宽驾驶仪表卡（与屏幕宽度对齐，无外层方框）
        val dashSnapshot = state.dashboard ?: DashboardSnapshot(panels = emptyList())
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF0A101E))
                .statusBarsPadding(),
        ) {
            DriveViewCard(
                snapshot = dashSnapshot,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(215.dp),
                drivingMode = state.drivingMode,
                laneGeometry = laneGeometry,
                deviceBadge = DeviceBadgeInfo(
                    deviceIp = state.deviceIp,
                    connection = state.connectionDisplay,
                ),
                onConnectionClick = { showDeviceDialog = true },
            )
        }

        // 2. 下方内容区：地图模式标题 + 数据状态标识 + 九宫格
        Column(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 地图模式标题与数据获取状态标识
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { PilotCoordinator.cycleMapPreference() }
                        .padding(vertical = 2.dp),
                ) {
                    Text(
                        text = modeTitle,
                        color = MinimalInk,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = prefChipLabel,
                        color = MinimalAccent,
                        fontSize = 11.sp,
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
                        text = if (dataReady) tr("已获取到数据", "Data Received") else tr("未获取到数据", "No Data"),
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
                        .border(1.dp, MinimalWarning.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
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

            // 3. 全功能 3×3 九宫格控制区（9 格全满：自动超车/智能调速/ATC/左变道/右变道/语音播报/一键回家/一键去公司/行车记录）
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

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Row 1: 自动超车 | 智能调速 | ATC 档位
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                subtitle = if (state.smartSpeedEnabled) {
                    state.smartSpeedTargetKph?.let { "${it} km/h" } ?: tr("已开启", "ON")
                } else {
                    tr("已关闭", "OFF")
                },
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
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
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
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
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
        active -> MinimalAccent.copy(alpha = 0.10f)
        else -> MinimalCard
    }
    val borderColor = when {
        !enabled -> MinimalCardBorder
        active -> MinimalAccent
        else -> MinimalCardBorder
    }
    Column(
        modifier = modifier
            .height(74.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, borderColor, RoundedCornerShape(14.dp))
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
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            color = if (enabled) MinimalInk else MinimalSecondaryInk.copy(alpha = 0.7f),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = subtitle,
            color = when {
                !enabled -> MinimalSecondaryInk.copy(alpha = 0.6f)
                active -> MinimalAccent
                else -> MinimalSecondaryInk
            },
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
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
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            Button(onClick = { onSaveManualIp(ipInput) }) {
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
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(tr("启用智能调速", "Enable Smart Speed"))
                    Switch(checked = enabled, onCheckedChange = onEnabledChange)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(tr("高速匝道提前减速", "Highway Ramp Pre-Decel"))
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
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { (value, label) ->
                    Button(
                        onClick = { onSelect(value) },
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
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        TextButton(onClick = { onDelete(place.key) }) { Text(tr("删", "Del")) }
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
