package com.jixiexiaoge.drivingassist

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.jixiexiaoge.drivingassist.ui.theme.MinimalAccent
import com.jixiexiaoge.drivingassist.ui.theme.MinimalCanvas
import com.jixiexiaoge.drivingassist.ui.theme.MinimalCard
import com.jixiexiaoge.drivingassist.ui.theme.MinimalCardBorder
import com.jixiexiaoge.drivingassist.ui.theme.MinimalContainer
import com.jixiexiaoge.drivingassist.ui.theme.MinimalError
import com.jixiexiaoge.drivingassist.ui.theme.MinimalInk
import com.jixiexiaoge.drivingassist.ui.theme.MinimalSecondaryInk
import com.jixiexiaoge.drivingassist.ui.theme.MinimalSuccess
import com.jixiexiaoge.drivingassist.ui.theme.MinimalWarning
import com.navipilot.amap2tesla.ConnectionMode
import com.navipilot.amap2tesla.MapProjectionTarget
import com.navipilot.amap2tesla.projection.BluetoothAutoStartConfig
import com.navipilot.amap2tesla.projection.BluetoothAutoStartPrefs
import com.navipilot.amap2tesla.projection.PairedBluetoothDevice
import com.navipilot.amap2tesla.projection.QuietSpeakerPrefs
import com.jixiexiaoge.drivingassist.pilot.PilotPage
import com.navipilot.amap2tesla.ProjectionState
import com.navipilot.amap2tesla.network.TeslaVirtualIpService
import com.navipilot.amap2tesla.privileged.AdbWirelessActivator
import com.navipilot.amap2tesla.privileged.PrivilegedBridge
import com.navipilot.amap2tesla.projection.ProjectionService
import com.navipilot.amap2tesla.projection.SwipeDirection
import com.navipilot.amap2tesla.server.LocalProjectionServer
import com.navipilot.amap2tesla.update.GitHubReleaseInfo
import com.navipilot.amap2tesla.update.GitHubUpdateManager
import com.navipilot.amap2tesla.update.UpdateCheckResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private enum class AppPage(val zhLabel: String, val enLabel: String, val icon: String) {
    SETUP("准备", "Setup", "●"),
    PROJECTION("投屏", "Cast", "↗"),
    PILOT("领航", "Pilot", "◎"),
}

private data class SetupCheck(
    val title: String,
    val ready: Boolean,
    val detail: String,
    val actionText: String? = null,
    val action: (() -> Unit)? = null,
    val required: Boolean = true,
)

private data class ProjectionAppChoice(
    val displayName: String,
    val packageName: String,
    val installed: Boolean,
    val badge: String,
    val target: MapProjectionTarget? = null,
    val customSlotIndex: Int? = null,
    val activityClassName: String? = null,
)

@Composable
fun ProjectionHome() {
    val context = LocalContext.current
    var currentPage by remember {
        mutableStateOf(
            if (ProjectionState.running) AppPage.PROJECTION else AppPage.SETUP,
        )
    }
    var autoStartProjection by remember { mutableStateOf(false) }
    var autoLaunchAttempted by remember { mutableStateOf(false) }
    var autoActivateAttempted by remember { mutableStateOf(false) }
    var showSponsorQrDialog by remember { mutableStateOf(false) }
    var statusTick by remember { mutableIntStateOf(0) }
    val activatorState by AdbWirelessActivator.state.collectAsState()
    var daemonReady by remember { mutableStateOf(false) }
    var daemonDetail by remember { mutableStateOf("正在检测内置虚拟屏服务…") }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            AdbWirelessActivator.refreshCapabilities(context)
        }
        while (true) {
            delay(1_000)
            statusTick++
        }
    }
    LaunchedEffect(statusTick, activatorState.phase) {
        val probe = withContext(Dispatchers.IO) { PrivilegedBridge.probe(context) }
        val ready = probe.ready && probe.authorized
        daemonReady = ready
        daemonDetail = probe.detail
        if (!ready &&
            !autoActivateAttempted &&
            activatorState.phase == AdbWirelessActivator.Phase.IDLE
        ) {
            autoActivateAttempted = true
            val canAutoBootstrap = withContext(Dispatchers.IO) {
                val hasWriteSecure = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_SECURE_SETTINGS,
                ) == PackageManager.PERMISSION_GRANTED
                val adbWifiEnabled = runCatching {
                    Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1
                }.getOrDefault(false)
                hasWriteSecure || adbWifiEnabled
            }
            if (canAutoBootstrap) {
                AdbWirelessActivator.activate(context)
            }
        }
    }

    val setupChecks = rememberSetupChecks(
        refreshTick = statusTick,
        daemonReady = daemonReady,
        daemonDetail = daemonDetail,
        activatorState = activatorState,
    )
    val setupReady = setupChecks.filter { it.required }.all { it.ready }
    LaunchedEffect(setupReady, currentPage) {
        val currentPageReady = when (currentPage) {
            AppPage.SETUP -> true
            AppPage.PROJECTION -> setupReady
            AppPage.PILOT -> true
        }
        if (!currentPageReady) {
            currentPage = AppPage.SETUP
        }
    }
    LaunchedEffect(setupReady, currentPage, ProjectionState.running) {
        if (setupReady &&
            currentPage == AppPage.SETUP &&
            !ProjectionState.running &&
            !autoLaunchAttempted
        ) {
            autoLaunchAttempted = true
            autoStartProjection = true
            currentPage = AppPage.PROJECTION
        }
    }

    var pilotFullscreen by remember { mutableStateOf(false) }
    LaunchedEffect(currentPage) {
        if (currentPage != AppPage.PILOT) pilotFullscreen = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MinimalCanvas),
    ) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (currentPage) {
                AppPage.SETUP -> SetupPage(
                    checks = setupChecks,
                    setupReady = setupReady,
                    daemonReady = daemonReady,
                    activatorState = activatorState,
                    onContinue = {
                        autoStartProjection = true
                        currentPage = AppPage.PROJECTION
                    },
                )
                AppPage.PROJECTION -> ProjectionPage(
                    refreshTick = statusTick,
                    daemonReady = daemonReady,
                    autoStartRequested = autoStartProjection,
                    onAutoStartConsumed = { autoStartProjection = false },
                    onOpenSponsorship = { showSponsorQrDialog = true },
                )
                AppPage.PILOT -> PilotPage(
                    onFullscreenChange = { pilotFullscreen = it },
                )
            }
        }
        if (!pilotFullscreen) Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MinimalCard)
                .border(1.dp, MinimalCardBorder)
                .navigationBarsPadding()
                .height(54.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            AppPage.entries.forEach { page ->
                val enabled = when (page) {
                    AppPage.SETUP -> true
                    AppPage.PROJECTION -> setupReady
                    AppPage.PILOT -> true
                }
                val selected = currentPage == page
                val tint = when {
                    selected -> MinimalAccent
                    enabled -> MinimalSecondaryInk
                    else -> MinimalSecondaryInk.copy(alpha = 0.45f)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) MinimalAccent.copy(alpha = 0.10f) else Color.Transparent)
                        .clickable {
                            if (!enabled) {
                                Toast.makeText(
                                    context,
                                    AppLocale.pick(AppLocale.isEnglish(context), "请先完成准备页的配置", "Please finish setup first"),
                                    Toast.LENGTH_SHORT,
                                ).show()
                                return@clickable
                            }
                            if (currentPage == AppPage.PROJECTION && page == AppPage.SETUP) {
                                ProjectionService.stop(context)
                            }
                            currentPage = page
                        }
                        .padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = page.icon,
                        color = tint,
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = tr(page.zhLabel, page.enLabel),
                        color = tint,
                        maxLines = 1,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
    if (showSponsorQrDialog) {
        SponsorQrDialog(onDismiss = { showSponsorQrDialog = false })
    }
}

