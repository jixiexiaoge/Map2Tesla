package com.jixiexiaoge.drivingassist.tripcenter

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import com.jixiexiaoge.drivingassist.ui.components.AppChip
import com.jixiexiaoge.drivingassist.ui.components.AppPanelHeader
import com.jixiexiaoge.drivingassist.ui.components.controlSize
import com.jixiexiaoge.drivingassist.ui.theme.AppColors
import com.jixiexiaoge.drivingassist.ui.theme.AppShapes
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jixiexiaoge.drivingassist.ui.utils.localized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 车端 HTTP 端口：与 [TripCenterClient] 拼 URL 时用的同一个值 */
private const val TRIP_CARROT_PORT = 7000

/** 分段列表每页条数：一趟 3 小时≈180 段，60 条一页兼顾首屏速度与翻页次数。 */
private const val SEGMENT_PAGE_SIZE = 60

/**
 * 事件页 → 分段页的「回放这一段」请求。
 * `seekMs` 是段内偏移（事件时刻前 5 秒），null = 从续播位置开始。
 */
private data class TripPlayRequest(val segment: TripSegment, val seekMs: Long?)

private val TripBg = AppColors.Bg
private val TripCardBg = AppColors.Surface1
private val TripTextMain = AppColors.TextPrimary
private val TripTextDim = AppColors.TextTertiary
private val TripAccent = AppColors.Accent
private val TripWarn = AppColors.Amber
private val TripDanger = AppColors.Red

/**
 * 连接状态机（2026-11-27）。
 *
 * 为什么把它做成显式状态而不是几个 boolean：连接页要同时表达
 * "谁在连"（自动发现的地址 / 用户手输的地址）、"连到哪一步"（连 / 连不上 / 连上了）、
 * 以及"连不上的原因"。用 `loading: Boolean + error: String?` 表达这四件事，
 * 必然出现"loading=true 同时 error 还在"这种自相矛盾的中间态。
 */
private sealed interface Conn {

    /** 正在探活；[manual] 区分是用户刚输入的地址还是自动发现的那个 */
    data class Connecting(val ip: String, val manual: Boolean) : Conn

    /** 连上了，[client] 交给列表/详情用 */
    data class Ready(val ip: String, val manual: Boolean, val client: TripCenterClient) : Conn

    /** 连不上（超时/拒绝/不可达），[reason] 已翻译成可行动的话 */
    data class Broken(val ip: String, val reason: String, val manual: Boolean) : Conn

    /** 连候选地址都没有：车机热点没连、也没手动填过 */
    data class NoAddress(val hint: String?) : Conn
}

/** 一次连接请求；[seq] 让"同一个地址再连一次"也能触发重跑。 */
private data class ConnectRequest(val ip: String, val manual: Boolean, val seq: Int)

/**
 * 行程中心（2026-11-27）：连接 → 列表 → 详情（分段视频 / 报告 / 事件）。
 *
 * ## 四个设计约束（对应报告的要求）
 *
 * 1. **不做缩略图**：列表只显示日期/时长/里程/段数 + "已下载"角标。
 *    缩略图要图片加载库或手写 Bitmap 缓存，而车端首次请求还要现生成（可能几秒），
 *    在"驾驶时瞥一眼"的场景里性价比很低 —— 列 P1，不在 P0 硬塞。
 * 2. **离线优先**：已下载的分段直接播本地文件，报告/事件有缓存就走缓存，
 *    没有就明确写"未缓存"（不能因为在线能看就假装离线可查）。
 * 3. **错误四分**：接口不存在（固件旧）与数据缺失（这一条没录上）必须分开说，
 *    否则用户会以为"我的车不支持这个功能"。
 * 4. **连接不是一次性动作**：进入页面先用已知地址探活；连不上不能只给"重试"
 *    （同一个死地址重试一百次也没用），必须给"手动输入 IP"这条路。见 [TripConnectScreen]。
 *
 * @param autoIpProvider 读取 App 侧已发现的车机 IP（每次重试都重新读：热点重连后地址会变）
 * @param clientFactory 用某个 IP 造客户端；测试/预览时可以替换
 */
@Composable
internal fun TripCenterPage(
    autoIpProvider: () -> String?,
    archive: TripArchiveStore,
    deviceId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    clientFactory: (String) -> TripCenterClient = { TripCenterClient("http://$it:$TRIP_CARROT_PORT") },
) {
    val context = LocalContext.current
    val store = remember(context) { TripConnectionStore(context) }

    /*
     * 首个请求只在首次组装时解析一次（remember 无 key）：autoIpProvider 读的是
     * NetworkManager 的实时值，每次重组都调一遍会让"车机广播 1Hz 更新"反复触发重连。
     */
    var request by remember { mutableStateOf(initialRequest(autoIpProvider, store)) }
    var seq by remember { mutableIntStateOf(0) }
    var conn by remember {
        mutableStateOf<Conn>(
            request?.let { Conn.Connecting(it.ip, it.manual) } ?: Conn.NoAddress(null),
        )
    }
    /** 列表页里点"改用车机 IP"时，强制显示连接页（此时 [conn] 可能已经是 Ready） */
    var forceConnect by remember { mutableStateOf(false) }
    var manualOpen by remember { mutableStateOf(false) }
    var manualText by remember { mutableStateOf(request?.ip.orEmpty()) }
    var manualError by remember { mutableStateOf<String?>(null) }
    var selectedRoute by remember { mutableStateOf<TripRoute?>(null) }
    /** 不看车机、只看本机已下载档案（下车断网后仍能回看） */
    var offlineMode by remember { mutableStateOf(false) }
    var offlineDevice by remember { mutableStateOf(deviceId) }
    val openOffline: () -> Unit = {
        offlineDevice = tripArchiveDevice((conn as? Conn.Ready)?.ip ?: request?.ip, deviceId)
        selectedRoute = null
        offlineMode = true
    }

    LaunchedEffect(request) {
        val req = request ?: return@LaunchedEffect
        conn = Conn.Connecting(req.ip, req.manual)
        manualError = null
        val client = clientFactory(req.ip)
        when (val probe = client.probe()) {
            is TripProbe.Unreachable -> {
                conn = Conn.Broken(req.ip, probe.reason, req.manual)
                // 手动连的失败：把原因贴在输入框下面，同时保留用户刚敲的地址可改
                if (req.manual) {
                    manualOpen = true
                    manualText = req.ip
                    manualError = probe.reason
                }
            }
            // Ok / Reachable / FirmwareTooOld 都算连上：后两种交给具体接口去报错
            else -> {
                if (req.manual) store.rememberManualIp(req.ip)
                manualOpen = false
                manualError = null
                forceConnect = false
                conn = Conn.Ready(req.ip, req.manual, client)
            }
        }
    }

    /** 重试：优先重连"刚刚失败的那个地址"，没有才回到自动发现 / 上次手输的地址 */
    val retry: () -> Unit = retry@{
        val broken = conn as? Conn.Broken
        val auto = autoIpProvider()?.takeIf { it.isNotBlank() }
        val target = broken?.ip ?: auto ?: store.lastManualIp()
        manualError = null
        if (target == null) {
            conn = Conn.NoAddress(localized("重新读取后仍然没有车机地址", "Still no device address"))
            manualOpen = true
            return@retry
        }
        seq += 1
        request = ConnectRequest(target, manual = broken?.manual ?: (auto == null), seq = seq)
    }

    /** 手动连接：先校验再连，输入不合法只提示不重置已连接状态 */
    val connectManual: () -> Unit = connect@{
        when (val parsed = parseTripIp(manualText)) {
            is TripIpParse.Valid -> {
                manualError = null
                manualText = parsed.ip
                seq += 1
                request = ConnectRequest(parsed.ip, manual = true, seq = seq)
            }
            TripIpParse.Blank -> manualError =
                localized("请先输入车机 IP，例如 10.0.0.222", "Enter the device IP first")
            is TripIpParse.Invalid -> manualError = tripIpProblemText(parsed.problem)
        }
    }

    if (offlineMode) {
        val current = selectedRoute
        if (current == null) {
            TripRouteList(
                client = null,
                archive = archive,
                deviceId = offlineDevice,
                connectionLabel = localized("离线档案", "Offline trips"),
                onOpen = { selectedRoute = it },
                onBack = { offlineMode = false },
                onSelectDevice = { offlineDevice = it },
                modifier = modifier,
            )
        } else {
            TripDetailPage(
                client = null,
                archive = archive,
                deviceId = offlineDevice,
                route = current,
                onBack = { selectedRoute = null },
                modifier = modifier,
            )
        }
        return
    }

    val ready = conn as? Conn.Ready
    if (ready != null && !forceConnect) {
        val current = selectedRoute
        val connectedDevice = tripArchiveDevice(ready.ip, deviceId)
        if (current == null) {
            TripRouteList(
                client = ready.client,
                archive = archive,
                deviceId = connectedDevice,
                connectionLabel = if (ready.manual) {
                    localized("手动 ${ready.ip}", "Manual ${ready.ip}")
                } else {
                    localized("已连接 ${ready.ip}", "Connected ${ready.ip}")
                },
                onOpen = { selectedRoute = it },
                onBack = onBack,
                onlineActions = OnlineActions(openOffline) {
                    manualText = ready.ip
                    manualError = null
                    manualOpen = true
                    forceConnect = true
                },
                modifier = modifier,
            )
        } else {
            TripDetailPage(
                client = ready.client,
                archive = archive,
                deviceId = connectedDevice,
                route = current,
                onBack = { selectedRoute = null },
                modifier = modifier,
            )
        }
        return
    }

    TripConnectScreen(
        state = conn,
        manualOpen = manualOpen,
        manualPanel = {
            ManualIpPanel(
                value = manualText,
                error = manualError,
                connecting = conn is Conn.Connecting,
                onValueChange = {
                    manualText = it
                    manualError = null
                },
                onSubmit = connectManual,
                onClose = { manualOpen = false },
            )
        },
        onOpenManual = {
            manualOpen = true
            if (manualText.isBlank()) {
                manualText = (conn as? Conn.Ready)?.ip ?: store.lastManualIp().orEmpty()
            }
        },
        onOpenOffline = openOffline,
        onRetry = retry,
        onBack = {
            // 已连上时按返回=回列表，没连上时才真的返回上一页
            if (conn is Conn.Ready) forceConnect = false else onBack()
        },
        modifier = modifier,
    )
}