private fun stopOtherProjectionServices(context: Context) {
    ProjectionService.stop(context)
    TeslaVirtualIpService.stop(context)
}

@Composable
private fun rememberSetupChecks(
    refreshTick: Int,
    daemonReady: Boolean,
    daemonDetail: String,
    activatorState: AdbWirelessActivator.ActivationState,
): List<SetupCheck> {
    val context = LocalContext.current
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    val androidSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    val notificationReady = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val connectionMode = ConnectionMode.load(context)
    val networkReady = refreshTick.let {
        connectionMode == ConnectionMode.TESLA || isNetworkReady(context)
    }
    val projectionAppsReady = context.packageManager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
        0,
    ).any { it.activityInfo.packageName != context.packageName }
    val activating = activatorState.phase in setOf(
        AdbWirelessActivator.Phase.DISCOVERING,
        AdbWirelessActivator.Phase.PAIRING,
        AdbWirelessActivator.Phase.CONNECTING,
    )

    return listOf(
        SetupCheck(
            title = tr("Android 版本", "Android Version"),
            ready = androidSupported,
            detail = if (androidSupported) {
                tr("当前系统支持虚拟屏投屏", "Virtual display projection is supported")
            } else {
                tr("需要 Android 10 或更高版本", "Requires Android 10 or higher")
            },
        ),
        SetupCheck(
            title = tr("通知权限", "Notifications"),
            ready = notificationReady,
            detail = if (notificationReady) {
                tr("前台投屏服务通知可正常显示", "Foreground service notifications enabled")
            } else {
                tr("请允许通知，投屏服务需要前台运行", "Allow notifications for foreground casting")
            },
            actionText = if (!notificationReady) tr("授权通知", "Allow") else null,
            action = if (!notificationReady) ({ notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) else null,
        ),
        SetupCheck(
            title = tr("网络连接", "Network"),
            ready = networkReady,
            detail = when {
                connectionMode == ConnectionMode.TESLA -> tr("Tesla 模式将在投屏启动时自动开启手机热点", "Tesla mode enables hotspot automatically on start")
                networkReady -> tr("已连接网络，浏览器可访问本机服务", "Connected; browser can reach local server")
                else -> tr("请连接手机热点或同一局域网 Wi-Fi", "Connect hotspot or same Wi-Fi LAN")
            },
            actionText = tr("Wi-Fi 设置", "Wi-Fi"),
            action = { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) },
        ),
        SetupCheck(
            title = tr("投屏应用", "Apps to Cast"),
            ready = projectionAppsReady,
            detail = if (projectionAppsReady) {
                tr("可在投屏页的六个位置选择应用，无需预装车机地图", "Pick up to 6 apps on the Cast tab")
            } else {
                tr("请先安装至少一个可启动的应用", "Install at least one launchable app")
            },
        ),
        SetupCheck(
            title = tr("内置虚拟屏服务", "Virtual Display Daemon"),
            ready = daemonReady,
            detail = when {
                daemonReady -> daemonDetail.ifBlank { tr("内置常驻特权守护进程已就绪", "Built-in privileged daemon ready") }
                activatorState.phase != AdbWirelessActivator.Phase.IDLE ->
                    activatorState.message.ifBlank { tr("正在通过无线调试激活内置服务…", "Activating via Wireless Debugging…") }
                else -> tr("无需第三方工具，使用本机内置无线调试一键激活", "One-tap activation via built-in Wireless Debugging")
            },
            actionText = when {
                daemonReady -> null
                activating -> tr("激活中…", "Activating…")
                else -> tr("一键激活", "Activate")
            },
            action = if (!daemonReady && !activating) {
                { AdbWirelessActivator.activate(context) }
            } else {
                null
            },
        ),
        run {
            val ignoringBattery = runCatching {
                context.getSystemService(PowerManager::class.java)
                    ?.isIgnoringBatteryOptimizations(context.packageName) == true
            }.getOrDefault(false)
            SetupCheck(
                title = tr("锁屏后台保活", "Background Keep-Alive"),
                ready = ignoringBattery,
                detail = if (ignoringBattery) {
                    tr("已加入系统电池优化白名单，锁屏可持续后台投屏", "Exempt from battery optimization for screen-off casting")
                } else {
                    tr("建议允许忽略电池优化，防止锁屏后系统暂停投屏或断网", "Recommended to keep casting active when screen is locked")
                },
                actionText = if (!ignoringBattery) tr("允许后台", "Allow") else null,
                action = if (!ignoringBattery) {
                    {
                        val requestIntent = Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${context.packageName}"),
                        )
                        runCatching { context.startActivity(requestIntent) }
                            .onFailure {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                    )
                                }
                            }
                    }
                } else {
                    null
                },
                required = false,
            )
        },
    )
}

@Composable
private fun SetupPage(
    checks: List<SetupCheck>,
    setupReady: Boolean,
    daemonReady: Boolean,
    activatorState: AdbWirelessActivator.ActivationState,
    onContinue: () -> Unit,
) {
    val context = LocalContext.current
    var showPrivilegeGuide by remember { mutableStateOf(false) }

    PageLayout(
        title = tr("准备", "Setup"),
    ) {
        val missingCount = checks.count { it.required && !it.ready }
        HeroCard(
            eyebrow = if (setupReady) "READY" else "SETUP",
            title = if (setupReady) {
                tr("环境已就绪", "Ready to Cast")
            } else {
                tr("还差 $missingCount 项配置", "$missingCount item(s) remaining")
            },
            body = if (setupReady) {
                tr("可以开始投屏（高清特斯拉比例 1168×912）", "Ready for Tesla widescreen casting (1168×912)")
            } else {
                tr("完成以下检查后解锁全部功能", "Complete the required checks below")
            },
        )
        UsageNoticeCard()
        if (!daemonReady) {
            AdbActivationCard(
                activatorState = activatorState,
                onActivate = { AdbWirelessActivator.activate(context) },
                onOpenWirelessDebugging = { AdbWirelessActivator.openWirelessDebuggingSettings(context) },
                onSubmitPairingCode = { code -> AdbWirelessActivator.pairAndActivate(context, code) },
                onShowGuide = { showPrivilegeGuide = true },
            )
        }
        checks.forEach { check ->
            SetupStatusCard(check)
        }
        checks.filterNot { it.ready }.takeIf { it.isNotEmpty() }?.let { missingChecks ->
            GuidanceCard(
                missingChecks = missingChecks,
                onShowPrivilegeGuide = if (!daemonReady) {
                    { showPrivilegeGuide = true }
                } else {
                    null
                },
            )
        }
        LanguageSettingCard()
        Button(
            enabled = setupReady,
            onClick = onContinue,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(tr("一键投屏", "Start Casting"))
        }
    }
    if (showPrivilegeGuide) {
        PrivilegeSetupDialog(
            onDismiss = { showPrivilegeGuide = false },
            onOpenWirelessDebugging = {
                AdbWirelessActivator.openWirelessDebuggingSettings(context)
            },
            onActivate = {
                showPrivilegeGuide = false
                AdbWirelessActivator.activate(context)
            },
        )
    }
}