/** 首次进入要连谁：自动发现的地址 → 上次手动成功的地址 → 没有。 */
private fun initialRequest(
    autoIpProvider: () -> String?,
    store: TripConnectionStore,
): ConnectRequest? {
    val auto = runCatching { autoIpProvider() }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    if (auto != null) return ConnectRequest(auto, manual = false, seq = 0)
    val manual = store.lastManualIp()
    if (manual != null) return ConnectRequest(manual, manual = true, seq = 0)
    return null
}

// ── 连接页 ───────────────────────────────────────────────────────────────

/**
 * 连接页：把"自动连接中 / 连不上 / 根本没地址 / 已连上（改地址）"四种情况
 * 收在同一个布局里，手动输入面板始终是同一个组件 —— 用户在四种状态下的操作路径一致。
 */
@Composable
private fun TripConnectScreen(
    state: Conn,
    manualOpen: Boolean,
    manualPanel: @Composable () -> Unit,
    onOpenManual: () -> Unit,
    onOpenOffline: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    val connecting = state is Conn.Connecting
    Column(modifier.fillMaxSize().background(TripBg).testTag("trip-connect-screen")) {
        TripHeader(
            title = localized("行程中心", "Trip center"),
            subtitle = localized("连接车机", "Connect device"),
            onBack = onBack,
        )
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            TripConnectionStatus(state, manualOpen)
            if (state is Conn.Broken || state is Conn.NoAddress) {
                Row(
                    Modifier.padding(top = 16.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val retry = if (state is Conn.Broken) localized("重试", "Retry") else localized("重新读取", "Re-read")
                    TripActionChip(retry, onRetry, primary = false)
                    if (!manualOpen) {
                        TripActionChip(
                            localized("手动输入 IP", "Enter IP"),
                            onOpenManual,
                            primary = true,
                            testTag = "trip-connect-manual",
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            if (manualOpen) {
                manualPanel()
            } else if (connecting) {
                // 自动连接中给一条"不想等"的出口，而不是让用户干看着转圈
                Text(
                    localized("手动指定地址 ›", "Enter address ›"),
                    color = TripTextDim,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable(onClick = onOpenManual).controlSize().padding(6.dp),
                )
            }

            Spacer(Modifier.height(20.dp))
            TripActionChip(localized("浏览本机离线档案", "Browse offline trips"), onOpenOffline, false, "trip-open-offline")
            Text(localized("不需要连接车机", "Works without the device"), color = TripTextDim, fontSize = 12.sp)
        }
    }
}

@Composable
private fun TripConnectionStatus(state: Conn, manualOpen: Boolean) {
    if (state is Conn.Connecting) {
        CircularProgressIndicator(Modifier.size(28.dp), color = TripAccent)
        Spacer(Modifier.height(12.dp))
    }
    val title = when (state) {
        is Conn.Connecting -> localized("正在连接 ${state.ip} …", "Connecting to ${state.ip} …")
        is Conn.Broken -> localized("连不上 ${state.ip}", "Cannot reach ${state.ip}")
        is Conn.NoAddress -> localized("没有拿到车机地址", "No device address")
        is Conn.Ready -> localized("已连接 ${state.ip}", "Connected to ${state.ip}")
    }
    val detail = connectionDetail(state, manualOpen)
    Text(
        title,
        color = when (state) {
            is Conn.Broken -> TripDanger
            is Conn.Ready -> AppColors.Green
            else -> TripTextMain
        },
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center,
    )
    if (detail != null) {
        Text(detail, Modifier.padding(top = 6.dp), color = TripTextDim, fontSize = 12.sp, textAlign = TextAlign.Center)
    }
}

private fun connectionDetail(state: Conn, manualOpen: Boolean): String? = when (state) {
    is Conn.Connecting -> if (state.manual) {
        localized("使用手动输入的地址", "Using manual address")
    } else {
        localized("使用 App 已发现的车机地址", "Using discovered address")
    }
    is Conn.Broken -> state.reason.takeUnless { manualOpen && state.manual }
    is Conn.NoAddress -> state.hint ?: localized(
        "手机还没连上车机热点，App 也没收到广播。\n可以手动填车机 IP 直接连。",
        "Phone is not on the device hotspot.\nYou can enter the device IP manually.",
    )
    is Conn.Ready -> localized(
        "换一个地址会重新连接；不改就直接返回列表。",
        "Entering another address reconnects instantly.",
    )
}

/** 连接页的胶囊按钮（全 App 同款配色，不引 Material Button 以免主题差异） */
@Composable
private fun TripActionChip(
    label: String,
    onClick: () -> Unit,
    primary: Boolean,
    testTag: String? = null,
) {
    Text(
        label,
        color = if (primary) AppColors.Bg else TripAccent,
        fontSize = 12.sp,
        fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .background(
                if (primary) TripAccent else AppColors.AccentFill,
                AppShapes.Sm,
            )
            .clickable(onClick = onClick)
            .controlSize()
            .padding(horizontal = 16.dp, vertical = 7.dp),
    )
}

/**
 * 手动输入面板。
 *
 * 三个细节：
 * 1. 输入框在连接中保持可见但禁用 —— 换成 loading 占位会让用户看不清"我到底填了什么"；
 * 2. 错误提示贴在输入框正下方，不弹 Toast：Toast 一闪而过，且会盖住键盘上方的空间；
 * 3. 端口写死在说明里。让用户填 `ip:port` 只会多一个填错的机会，解析时也统一丢弃端口。
 */
@Composable
private fun ManualIpPanel(
    value: String,
    error: String?,
    connecting: Boolean,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth()
            .background(TripCardBg, AppShapes.Sm)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                localized("手动输入车机 IP", "Device IP"),
                color = TripTextMain,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (!connecting) {
                Text(
                    localized("收起", "Hide"),
                    color = TripTextDim,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable(onClick = onClose).controlSize().padding(4.dp),
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                enabled = !connecting,
                isError = error != null,
                placeholder = { Text("10.0.0.222", fontSize = 12.sp, color = AppColors.TextTertiary) },
                textStyle = TextStyle(color = TripTextMain, fontSize = 13.sp),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(onGo = { if (!connecting) onSubmit() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = TripAccent,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.18f),
                    errorBorderColor = TripDanger,
                    cursorColor = TripAccent,
                ),
                shape = AppShapes.Sm,
                modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("trip-manual-input"),
            )
            TripActionChip(
                if (connecting) localized("连接中…", "Connecting…") else localized("连接", "Connect"),
                onClick = { if (!connecting) onSubmit() },
                primary = true,
                testTag = "trip-manual-connect",
            )
        }
        if (error != null) {
            Text(error, color = TripDanger, fontSize = 12.sp)
        }
        Text(
            localized(
                "只填 IP、端口固定 7000；连接成功后会记住这个地址",
                "IP only (port fixed at 7000); remembered after success",
            ),
            color = TripTextDim,
            fontSize = 12.sp,
        )
    }
}

// ── 列表 ─────────────────────────────────────────────────────────────────

private class OnlineActions(val openOffline: () -> Unit, val changeAddress: () -> Unit)

private data class RouteListData(
    val routes: List<TripRoute> = emptyList(),
    val downloaded: Map<String, Int> = emptyMap(),
    val devices: List<TripArchiveInfo> = emptyList(),
    val error: String? = null,
    val endpointMissing: Boolean = false,
)

private suspend fun loadRouteList(
    client: TripCenterClient?,
    archive: TripArchiveStore,
    deviceId: String,
): RouteListData = withContext(Dispatchers.IO) {
    if (client == null) {
        try {
            val devices = archive.archivedDevices()
            val selected = devices.selectArchive(deviceId)
            val routes = if (selected?.deviceId == deviceId) archive.archivedRouteSummaries(deviceId) else emptyList()
            RouteListData(routes = routes, devices = devices)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            RouteListData(error = localized("读取离线档案失败", "Could not read offline trips"))
        }
    } else {
        client.routes(offset = 0, limit = 30).fold(
            onSuccess = { list ->
                RouteListData(
                    routes = list,
                    downloaded = list.associate { it.routeId to archive.downloadedCount(deviceId, it.routeId) },
                )
            },
            onFailure = { failure ->
                RouteListData(
                    endpointMissing = failure is TripError.EndpointMissing,
                    error = failure.message ?: localized("读取失败", "Failed"),
                )
            },
        )
    }
}

@Composable
private fun TripRouteList(
    client: TripCenterClient?,
    archive: TripArchiveStore,
    deviceId: String,
    connectionLabel: String,
    onOpen: (TripRoute) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier,
    onlineActions: OnlineActions? = null,
    onSelectDevice: ((String) -> Unit)? = null,
) {
    var reload by remember { mutableIntStateOf(0) }
    var data by remember(deviceId, client, reload) { mutableStateOf<RouteListData?>(null) }
    var cleaning by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(reload, client, deviceId) {
        val loaded = loadRouteList(client, archive, deviceId)
        val selected = loaded.devices.selectArchive(deviceId)
        if (selected != null && selected.deviceId != deviceId) {
            onSelectDevice?.invoke(selected.deviceId)
        } else {
            data = loaded
        }
    }
    val current = data
    Column(modifier.fillMaxSize().background(TripBg).testTag("trip-center-page")) {
        RouteListHeader(connectionLabel, deviceId, current, onlineActions, cleaning, onBack) { reload++ }
        if (onSelectDevice != null && current != null) {
            OfflineArchiveActions(current.devices, deviceId, cleaning, onSelect = {
                notice = null
                onSelectDevice(it)
            }) { info, deleteArchive ->
                cleaning = true
                notice = null
                scope.launch {
                    notice = cleanArchive(archive, info, deleteArchive)
                    cleaning = false
                    reload++
                }
            }
        }
        notice?.let { TripNote(it) }
        if (current == null || cleaning) {
            TripLoading()
        } else {
            RouteListContent(current, onlineActions, onOpen) { reload++ }
        }
    }
}

private suspend fun cleanArchive(archive: TripArchiveStore, info: TripArchiveInfo, deleteArchive: Boolean): String {
    val result = withContext(Dispatchers.IO) {
        runCatching {
            if (deleteArchive) archive.deleteOfflineArchive(info)
            else archive.cleanTemporaryFiles(info.deviceId)
        }
    }
    return result.fold(
        onSuccess = {
            val size = formatBytes(it)
            localized("${info.deviceId}：已释放 $size", "${info.deviceId}: freed $size")
        },
        onFailure = {
            localized(
                "${info.deviceId}：清理未完成，请检查剩余文件后重试",
                "${info.deviceId}: cleanup incomplete; check files and retry",
            )
        },
    )
}

@Composable
private fun RouteListHeader(
    label: String,
    deviceId: String,
    data: RouteListData?,
    online: OnlineActions?,
    cleaning: Boolean,
    onBack: () -> Unit,
    onReload: () -> Unit,
) {
    val count = data?.routes.orEmpty().size
    TripHeader(
        title = if (online == null) label else localized("行程中心", "Trip center"),
        subtitle = when {
            online == null -> if (count == 0) "" else deviceId
            count == 0 -> label
            else -> localized("$label · $count 条", "$label · $count")
        },
        onBack = onBack,
        onReload = onReload,
        showReload = data != null && !cleaning,
    )
    if (online != null) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AppChip(
                localized("换地址", "Change IP"),
                active = false,
                onClick = online.changeAddress,
                modifier = Modifier.testTag("trip-change-address"),
            )
            AppChip(
                localized("离线档案", "Offline trips"),
                active = false,
                onClick = online.openOffline,
                modifier = Modifier.testTag("trip-open-offline"),
            )
        }
    }
}

@Composable
private fun RouteListContent(
    data: RouteListData,
    online: OnlineActions?,
    onOpen: (TripRoute) -> Unit,
    onRetry: () -> Unit,
) {
    when {
        data.endpointMissing -> TripEmpty(
            localized(
                "车机固件不支持行程记录接口。\n（/api/dashcam/* 不存在，不是没有行程）",
                "Dashcam API not available on this firmware",
            ),
        )
        data.error != null -> TripErrorBox(
            message = data.error,
            onRetry = onRetry,
            secondaryLabel = if (online != null) localized("改用车机 IP", "Change IP") else null,
            onSecondary = online?.changeAddress,
        )
        data.routes.isEmpty() && online == null -> TripEmpty(localized("本机暂无离线行程", "No offline trips"))
        data.routes.isEmpty() -> TripEmpty(localized("还没有行程记录。\n开一段路再回来看。", "No trips yet"))
        else -> LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(data.routes, key = { it.routeId }) { route ->
                TripRouteRow(
                    route = route,
                    downloaded = (if (online == null) route.segmentCount else data.downloaded[route.routeId]) ?: 0,
                    onClick = { onOpen(route) },
                )
            }
        }
    }
}