@Composable
private fun AdbActivationCard(
    activatorState: AdbWirelessActivator.ActivationState,
    onActivate: () -> Unit,
    onOpenWirelessDebugging: () -> Unit,
    onSubmitPairingCode: (String) -> Unit,
    onShowGuide: () -> Unit,
) {
    var pairingCode by remember { mutableStateOf("") }
    var showPairingInput by remember { mutableStateOf(false) }
    val needsPairing = activatorState.phase == AdbWirelessActivator.Phase.NEEDS_PAIRING || showPairingInput
    val busy = activatorState.phase in setOf(
        AdbWirelessActivator.Phase.DISCOVERING,
        AdbWirelessActivator.Phase.PAIRING,
        AdbWirelessActivator.Phase.CONNECTING,
    )

    GlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("内置 ADB 无线调试激活", color = MinimalInk, fontWeight = FontWeight.Bold)
            Text(
                activatorState.message.ifBlank { "点击「一键激活服务」自动连接本机无线调试；首次使用需配对一次。" },
                color = if (activatorState.phase == AdbWirelessActivator.Phase.ERROR) {
                    MinimalError
                } else {
                    MinimalSecondaryInk
                },
                style = MaterialTheme.typography.bodySmall,
            )
            if (activatorState.phase == AdbWirelessActivator.Phase.NEEDS_PAIRING ||
                activatorState.pairingEndpoint != null
            ) {
                Text(
                    "检测到配对端口 ${activatorState.pairingEndpoint?.port ?: "等待中"}：可在下方或通知栏输入 6 位无线配对码。",
                    color = MinimalSuccess,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (needsPairing) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = pairingCode,
                        onValueChange = { input ->
                            pairingCode = input.filter { it.isDigit() }.take(6)
                        },
                        label = { Text("6 位配对码") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        enabled = pairingCode.length == 6 && !busy,
                        onClick = { onSubmitPairingCode(pairingCode) },
                    ) {
                        Text("配对")
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    onClick = onActivate,
                ) {
                    Text(if (busy) "正在激活…" else "一键激活服务")
                }
                OutlinedButton(onClick = onOpenWirelessDebugging) {
                    Text("无线调试")
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(onClick = { showPairingInput = !showPairingInput }) {
                    Text(if (needsPairing) "收起配对码" else "输入配对码")
                }
                TextButton(onClick = onShowGuide) {
                    Text("配置说明")
                }
            }
        }
    }
}

@Composable
private fun SetupStatusCard(check: SetupCheck) {
    GlassCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusDot(check.ready)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    check.title,
                    fontWeight = FontWeight.SemiBold,
                    color = MinimalInk,
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(check.detail, style = MaterialTheme.typography.bodySmall, color = MinimalSecondaryInk)
            }
            if (check.action != null) {
                TextButton(
                    onClick = check.action,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(check.actionText ?: tr("处理", "Fix"), style = MaterialTheme.typography.labelMedium)
                }
            } else {
                Text(
                    if (check.ready) tr("已就绪", "Ready") else tr("待配置", "Pending"),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (check.ready) MinimalSuccess.copy(alpha = 0.12f)
                            else MinimalWarning.copy(alpha = 0.12f),
                        )
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    color = if (check.ready) MinimalSuccess else MinimalWarning,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun GuidanceCard(
    missingChecks: List<SetupCheck>,
    onShowPrivilegeGuide: (() -> Unit)?,
) {
    GlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("下一步", color = MinimalInk, fontWeight = FontWeight.Bold)
            Text(
                "优先完成「${missingChecks.first().title}」，全部完成后将自动解锁投屏。",
                color = MinimalAccent,
                style = MaterialTheme.typography.bodySmall,
            )
            onShowPrivilegeGuide?.let { showGuide ->
                TextButton(onClick = showGuide) {
                    Text("查看内置无线调试配置步骤")
                }
            }
        }
    }
}

@Composable
private fun PrivilegeSetupDialog(
    onDismiss: () -> Unit,
    onOpenWirelessDebugging: () -> Unit,
    onActivate: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("内置无线调试激活说明", fontWeight = FontWeight.Bold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "无需安装 Stellar 或 Shizuku：特投屏内置无线 ADB 通道，" +
                        "直接启动本机常驻虚拟屏守护进程。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "1. 手机连接 Wi-Fi，点击下方“无线调试”打开系统“无线调试”开关。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "2. 首次使用时点击“使用配对码配对设备”，记下 6 位配对码，在通知栏或本页输入完成配对。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "3. 配对完成后点击“一键激活”，后续重启手机后通常只需一键即可自动恢复。",
                    color = MinimalSecondaryInk,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onActivate) {
                Text("一键激活")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onOpenWirelessDebugging) {
                    Text("无线调试")
                }
                TextButton(onClick = onDismiss) {
                    Text("关闭")
                }
            }
        },
    )
}

@Composable
internal fun ProjectionPage(
    refreshTick: Int,
    daemonReady: Boolean,
    autoStartRequested: Boolean,
    onAutoStartConsumed: () -> Unit,
    onOpenSponsorship: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    var startJob by remember { mutableStateOf<Job?>(null) }
    val projectionApps = rememberProjectionApps(context, refreshTick)
    var selectedApp by remember { mutableStateOf(projectionApps.firstOrNull { it.installed } ?: projectionApps.first()) }
    var mode by remember { mutableStateOf(ConnectionMode.load(context)) }
    var pendingSwitchApp by remember { mutableStateOf<ProjectionAppChoice?>(null) }
    var editingCustomSlot by remember { mutableStateOf<Int?>(null) }
    val running = ProjectionState.running.also { refreshTick }
    LaunchedEffect(projectionApps) {
        if (projectionApps.none { it.packageName == selectedApp.packageName && it.installed }) {
            selectedApp = projectionApps.firstOrNull { it.installed } ?: projectionApps.first()
        } else {
            selectedApp = projectionApps.first { it.packageName == selectedApp.packageName }
        }
    }
    LaunchedEffect(ProjectionState.currentPackageName) {
        projectionApps.firstOrNull { it.packageName == ProjectionState.currentPackageName }?.let {
            selectedApp = it
        }
    }
    fun startProjectionForApp(app: ProjectionAppChoice, stopCurrent: Boolean = false) {
        if (preparing) return
        if (!app.installed) {
            Toast.makeText(context, "请先设置要投屏的 App", Toast.LENGTH_SHORT).show()
            return
        }
        preparing = true
        startJob = scope.launch {
            try {
                if (stopCurrent) {
                    ProjectionService.stop(context)
                    withTimeout(5_000) { while (ProjectionState.running) delay(50) }
                }
                awaitProjectionNetwork(context, mode)
                startProjection(context, mode, app)
            } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                Toast.makeText(context, "停止原投屏超时，请重试", Toast.LENGTH_LONG).show()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Toast.makeText(context, "投屏启动失败：${error.rootMessage()}", Toast.LENGTH_LONG).show()
            } finally {
                preparing = false
            }
        }
    }
    fun startSelectedProjection() {
        startProjectionForApp(selectedApp)
    }
    val vpnPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            Toast.makeText(context, "Tesla 网络授权未完成", Toast.LENGTH_SHORT).show()
        } else {
            startSelectedProjection()
        }
    }
    LaunchedEffect(autoStartRequested) {
        if (!autoStartRequested) return@LaunchedEffect
        onAutoStartConsumed()
        when {
            !selectedApp.installed ->
                Toast.makeText(context, "请先在六个自定义位置中选择要投屏的 App", Toast.LENGTH_SHORT).show()
            !daemonReady ->
                Toast.makeText(context, "内置虚拟屏服务未就绪，请返回准备页一键激活", Toast.LENGTH_SHORT).show()
            mode == ConnectionMode.TESLA && !TeslaVirtualIpService.isReady() ->
                VpnService.prepare(context)?.let(vpnPermission::launch) ?: startSelectedProjection()
            else -> startSelectedProjection()
        }
    }

    PageLayout(
        title = tr("投屏", "Cast"),
    ) {
        HeroCard(
            eyebrow = if (running) "LIVE" else "PROJECTION",
            title = if (running) {
                tr("${selectedApp.displayName} 投屏运行中", "Casting ${selectedApp.displayName}")
            } else {
                tr("选择喜欢的 App，自由投屏", "Pick an app to cast")
            },
        )
        if (running) {
            VirtualTouchpadCard(
                ready = ProjectionState.displayId != null,
                pipReady = ProjectionState.pipDisplayId != null,
                onSwipe = { direction, targetPip -> ProjectionService.swipe(direction, targetPip) },
            )
        }
        UsageNoticeCard()
        GlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("投屏应用", "Apps"), color = MinimalInk, fontWeight = FontWeight.Bold)
                Text(
                    tr("六个位置均可自定义，点击已选应用可更换或清除。", "6 customizable slots. Tap the selected app to change or clear."),
                    color = MinimalSecondaryInk,
                    style = MaterialTheme.typography.bodySmall,
                )
                AppGrid(
                    apps = projectionApps,
                    selectedApp = selectedApp,
                    running = running || preparing,
                    onSelect = { app ->
                        if (app.customSlotIndex != null && !running && (!app.installed || app.packageName == selectedApp.packageName)) {
                            editingCustomSlot = app.customSlotIndex
                        } else if (!app.installed) {
                            Toast.makeText(
                                context,
                                AppLocale.pick(AppLocale.isEnglish(context), "请先设置或安装 ${app.displayName}", "Please configure or install ${app.displayName}"),
                                Toast.LENGTH_SHORT,
                            ).show()
                        } else if (running && app.packageName != selectedApp.packageName) {
                            pendingSwitchApp = app
                        } else {
                            selectedApp = app
                            app.target?.let { MapProjectionTarget.save(context, it) }
                        }
                    },
                )
                Text(tr("投屏方式", "Connection Mode"), color = MinimalInk, fontWeight = FontWeight.Bold)
                ConnectionModeSelector(
                    selected = mode,
                    enabled = !running && !preparing,
                    onSelect = {
                        mode = it
                        ConnectionMode.save(context, it)
                    },
                )
                AccessUrlCard(mode = mode, running = running)
                Text(
                    "${tr("状态", "Status")} · ${ProjectionState.status}",
                    color = MinimalSecondaryInk,
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        modifier = Modifier.weight(1f),
                        enabled = selectedApp.installed && !running && !preparing,
                        onClick = {
                            when {
                                !daemonReady ->
                                    Toast.makeText(
                                        context,
                                        AppLocale.pick(AppLocale.isEnglish(context), "请先在“准备”页面激活内置虚拟屏服务", "Please activate the virtual display daemon on Setup first"),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                mode == ConnectionMode.TESLA && !TeslaVirtualIpService.isReady() ->
                                    VpnService.prepare(context)?.let(vpnPermission::launch) ?: startSelectedProjection()
                                else -> startSelectedProjection()
                            }
                        },
                    ) { Text(tr("免费开始投屏", "Start Casting")) }
                    OutlinedButton(enabled = running || preparing, onClick = {
                        startJob?.cancel()
                        ProjectionService.stop(context)
                    }) { Text(tr("停止", "Stop")) }
                }
            }
        }
        if (selectedApp.target == MapProjectionTarget.AMAP_AUTO) {
            GlassCard {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(tr("高德快捷导航", "Amap Shortcuts"), color = MinimalInk, fontWeight = FontWeight.Bold)
                    Row {
                        Button(onClick = { sendAmapShortcut(context, 0) }) { Text(tr("回家", "Home")) }
                        Spacer(Modifier.width(12.dp))
                        Button(onClick = { sendAmapShortcut(context, 1) }) { Text(tr("公司", "Work")) }
                    }
                }
            }
        }
        QuietSpeakerCard()
        BluetoothAutoStartCard()
        LanguageSettingCard()
        GitHubUpdateCard()
        CarPlayHintCard()
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            TextButton(onClick = onOpenSponsorship) {
                Text(tr("喜欢特投屏？自愿赞助支持开发", "Enjoy Map2Tesla? Support development"))
            }
        }
    }

    pendingSwitchApp?.let { app ->
        AlertDialog(
            onDismissRequest = { pendingSwitchApp = null },
            title = { Text(tr("切换投屏应用？", "Switch App?")) },
            text = {
                Text(
                    tr(
                        "当前投屏会先自动断开，然后将 ${app.displayName} 推送到新的虚拟屏。",
                        "The current session will disconnect and cast ${app.displayName} to a new virtual display.",
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingSwitchApp = null
                        selectedApp = app
                        app.target?.let { MapProjectionTarget.save(context, it) }
                        startProjectionForApp(app, stopCurrent = true)
                    },
                ) {
                    Text(tr("切换", "Switch"))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingSwitchApp = null }) {
                    Text(tr("取消", "Cancel"))
                }
            },
        )
    }

    editingCustomSlot?.let { slotIndex ->
        AppPickerDialog(
            slotIndex = slotIndex,
            apps = rememberLaunchableProjectionApps(context, refreshTick),
            onSelect = { app ->
                saveCustomProjectionApp(context, slotIndex, app)
                selectedApp = app.copy(customSlotIndex = slotIndex)
                editingCustomSlot = null
            },
            onClear = {
                clearCustomProjectionApp(context, slotIndex)
                if (selectedApp.customSlotIndex == slotIndex) {
                    selectedApp = projectionApps.first()
                }
                editingCustomSlot = null
            },
            onDismiss = { editingCustomSlot = null },
        )
    }
}

@Composable
private fun CarPlayHintCard() {
    GlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                tr("CarPlay 投屏说明", "CarPlay Projection Tip"),
                color = MinimalAccent,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                tr(
                    "本应用已移除内置 CarPlay 功能以保持轻量稳定。如需使用 CarPlay，建议安装 CarMore、CarUp、Display 等支持 CarPlay 的工具，再添加到上方投屏应用槽位即可投屏出 CarPlay。",
                    "Built-in CarPlay has been removed to keep the app lightweight and stable. To use CarPlay, install a CarPlay tool such as CarMore, CarUp, or Display and cast it via the app slots above.",
                ),
                color = MinimalSecondaryInk,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun UsageNoticeCard() {
    GlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                tr("永久免费 · 极简专注", "Free Forever · Minimalist"),
                color = MinimalSuccess,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                tr(
                    "所有投屏功能不限时、无需会员。赞助完全自愿，不影响任何功能。",
                    "All casting features are unlimited with no subscription required.",
                ),
                color = MinimalSecondaryInk,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun QuietSpeakerCard() {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(QuietSpeakerPrefs.isEnabled(context)) }
    GlassCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(tr("投屏静音手机外放", "Mute Phone Speaker"), color = MinimalInk, fontWeight = FontWeight.SemiBold)
                Text(
                    tr(
                        "未连蓝牙/耳机时自动静音手机扬声器；连接特斯拉蓝牙音频时自动放行，退出投屏恢复原音量。",
                        "Automatically mute phone speaker unless Bluetooth/headset is active; restores volume on stop.",
                    ),
                    color = MinimalSecondaryInk,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = enabled,
                onCheckedChange = { checked ->
                    enabled = checked
                    QuietSpeakerPrefs.setEnabled(context, checked)
                    ProjectionService.syncQuietSpeaker()
                },
            )
        }
    }
}