@Composable
private fun OfflineArchiveActions(
    devices: List<TripArchiveInfo>,
    deviceId: String,
    cleaning: Boolean,
    onSelect: (String) -> Unit,
    onClean: (TripArchiveInfo, Boolean) -> Unit,
) {
    val info = devices.firstOrNull { it.deviceId == deviceId } ?: return
    var confirm by remember(info) { mutableStateOf(false) }
    val summary = localized(
        "设备 $deviceId · ${info.routeCount} 条 · ${formatBytes(info.bytes)}",
        "Device $deviceId · ${info.routeCount} trips · ${formatBytes(info.bytes)}",
    )
    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (devices.size > 1) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                devices.forEach { device ->
                    AppChip(device.deviceId, device == info, { onSelect(device.deviceId) }, enabled = !cleaning)
                }
            }
        }
        Text(summary, color = TripTextMain, fontSize = 12.sp)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val size = formatBytes(info.temporaryBytes)
            AppChip(
                localized("清理临时文件 $size", "Clear temporary files $size"),
                active = false,
                onClick = { onClean(info, false) },
                enabled = !cleaning && info.temporaryCount > 0,
            )
            AppChip(
                localized("删除离线档案", "Delete offline trips"),
                active = true,
                accent = TripDanger,
                onClick = { confirm = true },
                enabled = !cleaning,
            )
        }
    }
    if (confirm) {
        ConfirmArchiveDeletion(summary, onDismiss = { confirm = false }) {
            confirm = false
            onClean(info, true)
        }
    }
}