@Composable
private fun GitHubUpdateCard() {
    val context = LocalContext.current
    val isEn = rememberIsEnglish()
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var statusText by remember(isEn) {
        mutableStateOf(
            AppLocale.pick(
                isEn,
                "当前版本 v${BuildConfig.VERSION_NAME} · GitHub Release 自动更新",
                "Version v${BuildConfig.VERSION_NAME} · GitHub Release Updates",
            ),
        )
    }
    var updateInfo by remember { mutableStateOf<GitHubReleaseInfo?>(null) }

    GlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(tr("版本与更新", "Version & Updates"), color = MinimalInk, fontWeight = FontWeight.SemiBold)
                    Text(statusText, color = MinimalSecondaryInk, style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(
                    enabled = !checking && !downloading,
                    onClick = {
                        checking = true
                        statusText = AppLocale.pick(isEn, "正在检查 GitHub 最新版本…", "Checking GitHub releases…")
                        scope.launch {
                            val result = GitHubUpdateManager.checkForUpdate(BuildConfig.VERSION_NAME)
                            checking = false
                            when (result) {
                                is UpdateCheckResult.UpdateAvailable -> {
                                    updateInfo = result.release
                                    statusText = AppLocale.pick(
                                        isEn,
                                        "发现新版本 ${result.release.tagName}（当前 v${BuildConfig.VERSION_NAME}）",
                                        "Update available: ${result.release.tagName} (current v${BuildConfig.VERSION_NAME})",
                                    )
                                }
                                is UpdateCheckResult.UpToDate -> {
                                    updateInfo = null
                                    statusText = AppLocale.pick(
                                        isEn,
                                        "已是最新版本 v${result.currentVersion}",
                                        "Up to date (v${result.currentVersion})",
                                    )
                                }
                                is UpdateCheckResult.Error -> {
                                    statusText = AppLocale.pick(
                                        isEn,
                                        "检查失败：${result.message}",
                                        "Check failed: ${result.message}",
                                    )
                                }
                            }
                        }
                    },
                ) {
                    Text(if (checking) tr("检查中…", "Checking…") else tr("检查更新", "Check"))
                }
            }
            val pending = updateInfo
            if (pending != null) {
                if (pending.releaseNotes.isNotBlank()) {
                    Text(
                        pending.releaseNotes.take(280),
                        color = MinimalSecondaryInk,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (downloading) {
                    LinearProgressIndicator(
                        progress = { (progress.coerceIn(0, 100)) / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !downloading && pending.apkDownloadUrl != null,
                    onClick = {
                        downloading = true
                        progress = 0
                        statusText = AppLocale.pick(isEn, "正在下载 ${pending.tagName}…", "Downloading ${pending.tagName}…")
                        scope.launch {
                            val downloadResult = GitHubUpdateManager.downloadApk(context, pending) { pct ->
                                progress = pct
                            }
                            downloading = false
                            downloadResult.onSuccess { apkFile ->
                                statusText = AppLocale.pick(isEn, "下载完成，正在拉起安装…", "Downloaded, launching installer…")
                                runCatching {
                                    if (!GitHubUpdateManager.installApk(context, apkFile)) {
                                        statusText = AppLocale.pick(isEn, "请授予安装未知应用权限后重试", "Allow installing unknown apps and retry")
                                    }
                                }.onFailure { err ->
                                    statusText = AppLocale.pick(isEn, "无法拉起安装：${err.rootMessage()}", "Install failed: ${err.rootMessage()}")
                                }
                            }.onFailure { err ->
                                statusText = AppLocale.pick(isEn, "下载失败：${err.rootMessage()}", "Download failed: ${err.rootMessage()}")
                            }
                        }
                    },
                ) {
                    Text(
                        if (downloading) {
                            tr("下载中 $progress%", "Downloading $progress%")
                        } else {
                            tr("下载并安装 ${pending.tagName}", "Download & Install ${pending.tagName}")
                        },
                    )
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !downloading,
                    onClick = {
                        if (!GitHubUpdateManager.openReleasePage(context, pending)) {
                            statusText = AppLocale.pick(isEn, "无法打开浏览器", "Unable to open browser")
                        }
                    },
                ) {
                    Text(tr("浏览器打开下载页（国内兜底）", "Open Release Page in Browser"))
                }
            }
        }
    }
}
@Composable
private fun AppGrid(
    apps: List<ProjectionAppChoice>,
    selectedApp: ProjectionAppChoice,
    running: Boolean,
    onSelect: (ProjectionAppChoice) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        apps.chunked(3).forEach { rowApps ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rowApps.forEach { app ->
                    val selected = app.packageName == selectedApp.packageName
                    Card(
                        modifier = Modifier
                            .weight(1f)
                            .border(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = when {
                                    selected -> MinimalAccent
                                    app.installed -> MinimalCardBorder
                                    else -> MinimalCardBorder
                                },
                                shape = RoundedCornerShape(14.dp),
                            )
                            .clickable { onSelect(app) },
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = when {
                                selected -> MinimalAccent.copy(alpha = 0.08f)
                                app.installed -> MinimalContainer
                                else -> MinimalCanvas
                            },
                        ),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 104.dp)
                                .padding(horizontal = 6.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ProjectionAppIcon(app)
                            Spacer(Modifier.size(4.dp))
                            Text(
                                app.displayName,
                                color = if (app.installed) MinimalInk else MinimalSecondaryInk,
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.Center,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
                    }
                }
                repeat(3 - rowApps.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ProjectionAppIcon(app: ProjectionAppChoice) {
    val context = LocalContext.current
    val icon = remember(app.packageName, app.installed) {
        if (!app.installed) {
            null
        } else {
            runCatching { context.packageManager.getApplicationIcon(app.packageName) }.getOrNull()
        }
    }

    if (icon == null) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(Color(0xFF1F2937)),
            contentAlignment = Alignment.Center,
        ) {
            Text("+", color = Color(0xFF94A3B8), style = MaterialTheme.typography.titleLarge)
        }
    } else {
        AndroidView(
            modifier = Modifier.size(44.dp),
            factory = { viewContext ->
                ImageView(viewContext).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
            },
            update = { imageView -> imageView.setImageDrawable(icon) },
        )
    }
}

@Composable
private fun AppPickerDialog(
    slotIndex: Int,
    apps: List<ProjectionAppChoice>,
    onSelect: (ProjectionAppChoice) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val slotPrefs = remember(context) {
        context.getSharedPreferences(PREF_CUSTOM_PROJECTION_APPS, Context.MODE_PRIVATE)
    }
    var selectedDpi by remember(slotIndex) {
        mutableIntStateOf(slotPrefs.getInt("slot_${slotIndex}_dpi", 240).takeIf { it in setOf(180, 240, 300) } ?: 240)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("设置自定义 App ${slotIndex + 1}", "Custom App Slot ${slotIndex + 1}")) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        tr("画面缩放 DPI", "Display DPI"),
                        style = MaterialTheme.typography.labelMedium,
                        color = MinimalSecondaryInk,
                        modifier = Modifier.weight(1f),
                    )
                    listOf(
                        180 to tr("小字180", "180"),
                        240 to tr("标准240", "240"),
                        300 to tr("大字300", "300"),
                    ).forEach { (dpi, label) ->
                        val active = selectedDpi == dpi
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (active) MinimalAccent else MinimalContainer)
                                .clickable {
                                    selectedDpi = dpi
                                    slotPrefs.edit().putInt("slot_${slotIndex}_dpi", dpi).apply()
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (active) Color.White else MinimalInk,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                }
                if (apps.isEmpty()) {
                    Text(tr("没有找到可选择的应用。", "No launchable apps found."), color = Color(0xFF64748B))
                } else {
                    apps.forEach { app ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onSelect(app) }
                                .background(Color(0x0F0EA5E9))
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF0EA5E9)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(app.badge, color = Color.White, fontWeight = FontWeight.Black)
                            }
                            Column {
                                Text(app.displayName, fontWeight = FontWeight.Bold)
                                Text(app.packageName, style = MaterialTheme.typography.bodySmall, color = Color(0xFF64748B))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(tr("取消", "Cancel"))
            }
        },
        dismissButton = {
            TextButton(onClick = onClear) {
                Text(tr("清空", "Clear"))
            }
        },
    )
}