@Composable
private fun ConfirmArchiveDeletion(summary: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(localized("确认删除离线档案？", "Delete offline trips?")) },
        text = {
            val warning = localized(
                "将永久删除该设备在本机的视频、报告、事件、轨迹和播放记录，不影响车机。此操作不可撤销。",
                "Permanently delete local videos, reports, events, tracks and playback history. " +
                    "This cannot be undone. The car is unaffected.",
            )
            Text("$summary\n$warning")
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(localized("取消", "Cancel")) }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(localized("确认删除", "Delete"), color = TripDanger) }
        },
    )
}

@Composable
private fun TripRouteRow(route: TripRoute, downloaded: Int, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(AppColors.Surface1, AppShapes.Sm)
            .clickable(onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                // 有起止时刻就显示区间（跨天会自动带上日期），否则退回单点/目录名
                TripCenterClient.formatSegmentWindow(route.startAtMs, route.endAtMs)
                    ?: route.startAtLabel
                    ?: route.startAtMs?.let { formatWallClock(it) }
                    ?: route.routeId,
                color = AppColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val parts = buildList {
                route.durationMs?.let { add(localized("时长 ${formatDuration(it)}", "Len ${formatDuration(it)}")) }
                route.distanceM?.let { add(formatDistance(it)) }
                route.segmentCount?.let { add(localized("$it 段", "$it seg")) }
            }
            Text(
                if (parts.isEmpty()) route.routeId else parts.joinToString(" · "),
                color = AppColors.TextTertiary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (downloaded > 0) {
            Text(
                localized("已下载 $downloaded", "Saved $downloaded"),
                color = AppColors.Green,
                fontSize = 12.sp,
                modifier = Modifier
                    .background(AppColors.Green.copy(alpha = 0.12f), AppShapes.Sm)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

// ── 详情 ─────────────────────────────────────────────────────────────────

private enum class TripTab(val zh: String, val en: String) {
    SEGMENTS("分段", "Segments"),
    REPORT("报告", "Report"),
    EVENTS("事件", "Events"),
}

@Composable
private fun TripDetailPage(
    client: TripCenterClient?,
    archive: TripArchiveStore,
    deviceId: String,
    route: TripRoute,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    var tab by remember { mutableStateOf(TripTab.SEGMENTS) }
    // 事件页点「回放」后放在这里：切 Tab 时 SegmentsTab 才会被组合，请求不能丢
    var playRequest by remember { mutableStateOf<TripPlayRequest?>(null) }
    /*
     * 是否正在放视频（2026-11-29）。
     *
     * 播放时把外层「行程标题 + 报告/事件 Tab」整块让出去：车机上这两行约 110dp，
     * 而 60 秒一段的回放画面本来就不大。收起（‹）后由 SegmentsTab 的 DisposableEffect
     * 复位，头部与 Tab 自然回来。
     */
    var isPlayingVideo by remember { mutableStateOf(false) }
    Column(modifier.fillMaxSize().background(AppColors.Bg).testTag("trip-detail-page")) {
        if (!isPlayingVideo) {
            TripHeader(
                title = route.startAtLabel ?: route.startAtMs?.let { formatWallClock(it) } ?: route.routeId,
                subtitle = route.routeId,
                onBack = onBack,
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TripTab.entries.forEach { candidate ->
                    val selected = candidate == tab
                    Text(
                        localized(candidate.zh, candidate.en),
                        color = if (selected) AppColors.Accent else AppColors.TextTertiary,
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier
                            .background(
                                if (selected) AppColors.AccentFill else AppColors.ChipIdle,
                                AppShapes.Md,
                            )
                            .clickable { tab = candidate }
                            .controlSize()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
        }
        when (tab) {
            TripTab.SEGMENTS -> SegmentsTab(
                client = client,
                archive = archive,
                deviceId = deviceId,
                route = route,
                playRequest = playRequest,
                onPlayConsumed = { playRequest = null },
                onPlayingChanged = { isPlayingVideo = it },
            )
            TripTab.REPORT -> ReportTab(client, archive, deviceId, route)
            TripTab.EVENTS -> EventsTab(
                client = client,
                archive = archive,
                deviceId = deviceId,
                route = route,
                onPlayEvent = { segment, seekMs ->
                    playRequest = TripPlayRequest(segment, seekMs)
                    tab = TripTab.SEGMENTS
                },
            )
        }
    }
}

// ── Tab1：分段 + 播放 ────────────────────────────────────────────────────

@Composable
private fun SegmentsTab(
    client: TripCenterClient?,
    archive: TripArchiveStore,
    deviceId: String,
    route: TripRoute,
    /** 事件页点「回放」时带过来的段 + 入点 */
    playRequest: TripPlayRequest? = null,
    onPlayConsumed: () -> Unit = {},
    /**
     * 播放态变化回调（2026-11-29）。
     *
     * 详情页据此隐藏外层标题与 Tab 栏，把高度让给画面。
     * 只上报"有没有在放"，不把 `playing` 的段对象往外抛 —— 外层不需要知道是哪一段。
     */
    onPlayingChanged: (Boolean) -> Unit = {},
) {
    var segments by remember { mutableStateOf<List<TripSegment>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf<TripSegment?>(null) }
    var playingSeek by remember { mutableStateOf<Long?>(null) }
    var downloading by remember { mutableStateOf<String?>(null) }
    var downloadJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var downloadProgress by remember { mutableLongStateOf(0L) }
    var notice by remember { mutableStateOf<String?>(null) }
    // 重试令牌：原来 onRetry = {} 是个空闭包，按钮点了什么都不会发生
    var reloadToken by remember { mutableIntStateOf(0) }
    var sortDesc by remember { mutableStateOf(false) }
    var downloadedOnly by remember { mutableStateOf(false) }
    var hasMore by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun sortKey() = if (sortDesc) "desc" else "asc"

    LaunchedEffect(client, route.routeId, reloadToken, sortDesc) {
        loading = true
        error = null
        hasMore = false
        if (client == null) {
            // 离线模式：本机已下载的分段（录制时间来自 manifest 里的分段清单）
            segments = withContext(Dispatchers.IO) { archive.downloadedSegments(deviceId, route.routeId) }
            if (segments.isEmpty()) {
                error = localized(
                    "未连接车机，本机也没有保存过这段行程的视频",
                    "Offline and nothing saved for this trip",
                )
            }
            loading = false
            return@LaunchedEffect
        }
        client.segments(route.routeId, offset = 0, limit = SEGMENT_PAGE_SIZE, sort = sortKey()).fold(
            onSuccess = { (list, more) ->
                segments = list
                hasMore = more
                // 记下分段清单：下车断网后仍能显示"第几段、什么时候录的"
                if (list.isNotEmpty()) {
                    archive.saveSegments(deviceId, route.routeId, list)
                    archive.touchRoute(deviceId, route.routeId, route.startAtLabel)
                }
            },
            onFailure = { failure ->
                // 连不上也要能看本机已下载的，而不是只给一屏错误
                val local = archive.downloadedSegments(deviceId, route.routeId)
                if (local.isNotEmpty()) {
                    segments = local
                    notice = localized("连不上车机，显示本机已保存的分段", "Offline: showing saved segments")
                } else {
                    error = failure.message
                }
            },
        )
        loading = false
    }

    /*
     * 播放态上报 + 离开复位。
     *
     * `LaunchedEffect(playing)` 覆盖"开始/切段/收起"三种变化；
     * `DisposableEffect` 管"整个 Tab 被移出组合"（比如用户从别处返回、页面销毁）——
     * 少了它，外层会永远停在"播放中"，头部再也回不来。
     */
    LaunchedEffect(playing) { onPlayingChanged(playing != null) }
    DisposableEffect(Unit) { onDispose { onPlayingChanged(false) } }

    // 事件页「▶ 回放」：定位到段 + 段内偏移
    LaunchedEffect(playRequest) {
        val request = playRequest ?: return@LaunchedEffect
        playing = request.segment
        playingSeek = request.seekMs
        onPlayConsumed()
    }

    // 已下载集合只算一次（videoFile 每次都 listFiles，逐行调用在 100 段时会很慢）
    var downloadedIds by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(segments, downloading, reloadToken) {
        downloadedIds = withContext(Dispatchers.IO) { archive.downloadedSegmentIds(deviceId, route.routeId) }
    }
    val visible = remember(segments, downloadedOnly, downloadedIds) {
        if (downloadedOnly) segments.filter { it.segmentId in downloadedIds } else segments
    }

    Column(Modifier.fillMaxSize()) {
        val current = playing
        if (current != null) {
            val index = segments.indexOfFirst { it.segmentId == current.segmentId }
            TripVideoPlayer(
                client = client,
                archive = archive,
                deviceId = deviceId,
                route = route,
                segment = current,
                hasPrev = index > 0,
                hasNext = index >= 0 && index < segments.lastIndex,
                initialSeekMs = playingSeek,
                onPrev = {
                    if (index > 0) {
                        playing = segments[index - 1]
                        playingSeek = null
                    }
                },
                onNext = {
                    if (index >= 0 && index < segments.lastIndex) {
                        playing = segments[index + 1]
                        playingSeek = null
                    }
                },
                onClose = {
                    playing = null
                    playingSeek = null
                },
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
            return@Column
        }
        notice?.let {
            Text(
                it,
                color = TripWarn,
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        // 工具条：倒序（刚停下车看最后一段）/ 仅已下载
        if (client != null || downloadedIds.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (client != null) {
                    SegFilterChip(
                        label = if (sortDesc) {
                            localized("倒序 ↓", "Newest ↓")
                        } else {
                            localized("正序 ↑", "Oldest ↑")
                        },
                        selected = sortDesc,
                        onClick = { sortDesc = !sortDesc },
                    )
                }
                if (downloadedIds.isNotEmpty()) {
                    SegFilterChip(
                        label = localized("仅已下载 ${downloadedIds.size}", "Saved ${downloadedIds.size}"),
                        selected = downloadedOnly,
                        onClick = { downloadedOnly = !downloadedOnly },
                    )
                }
            }
        }
        when {
            loading -> TripLoading()
            error != null -> TripErrorBox(error!!, onRetry = { reloadToken++ })
            visible.isEmpty() -> TripEmpty(
                if (downloadedOnly) {
                    localized("这条行程还没有下载任何分段", "Nothing downloaded yet")
                } else {
                    localized("这条行程没有分段", "No segments")
                },
            )
            else -> LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(visible, key = { it.segmentId }) { segment ->
                    val local = segment.segmentId in downloadedIds
                    Row(
                        Modifier.fillMaxWidth()
                            .background(AppColors.Surface1, AppShapes.Sm)
                            .clickable { playing = segment; playingSeek = null }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            /*
                             * 车端 `segmentTimes` 已经给了秒级 startEpoch/endEpoch，
                             * 之前只显示"第 N 段 + 哈希目录名"，等于把最有用的信息丢了。
                             * 现在主行 = 段号 · 精确录制区间（年月日 时:分:秒 ~ 时:分:秒）。
                             */
                            val segLabel = segment.index?.let {
                                localized("第 ${it + 1} 段", "Seg ${it + 1}")
                            } ?: segment.segmentId
                            val window = TripCenterClient.formatSegmentWindow(
                                segment.startAtMs,
                                segment.endAtMs,
                            )
                            Text(
                                if (window != null) "$segLabel · $window" else segLabel,
                                color = AppColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = buildList {
                                segment.durationMs?.let { add(formatDuration(it)) }
                                segment.sizeBytes?.let { add(formatBytes(it)) }
                                // 原始目录名降到第二行：排查问题时仍可见，但不占主视线
                                if (segment.index != null) add(segment.segmentId)
                                if (!segment.hasLog) add(localized("无日志", "no log"))
                                if (!segment.hasVideo) add(localized("无视频", "no video"))
                            }
                            Text(
                                meta.joinToString(" · "),
                                color = AppColors.TextTertiary,
                                fontSize = 12.sp,
                                maxLines = 1,
                            )
                        }
                        if (local) {
                            // 已下载：给"删除"而不是只显示一个绿字，便于释放空间
                            Text(
                                localized("删除", "Delete"),
                                color = AppColors.Red,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .background(AppColors.Red.copy(alpha = 0.12f), AppShapes.Sm)
                                    .clickable {
                                        scope.launch {
                                            val deleted = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    archive.deleteVideo(deviceId, route.routeId, segment.segmentId)
                                                }.getOrDefault(false)
                                            }
                                            notice = if (deleted) localized("已删除本地文件", "Deleted")
                                            else localized("本地文件删除失败", "Could not delete local file")
                                            reloadToken++
                                        }
                                    }
                                    .controlSize()
                                    .padding(horizontal = 9.dp, vertical = 3.dp),
                            )
                        } else if (downloading == segment.segmentId) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    formatBytes(downloadProgress),
                                    color = AppColors.Accent,
                                    fontSize = 12.sp,
                                )
                                Text(
                                    localized("取消", "Cancel"),
                                    color = AppColors.Red,
                                    fontSize = 12.sp,
                                    modifier = Modifier
                                        .background(AppColors.Red.copy(alpha = 0.12f), AppShapes.Sm)
                                        .clickable {
                                            downloadJob?.cancel()
                                        }
                                        .controlSize()
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        } else {
                            Text(
                                localized("下载", "Save"),
                                color = AppColors.Accent,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .background(AppColors.AccentFill, AppShapes.Sm)
                                    .clickable(enabled = downloading == null) {
                                        if (client == null) {
                                            notice = localized("未连接车机，无法下载", "Not connected")
                                            return@clickable
                                        }
                                        downloading = segment.segmentId
                                        downloadProgress = 0L
                                        downloadJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                            val result = try {
                                                TripDownloader.download(
                                                    client = client,
                                                    archive = archive,
                                                    deviceId = deviceId,
                                                    routeId = route.routeId,
                                                    archiveLabel = route.startAtLabel,
                                                    segmentId = segment.segmentId,
                                                    onProgress = { downloadProgress = it },
                                                )
                                            } finally {
                                                downloading = null
                                                downloadJob = null
                                            }
                                            notice = if (result.isSuccess) {
                                                localized("已保存到本地", "Saved")
                                            } else {
                                                localized(
                                                    "保存失败：${result.exceptionOrNull()?.message}",
                                                    "Save failed",
                                                )
                                            }
                                        }
                                    }
                                    .controlSize()
                                    .padding(horizontal = 10.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
                if (hasMore && client != null && !downloadedOnly) {
                    item {
                        Text(
                            if (loadingMore) {
                                localized("加载中…", "Loading…")
                            } else {
                                localized("加载更多分段…", "Load more")
                            },
                            color = AppColors.Accent,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !loadingMore) {
                                    loadingMore = true
                                    scope.launch {
                                        client.segments(
                                            route.routeId,
                                            offset = segments.size,
                                            limit = SEGMENT_PAGE_SIZE,
                                            sort = sortKey(),
                                        ).fold(
                                            onSuccess = { (list, more) ->
                                                segments = segments + list
                                                hasMore = more
                                                if (list.isNotEmpty()) {
                                                    archive.saveSegments(
                                                        deviceId, route.routeId, segments,
                                                    )
                                                }
                                            },
                                            onFailure = {
                                                notice = localized(
                                                    "加载更多失败：${it.message}",
                                                    "Load more failed",
                                                )
                                            },
                                        )
                                        loadingMore = false
                                    }
                                }
                                .controlSize()
                                .padding(vertical = 10.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 报告页的顶部主指标卡。 */
@Composable
private fun ReportHeroCard(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
    /** 有占比时在卡内画一条细进度条；null = 纯数字卡 */
    ratio: Double? = null,
    note: String? = null,
) {
    /*
     * 2026-11-29：KPI 卡化。
     *
     * 原来这四组核心指标分两种长相：里程/时长是"大数字卡"，辅助占比却是"标签 + 数值 + 进度条"，
     * 一行里两种排版，扫视时抓不住重点。现在统一成同一种卡：**标签 11sp → 数字 26sp 等宽 →
     * （可选）进度条 → （可选）脚注**，2×2 排开就是一屏能读完的复盘摘要。
     *
     * 数字用 `tnum`：里程从 12.3 跳到 12.4 km 时，比例字体整行宽度会变，卡片看起来在抖。
     */
    Column(
        modifier
            .background(AppColors.Surface1, AppShapes.Sm)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(label, color = AppColors.TextTertiary, fontSize = 12.sp)
        Text(
            value,
            color = accent,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
            modifier = Modifier.padding(top = 2.dp),
        )
        if (ratio != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .height(6.dp)
                    .background(Color(0x22FFFFFF), RoundedCornerShape(3.dp)),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(ratio.toFloat().coerceIn(0f, 1f))
                        .height(6.dp)
                        .background(accent, RoundedCornerShape(3.dp)),
                )
            }
        }
        if (!note.isNullOrBlank()) {
            Text(
                note,
                color = AppColors.TextTertiary.copy(alpha = 0.7f),
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/*
 * 2026-11-29：`RatioTrack` 已删除。
 *
 * KPI 卡（`ReportHeroCard`）现在自带进度条与脚注，两种长相合并成一种；
 * 留着它只会成为"下一个人顺手用回旧样式"的入口。
 */
/** 事件类别 → 左侧色条颜色（刹车珊瑚红 / 加速琥珀 / 控制电光蓝 / 其它中性）。 */
private fun eventAccent(category: String?): Color = when (category?.lowercase()) {
    "brake" -> AppColors.Red
    "accel" -> AppColors.Amber
    "control" -> AppColors.Accent
    else -> AppColors.TextTertiary.copy(alpha = 0.55f)
}

/** 分段工具条上的过滤胶囊。 */
@Composable
private fun SegFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = if (selected) AppColors.Accent else AppColors.TextTertiary,
        fontSize = 12.sp,
        modifier = Modifier
            .background(
                if (selected) AppColors.AccentFill else AppColors.ChipIdle,
                AppShapes.Sm,
            )
            .clickable(onClick = onClick)
            .controlSize()
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

// ── Tab2：报告 ───────────────────────────────────────────────────────────

@Composable
private fun ReportTab(
    client: TripCenterClient?,
    archive: TripArchiveStore,
    deviceId: String,
    route: TripRoute,
) {
    var report by remember { mutableStateOf<TripReport?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var fromCache by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }

    LaunchedEffect(client, route.routeId, reload) {
        loading = true
        error = null
        fromCache = false
        // 离线优先：有缓存先展示缓存，再尝试刷新（刷新失败不覆盖缓存）
        val cached = archive.cachedReport(deviceId, route.routeId)
        if (cached != null) {
            report = runCatching {
                ReportAdapter.parseReport(cached, route.routeId, "cache")
            }.getOrNull()
            fromCache = report != null
        }
        if (client == null) {
            loading = false
            if (report == null) error = localized("未连接车机，且本机没有缓存", "No connection, no cache")
            return@LaunchedEffect
        }
        // reload > 0 = 用户点了「重新读取」，必须绕过进程内缓存
        client.report(route.routeId, force = reload > 0).fold(
            onSuccess = { (parsed, raw, _) ->
                report = parsed
                fromCache = false
                // 存**这次响应原文**（不是旧缓存），离线时才能按同一口径重放
                if (!parsed.partial || cached == null) archive.cacheReport(deviceId, route.routeId, raw)
            },
            onFailure = { if (report == null) error = it.message },
        )
        loading = false
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        TripNote(
            localized(
                "按可读取日志统计 · source=${report?.source ?: "?"}" +
                    if (fromCache) " · 离线缓存" else "",
                "From readable logs · ${report?.source ?: "?"}",
            ),
        )
        when {
            loading && report == null -> TripLoading()
            report == null -> TripErrorBox(error ?: localized("暂无报告", "No report"), onRetry = { reload++ })
            else -> {
                val data = report!!
                if (!data.hasData) {
                    /*
                     * 车端 `hasData:false` 时仍返回 ok:true 且数值全 0（report.py:293）。
                     * 直接渲染就是一屏"0 m / 占比 0%"，比不显示更误导 —— 用户会以为
                     * 这条行程真的没动过。这里明确说明原因，且**不展示那些 0**。
                     */
                    TripNote(
                        localized(
                            "该行程缺少可解析的 rlog/qlog 日志，无法生成统计报告",
                            "No readable rlog/qlog for this route",
                        ),
                    )
                } else {
                    // 1. 双主卡：里程与时长是复盘时第一眼要看的两件事
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ReportHeroCard(
                            label = localized("总里程", "Distance"),
                            value = data.distanceM?.let { formatDistance(it) } ?: "--",
                            accent = TripAccent,
                            modifier = Modifier.weight(1f),
                        )
                        ReportHeroCard(
                            label = localized("总时长", "Duration"),
                            value = data.durationMs?.let { formatDuration(it) } ?: "--",
                            accent = AppColors.Green,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    /*
                     * 2. 双轨：**时间占比**与**里程**各一条，绝不合成一个"系统控制占比"，
                     *    两者口径不同（时间 vs 按 enabled 累计的里程），合成就是把不可比的量相加。
                     */
                    val distanceRatio = if (data.assistDistanceM != null && data.distanceM != null &&
                        data.distanceM > 0
                    ) {
                        (data.assistDistanceM / data.distanceM).coerceIn(0.0, 1.0)
                    } else {
                        null
                    }
                    // 2×2 的第二行：辅助驾驶时间占比 / 辅助驾驶里程，与上一行同一套卡片
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ReportHeroCard(
                            label = localized("辅助驾驶时间占比", "Assist time"),
                            value = data.assistTimeRatio?.let { "${(it * 100).toInt()}%" } ?: "--",
                            accent = TripAccent,
                            ratio = data.assistTimeRatio,
                            modifier = Modifier.weight(1f),
                        )
                        ReportHeroCard(
                            label = localized("辅助驾驶里程", "Assist distance"),
                            value = data.assistDistanceM?.let { formatDistance(it) } ?: "--",
                            accent = AppColors.Green,
                            ratio = distanceRatio,
                            note = data.distanceM?.let {
                                localized("总里程 ${formatDistance(it)}", "of ${formatDistance(it)}")
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .background(AppColors.Surface1, AppShapes.Sm)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        TripField(
                            localized("人工电门接管", "Manual gas"),
                            data.manualGasSec?.let { formatClock(it) } ?: data.manualGasText,
                        )
                    }
                    if (data.partial) {
                        TripNote(localized("部分日志缺失，以上为可读部分", "Some logs missing"))
                    }
                    // 3. 补充统计收到独立分组卡，别把核心指标冲淡
                    if (data.extras.isNotEmpty()) {
                        Text(
                            localized("补充统计", "More stats"),
                            color = AppColors.TextTertiary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        )
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .background(AppColors.Surface2, AppShapes.Sm)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            data.extras.forEach { (key, value) ->
                                TripField(key, value)
                            }
                        }
                    }
                }
                Text(
                    localized("重新读取", "Reload"),
                    color = AppColors.Accent,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .padding(top = 12.dp)
                        .background(AppColors.AccentFill, AppShapes.Sm)
                        .clickable { reload++ }
                        .controlSize()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }
        }
    }
}

// ── Tab3：事件 ───────────────────────────────────────────────────────────

@Composable
private fun EventsTab(
    client: TripCenterClient?,
    archive: TripArchiveStore,
    deviceId: String,
    route: TripRoute,
    /** 点「回放」：切到分段页并从事件前 5 秒开始 */
    onPlayEvent: (TripSegment, Long?) -> Unit = { _, _ -> },
) {
    var events by remember { mutableStateOf<List<TripEvent>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var category by remember { mutableStateOf<String?>(null) }
    var fromCache by remember { mutableStateOf(false) }
    var reloadToken by remember { mutableIntStateOf(0) }
    var locateSegments by remember { mutableStateOf<List<TripSegment>>(emptyList()) }
    var scan by remember { mutableStateOf<EventScan?>(null) }
    var nextOffset by remember { mutableIntStateOf(0) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var partialReport by remember { mutableStateOf(false) }

    LaunchedEffect(client, deviceId, route.routeId, reloadToken) {
        events = emptyList()
        locateSegments = emptyList()
        category = null
        scan = null
        nextOffset = 0
        pageError = null
        partialReport = false
        loading = true
        error = null
        fromCache = false
        // 1. 离线优先：先把上次读到的事件摆出来（原来只写不读，缓存等于白存）
        val cachedRaw = withContext(Dispatchers.IO) {
            archive.cachedEvents(deviceId, route.routeId)
        }
        if (cachedRaw != null) {
            val cached = runCatching { TripCenterClient.parseEvents(cachedRaw) }.getOrDefault(emptyList())
            if (cached.isNotEmpty()) {
                events = cached
                fromCache = true
            }
        }
        if (client == null) {
            loading = false
            if (events.isEmpty()) {
                error = localized("未连接车机，且本机没有缓存事件", "No connection, no cached events")
            }
            return@LaunchedEffect
        }

        /*
         * 2. 主路径：报告里的聚合事件。
         *
         * 新车端已经把急加速/猛踩电门/急减速/重刹 + 退出辅助（带 clock 与 peak/cause）
         * 算在 `/api/dashcam/report` 里了，而 `/replay/{segment}` 已被服务端下线（404）。
         * 所以先拿报告，拿不到再退回旧固件的分段 + replay。
         */
        // reloadToken > 0 = 用户点了重试：同样绕过缓存
        val reportResult = client.report(route.routeId, force = reloadToken > 0)
        val reportTriple = reportResult.getOrNull()
        val reportEvents = reportTriple?.first?.events.orEmpty()
        partialReport = reportTriple?.first?.partial == true
        if (reportEvents.isNotEmpty()) {
            events = reportEvents
            fromCache = false
            reportTriple?.let { (_, raw, _) ->
                if (!partialReport) {
                    archive.cacheReport(deviceId, route.routeId, raw)
                    archive.cacheEvents(deviceId, route.routeId, serializeEvents(reportEvents))
                }
            }
            loading = false
            return@LaunchedEffect
        }
        if (reportResult.isSuccess) {
            // 报告成功但确实没有事件：这是"真的没发生"，不能拿空列表覆盖已有缓存
            loading = false
            if (events.isEmpty()) error = null
            return@LaunchedEffect
        }

        scan = EventScan()
    }

    // 每次只扫一页，继续加载不重新请求报告或前面的分段。
    LaunchedEffect(scan != null, nextOffset, reloadToken, client, deviceId, route.routeId) {
        val previous = scan ?: return@LaunchedEffect
        if (client == null || !previous.hasMore || previous.segments.size != nextOffset) return@LaunchedEffect
        loading = true
        pageError = null
        val result = client.segments(route.routeId, offset = nextOffset, limit = EVENT_PAGE_SIZE)
        val updated = result.getOrNull()?.let { (page, more) ->
            previous.append(page, more, client::replay)
        }
        if (updated == null || updated.segments.isEmpty()) {
            pageError = result.exceptionOrNull()?.message ?: "未取得有效的新分段"
        } else {
            scan = updated
            val complete = updated.complete(route.segmentCount)
            if (updated.events.isNotEmpty()) {
                events = updated.events
                fromCache = false
                if (complete) withContext(Dispatchers.IO) {
                    archive.cacheEvents(deviceId, route.routeId, serializeEvents(updated.events))
                    archive.saveSegments(deviceId, route.routeId, updated.segments)
                }
            } else if (complete) {
                events = emptyList()
                fromCache = false
            }
            if (!updated.hasMore && !complete && updated.failures == 0) {
                pageError = "分段数量不足，未查完整趟行程"
            }
        }
        loading = false
    }

    /*
     * 「事件 → 回放」需要每段的起止时刻。优先问车端（最新），问不到用上次存下的清单。
     * 单独一个 effect：主流程失败（离线/报告不可用）时也要尽量给定位能力。
     */
    LaunchedEffect(client, deviceId, route.routeId, events, scan, fromCache) {
        if (events.isEmpty()) return@LaunchedEffect
        val scanned = scan
        if (scanned != null && !fromCache) {
            locateSegments = scanned.segments
            return@LaunchedEffect
        }
        val fetched = client?.takeUnless { fromCache }?.segments(route.routeId, offset = 0, limit = 200)
            ?.getOrNull()?.first.orEmpty()
        locateSegments = if (fetched.isNotEmpty()) {
            archive.saveSegments(deviceId, route.routeId, fetched)
            fetched
        } else {
            archive.readSegments(deviceId, route.routeId)
        }
    }

    val categories = remember(events) { events.mapNotNull { it.category }.distinct().sorted() }
    Column(Modifier.fillMaxSize()) {
        if (fromCache) {
            TripNote(localized("离线缓存 · 刷新可能失败时的最后一份", "Offline cache"))
        }
        if (partialReport) TripNote(localized("报告日志不完整，仅显示可读部分", "Partial report"))
        scan?.let { progress ->
            val total = route.segmentCount?.let { "/$it" }.orEmpty()
            TripNote("报告不可用 · 已查 ${progress.segments.size}$total 段 · 失败 ${progress.failures} 段")
            pageError?.let { TripNote(it) }
            if (!loading) Row(Modifier.fillMaxWidth()) {
                if (progress.hasMore && pageError == null) {
                    Text(localized("继续加载", "Load more"), color = AppColors.Accent,
                        modifier = Modifier.clickable { nextOffset = progress.segments.size }.padding(12.dp))
                }
                if (progress.failures > 0 || pageError != null) {
                    Text(localized("重新读取", "Retry"), color = AppColors.Accent,
                        modifier = Modifier.clickable { reloadToken++ }.padding(12.dp))
                }
            }
        }
        if (categories.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                (listOf<String?>(null) + categories).forEach { candidate ->
                    val selected = candidate == category
                    Text(
                        candidate ?: localized("全部", "All"),
                        color = if (selected) AppColors.Accent else AppColors.TextTertiary,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .background(
                                if (selected) AppColors.AccentFill else AppColors.ChipIdle,
                                AppShapes.Sm,
                            )
                            .clickable { category = candidate }
                            .controlSize()
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }
        val filtered = events.filter { category == null || it.category == category }
        when {
            loading -> TripLoading()
            error != null -> TripErrorBox(error!!, onRetry = { reloadToken++ })
            filtered.isEmpty() -> TripEmpty(
                if (fromCache) localized("缓存里没有事件", "No cached events")
                else if (scan?.complete(route.segmentCount) == false || partialReport)
                    localized("仅部分数据可用，暂未找到匹配事件", "Incomplete data; no matching events yet")
                else localized("没有事件", "No events"),
            )
            else -> LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(filtered) { event ->
                    // 类别色条：刹车→珊瑚红 / 加速→琥珀 / 控制→电光蓝，一眼分清轻重
                    val accent = eventAccent(event.category)
                    val located = remember(event, locateSegments) {
                        TripCenterClient.locateEventInSegments(event.atText, locateSegments)
                    }
                    Row(
                        Modifier.fillMaxWidth()
                            .background(AppColors.Surface1, AppShapes.Sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .width(3.dp)
                                .height(44.dp)
                                .background(accent, RoundedCornerShape(2.dp)),
                        )
                        Column(
                            Modifier
                                .weight(1f)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text(
                                listOfNotNull(event.atText, event.title).joinToString(" · ")
                                    .ifBlank { event.type ?: "—" },
                                color = AppColors.TextPrimary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            event.detail?.let {
                                Text(
                                    it,
                                    color = AppColors.TextTertiary,
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (located != null) {
                            Text(
                                localized("▶ 回放", "▶ Play"),
                                color = AppColors.Accent,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .background(AppColors.AccentFill, AppShapes.Sm)
                                    .clickable { onPlayEvent(located.first, located.second) }
                                    .controlSize()
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                            )
                        }
                        Box(Modifier.width(8.dp))
                    }
                }
            }
        }
    }
}

// ── 共用小组件 ───────────────────────────────────────────────────────────

@Composable
private fun TripHeader(
    title: String,
    subtitle: String,
    onBack: () -> Unit,
    onReload: (() -> Unit)? = null,
    showReload: Boolean = false,
) {
    /*
     * 2026-11-29：改用共享的 AppPanelHeader。
     *
     * 原来这里是手写的一行（`‹ 返回` 13sp + 标题 15sp + 副标题 11sp + 两个文字按钮），
     * 与 OpsPanel / 投屏页 / 标定页各写一套 —— 打开不同面板时"返回"的位置和字号都在变。
     * 现在四页同一份实现：左侧 `‹ 返回投屏`、中间标题+副标题、右侧操作区。
     */
    AppPanelHeader(
        title = title,
        subtitle = subtitle.ifBlank { null },
        onBack = onBack,
        backLabel = localized("‹ 返回", "‹ Back"),
        trailing = {
            if (showReload && onReload != null) {
                AppChip(label = localized("刷新", "Reload"), active = true, onClick = onReload)
            }
        },
    )
}

@Composable
private fun TripField(label: String, value: String?) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, color = AppColors.TextTertiary, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(
            // null 显示 "--" 而不是 0：0 会被读成"确实是 0"
            value ?: "--",
            color = AppColors.TextPrimary,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TripNote(text: String) {
    Text(
        text,
        color = AppColors.Amber,
        fontSize = 12.sp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .background(AppColors.Amber.copy(alpha = 0.12f), AppShapes.Sm)
            .padding(horizontal = 8.dp, vertical = 5.dp),
    )
}

@Composable
private fun TripLoading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(26.dp), color = AppColors.Accent)
    }
}

@Composable
private fun TripEmpty(text: String) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(text, color = AppColors.TextTertiary, fontSize = 12.sp)
    }
}

@Composable
private fun TripErrorBox(
    message: String,
    onRetry: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(message, color = TripDanger, fontSize = 12.sp, textAlign = TextAlign.Center)
            Row(
                Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    localized("重试", "Retry"),
                    color = TripAccent,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .background(AppColors.AccentFill, AppShapes.Sm)
                        .clickable(onClick = onRetry)
                        .controlSize()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                )
                if (secondaryLabel != null && onSecondary != null) {
                    Text(
                        secondaryLabel,
                        color = TripTextDim,
                        fontSize = 12.sp,
                        modifier = Modifier
                            .background(AppColors.ChipIdle, AppShapes.Sm)
                            .clickable(onClick = onSecondary)
                            .controlSize()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

/**
 * 事件列表 → `{"events":[{...}]}`，与 [TripCenterClient.parseEvents] 的输入形状一致。
 *
 * 不用 Gson 直接序列化 data class：那样会带上 Kotlin 的字段名，
 * 而 parseEvents 认的是车端那套键名（`sourceTitle`/`at`/`category`）。
 * 这里手写就是为了让"写出去"和"读回来"走同一套键。
 */
private fun serializeEvents(events: List<TripEvent>): String {
    val array = com.google.gson.JsonArray()
    events.forEach { event ->
        val item = com.google.gson.JsonObject()
        event.category?.let { item.addProperty("category", it) }
        event.type?.let { item.addProperty("type", it) }
        event.atText?.let { item.addProperty("at", it) }
        event.title?.let { item.addProperty("sourceTitle", it) }
        event.detail?.let { item.addProperty("sourceDetail", it) }
        array.add(item)
    }
    return com.google.gson.JsonObject().apply { add("events", array) }.toString()
}

// ── 格式化（只在这里做单位换算，UI 不做二次计算） ─────────────────────

internal fun formatDuration(ms: Long): String {
    val totalSec = ms / 1000
    val m = totalSec / 60
    val s = totalSec % 60
    return if (m >= 60) "${m / 60}h${m % 60}m" else "${m}m${s}s"
}

internal fun formatClock(sec: Long): String {
    val m = sec / 60
    val s = sec % 60
    return if (m >= 60) "${m / 60}:${(m % 60).toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
    else "$m:${s.toString().padStart(2, '0')}"
}

private fun formatDistance(meters: Double): String =
    // Locale.US：默认区域（如阿拉伯语）会把数字格式化成非 ASCII 字形，距离读数会变成乱码
    if (meters >= 1000) String.format(java.util.Locale.US, "%.1f km", meters / 1000)
    else "${meters.toInt()} m"

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 ->
        String.format(java.util.Locale.US, "%.1f GB", bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 ->
        String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024)
    bytes >= 1024 -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private val SHORT_CLOCK_FMT: java.time.format.DateTimeFormatter =
    java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm", java.util.Locale.US)

/** 列表用的短时间（月-日 时:分）。线程安全：DateTimeFormatter 不可变。 */
private fun formatWallClock(ms: Long): String =
    java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).format(SHORT_CLOCK_FMT)