@Composable
private fun ConnectionModeSelector(
    selected: ConnectionMode,
    enabled: Boolean,
    onSelect: (ConnectionMode) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MinimalContainer)
            .border(1.dp, MinimalCardBorder, RoundedCornerShape(14.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ConnectionMode.entries.sortedByDescending { it == ConnectionMode.TESLA }.forEach { mode ->
            val active = selected == mode
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (active) MinimalCard else Color.Transparent)
                    .border(
                        width = if (active) 1.dp else 0.dp,
                        color = if (active) MinimalCardBorder else Color.Transparent,
                        shape = RoundedCornerShape(11.dp),
                    )
                    .clickable(enabled = enabled) { onSelect(mode) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (mode == ConnectionMode.TESLA) {
                        tr("Tesla 固定地址", "Tesla Fixed IP")
                    } else {
                        tr("局域网地址", "LAN IP")
                    },
                    color = if (active) MinimalAccent else MinimalSecondaryInk,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
    if (!enabled) {
        Text(
            tr("运行中不可切换连接方式", "Cannot switch mode while casting"),
            color = MinimalSecondaryInk,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun BluetoothAutoStartCard() {
    val context = LocalContext.current
    var config by remember { mutableStateOf(BluetoothAutoStartPrefs.load(context)) }
    var showPicker by remember { mutableStateOf(false) }
    var bondedDevices by remember { mutableStateOf<List<PairedBluetoothDevice>>(emptyList()) }

    fun openDevicePicker() {
        bondedDevices = BluetoothAutoStartPrefs.listBondedDevices(context)
        showPicker = true
    }

    val btPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            openDevicePicker()
        } else {
            Toast.makeText(context, "需要蓝牙权限以读取已配对的车机设备", Toast.LENGTH_SHORT).show()
        }
    }

    fun requestOrOpenPicker() {
        if (BluetoothAutoStartPrefs.hasBluetoothConnectPermission(context)) {
            openDevicePicker()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }

    fun persist(updated: BluetoothAutoStartConfig) {
        config = updated
        BluetoothAutoStartPrefs.save(context, updated)
    }

    GlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(tr("上车蓝牙自动启停", "Bluetooth Auto-Start"), color = MinimalInk, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = if (config.deviceName != null) {
                            tr("已绑定：${config.deviceName}", "Bound: ${config.deviceName}")
                        } else {
                            tr("连上车机蓝牙自动开投，下车断开自动停", "Auto-start casting when car Bluetooth connects")
                        },
                        color = MinimalSecondaryInk,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = config.enabled,
                    onCheckedChange = { checked ->
                        if (checked && config.deviceAddress == null) {
                            requestOrOpenPicker()
                        } else {
                            persist(config.copy(enabled = checked))
                        }
                    },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    modifier = Modifier.weight(1f),
                    onClick = { requestOrOpenPicker() },
                ) {
                    Text(
                        if (config.deviceAddress == null) {
                            tr("选择车机蓝牙", "Select Car Bluetooth")
                        } else {
                            tr("更换车机蓝牙", "Change Device")
                        },
                    )
                }
                if (config.deviceAddress != null) {
                    TextButton(
                        onClick = {
                            persist(
                                config.copy(
                                    enabled = false,
                                    deviceAddress = null,
                                    deviceName = null,
                                ),
                            )
                        },
                    ) {
                        Text(tr("清除", "Clear"), color = Color(0xFF94A3B8))
                    }
                }
            }
            if (config.deviceAddress != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = tr(
                            "蓝牙断开 ${config.disconnectGraceSeconds} 秒后自动停止",
                            "Auto-stop ${config.disconnectGraceSeconds}s after Bluetooth disconnects",
                        ),
                        color = MinimalSecondaryInk,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Switch(
                        checked = config.autoStopOnDisconnect,
                        onCheckedChange = { checked ->
                            persist(config.copy(autoStopOnDisconnect = checked))
                        },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = tr(
                            "同步自动启停领航服务",
                            "Auto-start/stop Pilot service together",
                        ),
                        color = MinimalSecondaryInk,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Switch(
                        checked = config.syncPilotService,
                        onCheckedChange = { checked ->
                            persist(config.copy(syncPilotService = checked))
                        },
                    )
                }
            }
        }
    }

    val notifContext = LocalContext.current
    var notifBannerEnabled by remember {
        mutableStateOf(com.navipilot.amap2tesla.projection.CarNotificationStore.isEnabled(notifContext))
    }
    GlassCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    tr("车机顶部通知横幅", "Car Top Notification Banner"),
                    color = MinimalInk,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    tr(
                        "手机来微信/短信时在特斯拉顶部弹出 6 秒横幅",
                        "Show phone notifications on Tesla browser top bar for 6s",
                    ),
                    color = MinimalSecondaryInk,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Switch(
                checked = notifBannerEnabled,
                onCheckedChange = { checked ->
                    notifBannerEnabled = checked
                    com.navipilot.amap2tesla.projection.CarNotificationStore.setEnabled(notifContext, checked)
                },
            )
        }
    }

    if (showPicker) {
        AlertDialog(
            onDismissRequest = { showPicker = false },
            title = { Text("选择车机蓝牙设备") },
            text = {
                if (bondedDevices.isEmpty()) {
                    Text("未检测到已配对蓝牙设备，请先在系统蓝牙中配对您的车机（如 Tesla Model 3/Y）。")
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        bondedDevices.forEach { device ->
                            val selected = device.address.equals(config.deviceAddress, ignoreCase = true)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (selected) MinimalAccent.copy(alpha = 0.12f)
                                        else MinimalContainer,
                                    )
                                    .clickable {
                                        persist(
                                            config.copy(
                                                enabled = true,
                                                deviceAddress = device.address,
                                                deviceName = device.name,
                                            ),
                                        )
                                        showPicker = false
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = device.name,
                                        color = MinimalInk,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = device.address,
                                        color = MinimalSecondaryInk,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                if (selected) {
                                    Text("已选", color = MinimalAccent, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPicker = false }) {
                    Text("关闭")
                }
            },
        )
    }
}

@Composable
private fun VirtualTouchpadCard(
    ready: Boolean,
    pipReady: Boolean,
    onSwipe: (SwipeDirection, Boolean) -> Boolean,
) {
    val haptic = LocalHapticFeedback.current
    val thresholdPx = with(LocalDensity.current) { 42.dp.toPx() }
    var targetPip by remember { mutableStateOf(false) }
    var feedbackLabel by remember { mutableStateOf<String?>(null) }
    var feedbackSeq by remember { mutableIntStateOf(0) }

    LaunchedEffect(pipReady) {
        targetPip = pipReady
    }

    LaunchedEffect(feedbackSeq) {
        if (feedbackSeq == 0) return@LaunchedEffect
        delay(900)
        feedbackLabel = null
    }

    fun triggerSwipe(direction: SwipeDirection) {
        val usePip = pipReady && targetPip
        if (!usePip && !ready) return
        if (onSwipe(direction, usePip)) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            feedbackLabel = "${direction.arrow} ${direction.label}"
            feedbackSeq++
        }
    }

    GlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(tr("虚拟屏触摸板", "Virtual Touchpad"), color = MinimalInk, fontWeight = FontWeight.SemiBold)
                if (pipReady) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TouchpadTargetChip(
                            label = tr("主屏", "Main"),
                            selected = !targetPip,
                            onClick = { targetPip = false },
                        )
                        TouchpadTargetChip(
                            label = tr("悬浮窗", "PiP"),
                            selected = targetPip,
                            onClick = { targetPip = true },
                        )
                    }
                } else {
                    Text(
                        text = when {
                            !ready -> tr("等待虚拟屏就绪", "Waiting for display")
                            feedbackLabel != null -> tr("已发送 $feedbackLabel", "Sent $feedbackLabel")
                            else -> tr("支持上下左右滑动", "Swipe in any direction")
                        },
                        color = if (feedbackLabel != null) MinimalSuccess else MinimalSecondaryInk,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(MinimalContainer)
                    .border(
                        width = 1.dp,
                        color = if (feedbackLabel != null) MinimalAccent else MinimalCardBorder,
                        shape = RoundedCornerShape(16.dp),
                    )
                    .pointerInput(ready, pipReady, targetPip, thresholdPx) {
                        if (!ready && !pipReady) return@pointerInput
                        var totalDx = 0f
                        var totalDy = 0f
                        detectDragGestures(
                            onDragStart = {
                                totalDx = 0f
                                totalDy = 0f
                            },
                            onDragEnd = {
                                SwipeDirection.classify(totalDx, totalDy, thresholdPx)
                                    ?.let(::triggerSwipe)
                                totalDx = 0f
                                totalDy = 0f
                            },
                            onDragCancel = {
                                totalDx = 0f
                                totalDy = 0f
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                totalDx += dragAmount.x
                                totalDy += dragAmount.y
                            },
                        )
                    }
                    .padding(16.dp),
            ) {
                Text(
                    "↑ 上滑",
                    color = Color(0x887DD3FC),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
                Text(
                    "↓ 下滑",
                    color = Color(0x887DD3FC),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
                Text(
                    "← 左滑",
                    color = Color(0x887DD3FC),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.align(Alignment.CenterStart),
                )
                Text(
                    "右滑 →",
                    color = Color(0x887DD3FC),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.align(Alignment.CenterEnd),
                )
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = feedbackLabel ?: if (pipReady && targetPip) "在此区域滑动遥控悬浮窗" else "在此区域滑动遥控车机",
                        color = if (feedbackLabel != null) MinimalAccent else MinimalInk,
                        style = if (feedbackLabel != null) {
                            MaterialTheme.typography.headlineSmall
                        } else {
                            MaterialTheme.typography.titleMedium
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (feedbackLabel == null) {
                        Text(
                            text = "单指上下左右轻划即可发送指令",
                            color = MinimalSecondaryInk,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TouchpadTargetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) MinimalAccent.copy(alpha = 0.12f) else MinimalContainer)
            .border(
                width = 1.dp,
                color = if (selected) MinimalAccent else MinimalCardBorder,
                shape = RoundedCornerShape(999.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            color = if (selected) MinimalAccent else MinimalSecondaryInk,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun AccessUrlCard(
    mode: ConnectionMode,
    running: Boolean,
) {
    val lanIpv4 by produceState<String?>(initialValue = null, key1 = mode, key2 = running) {
        if (mode != ConnectionMode.LAN) {
            value = null
            return@produceState
        }
        while (true) {
            value = withContext(Dispatchers.IO) { LocalProjectionServer.resolveLocalLanIpv4() }
            delay(2_000)
        }
    }
    val url = ProjectionState.accessUrl ?: defaultAccessUrl(mode, lanIpv4)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MinimalContainer)
            .border(1.dp, MinimalCardBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(tr("浏览器地址", "Browser URL"), color = MinimalSecondaryInk, style = MaterialTheme.typography.labelMedium)
        Text(url, color = MinimalAccent, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            if (running) {
                tr("在 Tesla 浏览器打开此地址", "Open this URL in the Tesla browser")
            } else {
                tr("默认端口 8080", "Default port 8080")
            },
            color = MinimalSecondaryInk,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun LanguageSettingCard() {
    val context = LocalContext.current
    LaunchedEffect(context) { AppLocale.load(context) }
    val selected by AppLocale.preference.collectAsState()

    GlassCard {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(tr("显示语言", "Display Language"), color = MinimalInk, fontWeight = FontWeight.SemiBold)
                Text(
                    tr("支持自动跟随系统（默认中文）或手动固定语言。", "Follow system (defaults to Chinese) or pick manually."),
                    color = MinimalSecondaryInk,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MinimalContainer)
                    .border(1.dp, MinimalCardBorder, RoundedCornerShape(14.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val options = listOf(
                    LanguagePreference.SYSTEM to tr("跟随系统", "Auto"),
                    LanguagePreference.ZH to "中文",
                    LanguagePreference.EN to "English",
                )
                options.forEach { (pref, label) ->
                    val active = selected == pref
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (active) MinimalCard else Color.Transparent)
                            .border(
                                width = if (active) 1.dp else 0.dp,
                                color = if (active) MinimalCardBorder else Color.Transparent,
                                shape = RoundedCornerShape(11.dp),
                            )
                            .clickable { AppLocale.setPreference(context, pref) }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            label,
                            color = if (active) MinimalAccent else MinimalSecondaryInk,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SponsorQrDialog(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val isEn = rememberIsEnglish()
    val repoUrl = "https://github.com/jixiexiaoge/Map2Tesla"
    val githubUrl = "https://github.com/jixiexiaoge"
    val feedbackEmail = "zhudongjer@gmail.com"

    fun openExternalLink(uriString: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriString)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            Toast.makeText(
                context,
                AppLocale.pick(isEn, "未找到可打开链接的应用", "No app found to open link"),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("自愿赞助支持开发", "Voluntary Sponsorship")) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    painter = painterResource(R.drawable.sponsor),
                    contentDescription = tr("赞助收款码", "Sponsorship QR code"),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.White)
                        .padding(12.dp)
                        .heightIn(max = 300.dp),
                )
                Text(
                    tr(
                        "感谢支持特投屏！本软件永久免费，赞助完全自愿，可截图扫码或用另一台设备自由扫码支持。",
                        "Thanks for supporting Map2Tesla! This app is free forever; sponsorship is completely voluntary.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MinimalContainer)
                        .border(1.dp, MinimalCardBorder, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SponsorLinkRow(
                        label = tr("开源项目地址", "Project Repository"),
                        displayText = "github.com/jixiexiaoge/Map2Tesla",
                        onClick = { openExternalLink(repoUrl) },
                    )
                    SponsorLinkRow(
                        label = tr("作者 GitHub 主页", "Author GitHub"),
                        displayText = "github.com/jixiexiaoge",
                        onClick = { openExternalLink(githubUrl) },
                    )
                    SponsorLinkRow(
                        label = tr("反馈与建议邮箱", "Feedback Email"),
                        displayText = feedbackEmail,
                        onClick = {
                            val mailIntent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$feedbackEmail")).apply {
                                putExtra(
                                    Intent.EXTRA_SUBJECT,
                                    AppLocale.pick(isEn, "特投屏 v${BuildConfig.VERSION_NAME} 反馈建议", "Map2Tesla v${BuildConfig.VERSION_NAME} Feedback"),
                                )
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(mailIntent) }.onFailure {
                                openExternalLink("mailto:$feedbackEmail")
                            }
                        },
                    )
                    Text(
                        tr("有任何想法或问题，欢迎随时发送邮件沟通。", "Have ideas or feedback? Feel free to email anytime."),
                        color = MinimalSecondaryInk,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(tr("关闭", "Close")) }
        },
    )
}

@Composable
private fun SponsorLinkRow(
    label: String,
    displayText: String,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(label, color = MinimalSecondaryInk, style = MaterialTheme.typography.labelSmall)
        Text(
            "$displayText ↗",
            color = MinimalAccent,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun PageLayout(title: String, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(MinimalAccent),
                )
                Text(
                    tr("特投屏 ${BuildConfig.VERSION_NAME}", "Map2Tesla ${BuildConfig.VERSION_NAME}"),
                    color = MinimalInk,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.weight(1f))
                Text(title, color = MinimalSecondaryInk, style = MaterialTheme.typography.labelLarge)
            }
            content()
        }
    }
}

@Composable
private fun HeroCard(eyebrow: String, title: String, body: String? = null) {
    val isLive = eyebrow == "LIVE" || eyebrow == "READY"
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.horizontalGradient(
                    if (isLive) listOf(Color(0xFFFFFFFF), Color(0xFFF2F8F7))
                    else listOf(Color(0xFFFFFFFF), Color(0xFFF3F6FC)),
                ),
            )
            .border(1.dp, MinimalCardBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                eyebrow,
                color = if (isLive) MinimalSuccess else MinimalAccent,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(title, color = MinimalInk, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            body?.let { Text(it, color = MinimalSecondaryInk, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun GlassCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MinimalCardBorder, RoundedCornerShape(14.dp)),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MinimalCard),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            Modifier.padding(horizontal = 13.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
            content = content,
        )
    }
}

@Composable
private fun StatusDot(ready: Boolean) {
    Box(
        modifier = Modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(if (ready) MinimalSuccess else MinimalWarning),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (ready) "✓" else "!", color = Color.White, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
private fun SelectionRow(label: String, current: String, options: List<Pair<String, () -> Unit>>) {
    var expanded by remember { mutableStateOf(false) }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = MinimalInk)
        TextButton(onClick = { expanded = true }) { Text(current) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (optionLabel, select) ->
                DropdownMenuItem(text = { Text(optionLabel) }, onClick = { select(); expanded = false })
            }
        }
    }
}

private fun startProjection(
    context: Context,
    mode: ConnectionMode,
    app: ProjectionAppChoice,
) {
    runCatching {
        ProjectionService.start(
            context = context,
            mode = mode,
            target = app.target ?: MapProjectionTarget.AMAP_AUTO,
            targetPackageName = app.packageName,
            targetDisplayName = app.displayName,
            targetActivityClassName = app.activityClassName,
        )
    }.onFailure { error ->
        ProjectionState.reset("启动失败：${error.rootMessage()}")
        Toast.makeText(context, "投屏启动失败：${error.rootMessage()}", Toast.LENGTH_LONG).show()
    }
}

private fun sendAmapShortcut(context: Context, destination: Int) {
    context.sendBroadcast(
        Intent("AUTONAVI_STANDARD_BROADCAST_RECV")
            .setPackage(MapProjectionTarget.AMAP_AUTO.packageName)
            .putExtra("KEY_TYPE", 10040)
            .putExtra("DEST", destination)
            .putExtra("IS_START_NAVI", 0),
    )
    Toast.makeText(context, if (destination == 0) "已发起回家导航" else "已发起公司导航", Toast.LENGTH_SHORT).show()
}

private fun isNetworkReady(context: Context): Boolean {
    val connectivityManager = context.getSystemService(ConnectivityManager::class.java) ?: return false
    val network = connectivityManager.activeNetwork ?: return false
    val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
}

private fun isPackageInstalled(context: Context, packageName: String): Boolean {
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0)
        }
    }.isSuccess
}

private fun rememberProjectionApps(context: Context, refreshTick: Int): List<ProjectionAppChoice> {
    return refreshTick.let {
        (0 until CUSTOM_PROJECTION_APP_SLOTS).map { slotIndex ->
            loadCustomProjectionApp(context, slotIndex) ?: ProjectionAppChoice(
                displayName = "自定义 ${slotIndex + 1}",
                packageName = "custom.placeholder.$slotIndex",
                installed = false,
                badge = "+",
                customSlotIndex = slotIndex,
            )
        }
    }
}

private fun rememberLaunchableProjectionApps(context: Context, refreshTick: Int): List<ProjectionAppChoice> {
    val packageManager = context.packageManager
    val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return refreshTick.let {
        packageManager.queryIntentActivities(launchIntent, 0)
            .asSequence()
            .map { it.activityInfo.applicationInfo }
            .filter { it.packageName != context.packageName }
            .distinctBy { it.packageName }
            .sortedBy { it.loadLabel(packageManager).toString() }
            .map { appInfo ->
                val label = appInfo.loadLabel(packageManager).toString()
                ProjectionAppChoice(
                    displayName = label.takeIf { it.isNotBlank() } ?: appInfo.packageName,
                    packageName = appInfo.packageName,
                    installed = true,
                    badge = label.take(1).ifBlank { "A" },
                    target = MapProjectionTarget.entries.firstOrNull { it.packageName == appInfo.packageName },
                )
            }
            .toList()
    }
}

private fun loadCustomProjectionApp(context: Context, slotIndex: Int): ProjectionAppChoice? {
    val prefs = context.getSharedPreferences(PREF_CUSTOM_PROJECTION_APPS, Context.MODE_PRIVATE)
    val packageName = prefs.getString(customAppPackageKey(slotIndex), null)?.takeIf { it.isNotBlank() }
        ?: return null
    val packageManager = context.packageManager
    if (!isPackageInstalled(context, packageName)) {
        return ProjectionAppChoice(
            displayName = prefs.getString(customAppLabelKey(slotIndex), null) ?: "自定义 ${slotIndex + 1}",
            packageName = packageName,
            installed = false,
            badge = "!",
            customSlotIndex = slotIndex,
            target = MapProjectionTarget.entries.firstOrNull { it.packageName == packageName },
        )
    }
    val label = runCatching {
        packageManager.getApplicationInfo(packageName, 0).loadLabel(packageManager).toString()
    }.getOrDefault(prefs.getString(customAppLabelKey(slotIndex), null) ?: packageName)
    return ProjectionAppChoice(
        displayName = label,
        packageName = packageName,
        installed = true,
        badge = label.take(1).ifBlank { "A" },
        customSlotIndex = slotIndex,
        target = MapProjectionTarget.entries.firstOrNull { it.packageName == packageName },
    )
}

private fun saveCustomProjectionApp(context: Context, slotIndex: Int, app: ProjectionAppChoice) {
    val prefs = context.getSharedPreferences(PREF_CUSTOM_PROJECTION_APPS, Context.MODE_PRIVATE)
    prefs.edit().apply {
        (0 until CUSTOM_PROJECTION_APP_SLOTS).forEach { index ->
            if (index != slotIndex && prefs.getString(customAppPackageKey(index), null) == app.packageName) {
                remove(customAppPackageKey(index))
                remove(customAppLabelKey(index))
            }
        }
        putString(customAppPackageKey(slotIndex), app.packageName)
        putString(customAppLabelKey(slotIndex), app.displayName)
        apply()
    }
}

private fun clearCustomProjectionApp(context: Context, slotIndex: Int) {
    context.getSharedPreferences(PREF_CUSTOM_PROJECTION_APPS, Context.MODE_PRIVATE)
        .edit()
        .remove(customAppPackageKey(slotIndex))
        .remove(customAppLabelKey(slotIndex))
        .apply()
}

private fun customAppPackageKey(slotIndex: Int): String = "slot_${slotIndex}_package"

private fun customAppLabelKey(slotIndex: Int): String = "slot_${slotIndex}_label"

private suspend fun awaitProjectionNetwork(context: Context, mode: ConnectionMode): Boolean {
    if (mode != ConnectionMode.TESLA || TeslaVirtualIpService.isReady()) return false
    try {
        TeslaVirtualIpService.start(context)
        withTimeout(10_000) {
            while (!TeslaVirtualIpService.isReady()) delay(100)
        }
        return true
    } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
        TeslaVirtualIpService.stop(context)
        throw IllegalStateException("Tesla 固定地址准备超时，请重试", error)
    } catch (error: Exception) {
        TeslaVirtualIpService.stop(context)
        throw error
    }
}

private fun Throwable.rootMessage(): String {
    var current: Throwable = this
    while (current.cause != null) current = current.cause!!
    return current.message ?: current.javaClass.simpleName
}

private const val CUSTOM_PROJECTION_APP_SLOTS = 6
private const val DEFAULT_PROJECTION_PORT = 8080
private const val PREF_CUSTOM_PROJECTION_APPS = "custom_projection_apps"

private fun defaultAccessUrl(mode: ConnectionMode, lanIpv4: String? = null): String =
    if (mode == ConnectionMode.TESLA) {
        "http://${TeslaVirtualIpService.CLIENT_ADDRESS}:$DEFAULT_PROJECTION_PORT"
    } else {
        "http://${lanIpv4 ?: "手机局域网IP"}:$DEFAULT_PROJECTION_PORT"
    }
