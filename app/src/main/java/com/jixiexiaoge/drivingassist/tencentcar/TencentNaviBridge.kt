package com.jixiexiaoge.drivingassist.tencentcar

import android.content.Context
import android.util.Log
import com.jixiexiaoge.drivingassist.CarrotManFields
import com.jixiexiaoge.drivingassist.navigation.AmapRouteSource
import com.jixiexiaoge.drivingassist.navigation.NaviPositionSample
import com.jixiexiaoge.drivingassist.navigation.LaneArbitration
import com.jixiexiaoge.drivingassist.navigation.NaviSourceTracker
import com.jixiexiaoge.drivingassist.tencentcar.logcat.EngineLogProbe
import com.jixiexiaoge.drivingassist.navigation.NaviStreamManager
import com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlLaneEvent
import com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlPollInput
import com.jixiexiaoge.drivingassist.tencentcar.aidl.LaneEventKind
import com.jixiexiaoge.drivingassist.tencentcar.aidl.SpeedLimitZone
import com.jixiexiaoge.drivingassist.tencentcar.aidl.YawObservation
import com.jixiexiaoge.drivingassist.tencentcar.aidl.TencentAidlClient
import com.jixiexiaoge.drivingassist.tencentcar.aidl.TencentAidlHub

/**
 * 腾讯导航业务桥：客户端归业务所有，8899 网页只是观察者。
 *
 * ## 时钟口径（这一版重点修的东西）
 * - **有效期/冷却一律用单调时钟**（`monoMs`）：系统校时不能把旧数据续命；
 * - 只有协议里要写时间戳的地方（7706/7714 的 wall clock 字段）才用 epoch；
 * - 定位的**上游**时间（`locationSourceTimeMs`）是 epoch，只能和墙钟比，不能和单调时钟相减。
 *
 * ## 三把边界
 * 1. **连接代次**：`ensureStarted` 自增，旧连接的回调直接丢；
 * 2. **路线代次**：只有「已知非导航 → 导航」才自增，并记下 `routeBoundaryMonoMs`；
 * 3. **路线边界**：早于边界的引导/车道串一律不进新路线（防"结束后立刻再导航"沿用旧缓存）。
 */
internal object TencentNaviBridge {

    private const val TAG = "TencentNaviBridge"

    /** 引导有效期（单调时钟）。49 每 5 秒拉一次，给 5 秒窗口。 */
    private const val GUIDE_TTL_MS = 5_000L

    /**
     * 广播方向码参与"广播为主"的有效期。
     *
     * 比 [GUIDE_TTL_MS] 严：转向码在路口前后变化最快，5 秒前的 2/3 已经不能代表当前动作；
     * 2002 实测约 1Hz，3 秒容得下丢两帧，再久就交给 AIDL。
     */
    private const val TURN_BROADCAST_TTL_MS = 3_000L

    /** 读取有效期（单调时钟）：证明"我们还在读" */
    private const val LOCATION_TTL_MS = 3_000L

    /**
     * 测量上限（单调时钟）：只在"长期不前进"时兜底。
     *
     * 实测（2026-11-22 12:xx，GPS 静止）：`48.time` 连续 **40+ 秒不变**，而读取仍是 1 Hz。
     * 所以这个值不能设小 —— 设 10 秒等于"停车就把定位判死"。现在：
     * - 缺时间 / 时间倒退 → 直接不可用（测量时钟已清零）；
     * - 时间没前进但读数新鲜 → **可用**，只在诊断里标 measuredAge；
     * - 超过 120 秒仍无新测量 → 视为冻结，拒绝。
     */
    private const val LOCATION_MEASURED_TTL_MS = 120_000L

    /**
     * 车道串有效期。
     *
     * 它是**事件驱动**的：实测一次路口往往只推一帧 LineInfoModel，然后几秒内不再推。
     * 之前给 5 秒，等于"刚接手就过期"，页面与 App 都拿不到。
     * 15 秒为"当前有效"，超过 15 秒只作历史展示（不可参与规划），60 秒后彻底丢弃。
     */
    private const val LANE_TTL_MS = 15_000L

    /**
     * code24 图标数组的有效期。
     *
     * 它是 1Hz 拉取的，3 秒没更新说明链路已经断了（或已退导航），此时不该再当"实时图"。
     * 比 [LANE_TTL_MS] 严得多：事件驱动的那一份允许稀疏，周期轮询的不允许断。
     */
    private const val ICON_LANE_TTL_MS = 3_000L

    /**
     * 广播 2001 车道组的有效期（2026-11-27，B1）。
     *
     * 2001 是**状态型**广播：腾讯在显示状态变化时才发，正常路段可能几十秒一条，
     * 但它有明确的 `show=false` 撤旧语义 —— 只要没撤，就仍然代表"当前该显示这组"。
     * 5 秒会把它变成"基本不生效的回退"，所以取 8 秒（覆盖 2001 的常见间隔，
     * 又比 code8 的 15 秒短：广播链路断了就该让位给 held）。
     */
    private const val BROADCAST_LANE_TTL_MS = 8_000L

    /**
     * 「保持显示」上限（**只影响展示**）。
     *
     * 车道卡要能一直看到最后一张图，但也不能在停导半小时后还画着旧车道。
     * 120s → 600s（2026-11-25）：1944 日志 code24 有 398s 的连续空窗，
     * 120s 一到整块消失，"保持显示"等于没做。10 分钟覆盖了实测最长空窗。
     *
     * 这个值同时是 [expireLaneDisplay] 的清理阈值（原来那里用 60s，会把展示缓存
     * 在 1 分钟就抹掉，与"保持显示"自相矛盾）。换路线/停导仍由 clearLaneFacts() 立即清空。
     * 它只影响展示，不参与 7714 任何一个字段的仲裁。
     */
    private const val LANE_DISPLAY_HOLD_MS = 600_000L

    /** 上游定位时间与墙钟的最大偏差，超过就当陈旧定位拒收。 */
    private const val SOURCE_TIME_MAX_AGE_MS = 10_000L

    /** 整包过期：超过这个时间没有新轮询，就不再对外声称"在导航"。 */
    private const val POLL_TTL_MS = 3_000L


    private val lock = Any()

    private var hubInstance: TencentAidlHub? = null
    private var clientInstance: TencentAidlClient? = null
    private var trackerInstance: NaviSourceTracker? = null

    private var snapshot: TencentNaviSnapshot? = null
    private var laneGroup: TencentLaneGroup? = null

    private var routeGeneration = 1L
    private var connectionGeneration = 0L
    private var routeBoundaryMonoMs = 0L
    /**
     * 引导的事实边界。
     *
     * 导航开始时允许「本拍取到的那条引导」（它比状态跳变早不到 1 秒），所以留一拍容差；
     * 选路/重规划事件则**严格**：早于事件的引导一定属于旧路线。
     */
    private var guideBoundaryMonoMs = 0L
    private var lastLaneSeq = 0L
    /** 序号只在**本连接**内有意义：换连接必须一起复位，否则新连接的第一帧会被旧序号挡掉 */
    private var lastLaneGeneration = -1L
    /** 历史展示组：超过 15 秒或结束/隐藏后仍可看，但**不可**当当前图 */
    private var laneGroupForDisplay: TencentLaneGroup? = null

    /**
     * 广播 2001 的车道组（2026-11-27，B1）：车道卡的**第四级回退**。
     *
     * 为什么需要它：20:01~20:22 实测广播 2001 一直在推 arrow，而 code8 零帧、
     * code24 也没跟上 —— 那段路没有这一级就只能空白。它是**同一份三串数据**
     * （arrow/flag/property），只是少了推荐位，所以解析走 [TencentLaneParser.parseBroadcast]。
     *
     * 与 [laneGroupForDisplay]（code24 展示缓存）分开存：两者的 TTL 与失效条件不同
     * （广播会明确 `show=false` 撤旧，code24 不会），混在一起会互相覆盖。
     */
    private var broadcastLane: TencentLaneGroup? = null

    /**
     * 广播 2004（区间测速）的互补观测（2026-11-28）。
     *
     * 为什么需要它：AIDL 的 `SpeedLimitZoneInfoModel` 只在导航态下发，实测
     * `not in navi mode` 时整条链断；而 2004 是**广播推的**，两条链路独立。
     * 它只作**交叉校验**，绝不顶替 AIDL 的口径 —— 观察字段统一带 `bc_` 前缀，
     * 车端按原字段名读，不会误把广播值当成主源。
     */
    private data class BroadcastZone(
        val speedLimitKph: Int?,
        val averageSpeedKph: Int?,
        val remainM: Int?,
        /** 广播**收到时**的墙钟：喂给 tracker 的 receipt 必须是墙钟，单调钟只用于本地 TTL */
        val receivedAtMs: Long,
        val receivedMonoMs: Long,
    )
    private var broadcastZone: BroadcastZone? = null

    /** 上一次是否真的把"区间进行中"喂给了 tracker（避免每拍都发撤销）。 */
    private var sectionFed = false

    /**
     * 广播 2005（高速出口 / 服务区）的观测（2026-11-28）。
     *
     * AIDL 侧同类信息是 `HighwayInstructionModel`（`code80` 同步拉取），
     * 但只在轮询成功时有值；广播 2005 在导航中会主动推。
     */
    private data class BroadcastHighway(
        val nextName: String?,
        val nextDistM: Int?,
        val nextType: Int?,
        val next2Name: String?,
        val next2DistM: Int?,
        val next2Type: Int?,
        val receivedMonoMs: Long,
    )
    private var broadcastHighway: BroadcastHighway? = null

    /** 上一次**已知**的导航状态；读取失败（null）不覆盖它。 */
    private var lastKnownState: Int? = null

    /**
     * **本拍**读到的原始状态（含 -1）。
     *
     * 与 [lastKnownState] 分开：停导后 49 仍会返回旧 guide，但如果只用"最后已知状态"
     * 推导相位，页面就会把 20 分钟前的历史引导当成"当前可映射"。
     */
    private var currentState: Int? = null

    /** 已喂给 tracker 的偏航事件序号：同一事件只写一次，避免用"反复读缓存"给偏航续期 */
    private var lastYawSeq = 0L

    /** 上面那个序号属于哪个 Hub 连接代次：重连后序号空间重置，不能跨连接判重 */
    private var lastYawGeneration = -1L

    /** 已消化的区间测速帧序号 */
    private var zoneSeq = 0L

    /**
     * 当前路面上的区间测速观测。
     *
     * `routeGeneration` 是**收到该帧时**的代次：换代后旧路线的区间限速自动失效，
     * 不需要靠"清空"这种容易漏的动作。这个 model 没有路线 id，只能这样绑。
     */
    private data class ZoneObs(
        val obs: SpeedLimitZone.Obs,
        val routeGeneration: Long,
        val monoMs: Long,
    )
    private var zoneObs: ZoneObs? = null

    /**
     * 断线 / 停止时清掉偏航与区间测速。
     *
     * 偏航必须显式撤销回执（`updateOffRoute(null, ...)`）：
     * 否则重连后旧回执还挂在 tracker 里，新连接一建立就"接着偏航"。
     */
    private fun clearYawAndZone() {
        lastYawSeq = 0L
        lastYawGeneration = -1L
        zoneSeq = 0L
        zoneObs = null
        trackerInstance?.updateOffRoute(null, routeGeneration, monoNow())
    }

    private var broadcastGuide: BroadcastGuide? = null

    /** 未标定转向码聚合：只在诊断侧使用，不参与任何发布决策 */
    private data class UnknownTurnStat(
        var count: Int = 0,
        var firstAtMs: Long = 0L,
        var lastAtMs: Long = 0L,
        var lastDistanceM: Int? = null,
        var lastRoadName: String? = null,
    )
    private val unknownTurnCodes = java.util.concurrent.ConcurrentHashMap<Int, UnknownTurnStat>()

    /** 记录一次未标定码（每拍一次）；标定后自然不再进入。 */
    private fun recordUnknownTurn(raw: Int, distanceM: Int?, roadName: String?) {
        val stat = unknownTurnCodes.computeIfAbsent(raw) { UnknownTurnStat() }
        synchronized(stat) {
            val now = System.currentTimeMillis()
            stat.count += 1
            if (stat.firstAtMs == 0L) stat.firstAtMs = now
            stat.lastAtMs = now
            if (distanceM != null) stat.lastDistanceM = distanceM
            if (!roadName.isNullOrBlank()) stat.lastRoadName = roadName
        }
    }

    @Volatile private var started = false

    val hub: TencentAidlHub? get() = hubInstance

    /**
     * **当前有效**的车道组（≤15 秒且属于当前路线）。只有它允许参与路线建议。
     * 过期、隐藏、换路线之后返回 null —— 60 秒保留只是展示记忆，不是决策期限。
     */
    fun laneSnapshot(): TencentLaneGroup? = synchronized(lock) {
        val group = laneGroup ?: return null
        if (snapshot?.navigating != true) return null
        if (group.routeGeneration != routeGeneration) return null
        if (group.connectionGeneration != connectionGeneration) return null
        if (monoNow() - group.receivedMonoMs > LANE_TTL_MS) null else group
    }

    /** 历史展示组（可能已过期）：页面可以显示"上一组"，但绝不能拿它生成请求。 */
    fun laneSnapshotForDisplay(): TencentLaneGroup? = synchronized(lock) { laneGroupForDisplay }

    /**
     * **展示专用**的车道组：code8 事件 → code24 图标数组 → 广播 2001 → 上一次有效组，四级回退。
     *
     * code8 是事件驱动的（1125B 22 分钟只有 23 帧），只靠它车道卡只能亮几秒；
     * code24 是腾讯自己 1Hz 拉的同一份数据（`extras["lane"]`，已存在 Hub 里），
     * 解析出来就是"每车道该画哪个图标"。这解决了"方向卡片只显示几秒"。
     *
     * 三条纪律：
     * 1. **只给车道卡**，绝不写回 `laneGroup` / `laneObs()` / 7714 `lane_current`；
     * 2. 每级都要求"导航中 + 路线代次/连接代次一致"，停导后不会挂着旧图；
     * 3. 返回的 tag 必须带到 UI —— 用户要能区分"实时"和"保持显示"。
     *
     * @return (组, 来源标签)；来源 ∈ `aidl` / `icon24` / `broadcast` / `held` / `none`
     *
     * 第四级 `broadcast` 是 2026-11-27 加的（20:01~20:22 实测：广播一直出 arrow、
     * code8 零帧）。它没有推荐位，所以这一级的卡片不会出推荐绿 —— 数据事实，不是缺陷。
     */
    fun laneForDisplay(monoNow: Long = monoNow()): Pair<TencentLaneGroup?, String> = synchronized(lock) {
        laneSnapshot()?.let { return it to "aidl" }

        // held 也要过导航态：停导后 lastKnownState 会变，这里用本拍快照判
        val navigating = snapshot?.navigating == true
        if (navigating) {
            val (raw, iconMono) = hubInstance?.extraWithMono("lane") ?: (null to 0L)
            if (!raw.isNullOrBlank() && iconMono > 0L && monoNow - iconMono in 0..ICON_LANE_TTL_MS) {
                val parsed = TencentLaneIconParser.parse(
                    json = raw,
                    receivedAtMs = System.currentTimeMillis(),
                    receivedMonoMs = iconMono,
                    routeGeneration = routeGeneration,
                    connectionGeneration = connectionGeneration,
                    eventKey = iconMono,
                )
                if (parsed != null) {
                    /*
                     * 只写**展示缓存**，绝不写 laneGroup / laneObs() / 7714。
                     *
                     * 1944 日志 code24 有 398s / 251s / 112s 的连续空窗，
                     * 空窗里只能靠 held；不写缓存的话"保持显示"根本无从谈起。
                     * 换路线/停导时 clearLaneFacts() 会清掉它，且这里还有代次校验。
                     */
                    laneGroupForDisplay = parsed
                    return parsed to "icon24"
                }
            }
        }

        /*
         * 第四级：广播 2001（2026-11-27，B1）。
         *
         * 位置在 code24 之后、held 之前：广播有明确 `show=false` 撤旧语义，
         * 比"上一次有效组"更新鲜；而 code24 是腾讯自己 1Hz 拉的同一份数据，
         * 优先级仍高于广播（字段更全、带图标语义）。
         *
         * 没有推荐位（recommend 只在 code8 里），所以这一级的卡片不会出推荐绿 ——
         * 这是数据事实，不是缺陷，UI 侧不必特殊处理。
         */
        if (navigating) {
            val bc = broadcastLane?.takeIf {
                monoNow - it.receivedMonoMs in 0..BROADCAST_LANE_TTL_MS &&
                    it.routeGeneration == routeGeneration &&
                    it.connectionGeneration == connectionGeneration
            }
            if (bc != null) return bc to "broadcast"
        }

        val held = laneGroupForDisplay?.takeIf {
            navigating &&
                monoNow - it.receivedMonoMs in 0..LANE_DISPLAY_HOLD_MS &&
                it.routeGeneration == routeGeneration &&
                it.connectionGeneration == connectionGeneration
        }
        held to if (held != null) "held" else "none"
    }

    /**
     * 幂等启动。顺序：先建 tracker / 挂回调，最后才 start 客户端 ——
     * 反过来的话第一批回调会撞上"tracker 还没赋值"的窗口。
     */
    fun ensureStarted(context: Context): TencentAidlHub = synchronized(lock) {
        hubInstance?.let { return it }

        val hub = TencentAidlHub()
        val tracker = NaviSourceTracker()
        trackerInstance = tracker
        routeGeneration = 1L
        lastKnownState = null
        snapshot = null
        laneGroup = null
        broadcastGuide = null
        broadcastLane = null
        routeBoundaryMonoMs = 0L
        val generation = ++connectionGeneration
        // 新连接 = 新的事件空间：序号与车道状态必须一起复位
        lastLaneSeq = 0L
        lastLaneGeneration = generation
        hub.onPoll = { input -> onPoll(generation, input) }
        hub.onLaneEvent = { event -> onLaneEvent(generation, event) }
        hub.onRouteChanged = { code -> onRouteEvent(generation, code) }
        hub.onYawEvent = { obs -> onYawEvent(generation, obs) }
        hub.onConnectionLost = {
            synchronized(lock) {
                if (generation == connectionGeneration) {
                    snapshot = null
                    broadcastGuide = null
                    currentState = null
                    clearYawAndZone()
                    clearLaneFacts()
                    tracker.clearPosition()
                    tracker.invalidate(
                        "guidance_current", "guidance_next", "route", "road_limit",
                        "navigation_status", "sdi", "sdi_secondary", "section", "traffic_signal",
                    )
                    guideBoundaryMonoMs = monoNow()
                }
            }
        }

        val client = TencentAidlClient(context.applicationContext, hub)
        clientInstance = client
        hubInstance = hub
        started = true
        client.start()
        Log.i(TAG, "腾讯导航业务已启动 gen=$generation")
        hub
    }

    fun stop() {
        val client = synchronized(lock) {
            if (!started) return
            started = false
        // 先作废身份（旧回调立刻失效），再在锁外停止客户端，避免互相等待
        hubInstance?.onPoll = null
        hubInstance?.onLaneEvent = null
        hubInstance?.onRouteChanged = null
        hubInstance?.onConnectionLost = null
        hubInstance?.onYawEvent = null
        hubInstance = null
        trackerInstance = null
        snapshot = null
        laneGroup = null
        broadcastGuide = null
        lastKnownState = null
        currentState = null
        clearYawAndZone()
            val stopping = clientInstance
            clientInstance = null
            laneGroupForDisplay = null
            stopping
        }
        // 锁外停客户端：它可能等待线程退出，锁内停会和轮询线程互等
        runCatching { client?.stop() }
        runCatching { com.jixiexiaoge.drivingassist.data.DashboardStore.clearAidl() }
        Log.i(TAG, "腾讯导航业务已停止")
    }

    /**
     * 导航结束/到达的统一清场入口（广播结束、目的地清除、模式切换都调它）。
     *
     * 只清"导航事实"，**保留仍有效的定位**：车还在路上，位置是独立事实。
     */
    fun onNavigationEnded(reason: String = "navigation_ended") {
        synchronized(lock) {
            if (!started) return
            broadcastGuide = null
            clearLaneFacts()
            trackerInstance?.invalidate(
                "guidance_current", "guidance_next", "route", "road_limit", "sdi", "sdi_secondary",
                "section", "navigation_status", "traffic_signal",
            )
            snapshot = snapshot?.copy(navigating = false)
            snapshot?.let { publishDecision(it, monoNow(), false) }
            hubInstance?.bumpRouteEpoch()
            Log.i(TAG, "导航结束清场：$reason")
        }
    }

    /** 供 7706 心跳/档位使用：只有「明确在导航且整包未过期」才算 true。 */
    fun isNavigating(): Boolean {
        val current = synchronized(lock) { snapshot } ?: return false
        return current.navigating == true && monoNow() - current.polledMonoMs in 0..POLL_TTL_MS
    }

    /** 一条 2002 备用引导。字段名与广播 observations 一致，便于对照。 */
    internal data class BroadcastGuide(
        val directionRaw: Int?,
        val distanceM: Int?,
        val remainDistanceM: Int?,
        val remainTimeSec: Int?,
        val roadLimitKph: Int?,
        val roadName: String?,
        val nextRoadName: String?,
        /**
         * 行程**总**里程（米）与总时长（秒），来自 2002 的
         * `rg_on_total_distance` / `rg_on_total_time`（2026-11-28）。
         *
         * 这两项以前被写成"腾讯没有可信总里程"（见 `feedTracker` 里那句旧注释），
         * 实际 `ot/j.java` 一直在发。**只在 ≥ 剩余里程时才采用**（见 [TotalDistance]），
         * 因为"总里程 < 剩余里程"只可能是两个字段不是同一趟行程。
         */
        val totalDistanceM: Int?,
        val totalTimeSec: Int?,
        val receivedAtMs: Long,
        val receivedMonoMs: Long,
    )

    /**
     * "总里程"是否可信：必须 ≥ 剩余里程。
     *
     * 这是唯一不需要标定就能做的校验：同一趟行程里总里程不可能小于剩余里程。
     * 不成立时返回 null（不下发），而不是把两个数一起写出去让车端画出一条
     * 进度倒退的路线。
     */
    internal fun totalDistanceOf(total: Int?, remain: Int?): Int? {
        val t = total?.takeIf { it > 0 } ?: return null
        val r = remain?.takeIf { it > 0 } ?: return t
        return t.takeIf { it >= r }
    }

    /**
     * 接收器把 2002 的 ACCEPTED 帧交过来。
     *
     * @param receivedAtMs 广播**收到时**的墙钟（不是队列消费时刻）
     * @param receivedMonoMs 广播收到时的单调时钟
     *
     * 会立即尝试刷新一次业务快照（不等下一次 AIDL 轮询），这样 AIDL 断线时备用仍能顶住。
     */
    fun offerBroadcastGuide(observations: Map<String, String>, receivedAtMs: Long, receivedMonoMs: Long) {
        synchronized(lock) {
            if (!started) return
            broadcastGuide = BroadcastGuide(
                directionRaw = observations["rg_on_direction"]?.toIntOrNull(),
                distanceM = observations["rg_on_distance"]?.toIntOrNull()?.takeIf { it >= 0 },
                remainDistanceM = observations["rg_on_dist_to_dest"]?.toIntOrNull()?.takeIf { it > 0 },
                remainTimeSec = observations["rg_on_time_to_dest"]?.toIntOrNull()?.takeIf { it >= 0 },
                roadLimitKph = observations["rg_on_current_road_limit"]?.toIntOrNull()?.takeIf { it in 1..249 },
                roadName = observations["rg_on_current_road_name"]?.takeIf { it.isNotBlank() },
                nextRoadName = observations["rg_on_next_road_name"]?.takeIf { it.isNotBlank() },
                // 2002 每帧都带这两项；0 / 缺失一律当"没给"（不清上一份，等 TTL）
                totalDistanceM = observations["rg_on_total_distance"]?.toIntOrNull()
                    ?.takeIf { it > 0 },
                totalTimeSec = observations["rg_on_total_time"]?.toIntOrNull()
                    ?.takeIf { it > 0 },
                receivedAtMs = receivedAtMs,
                receivedMonoMs = receivedMonoMs,
            )
            // 独立触发：AIDL 主源没有新鲜引导时，备用要能自己接管
            val tracker = trackerInstance ?: return
            val current = snapshot ?: return
            if (current.navigating == true && current.guideStatus == GuideStatus.UNAVAILABLE) {
                val merged = mergeBroadcastFallback(current, receivedMonoMs)
                snapshot = merged
                feedTracker(tracker, merged, receivedMonoMs)
            }
        }
    }

    /**
     * 广播 2001 的车道组（2026-11-27，B1）—— 车道卡第四级回退源。
     *
     * 只在 2001 是 ACCEPTED（`show=true` 且三串等长）时调用；`show=false` 走
     * [retractBroadcastLane]，因为那是腾讯**明确**说"别显示了"，比 TTL 更权威。
     *
     * 纪律与 code24 相同：只喂展示缓存，绝不写 `laneGroup` / `laneObs()` / 7714。
     */
    fun offerBroadcastLane(
        observations: Map<String, String>,
        receivedAtMs: Long,
        receivedMonoMs: Long,
    ) {
        val arrow = observations["rg_on_lane_lines_arrow"].orEmpty()
        val flag = observations["rg_on_lane_lines_flag"].orEmpty()
        val property = observations["rg_on_lane_lines_property"].orEmpty()
        if (arrow.isEmpty() || flag.isEmpty() || property.isEmpty()) return
        synchronized(lock) {
            if (!started) return
            broadcastLane = TencentLaneParser.parseBroadcast(
                arrow = arrow,
                flag = flag,
                property = property,
                receivedAtMs = receivedAtMs,
                receivedMonoMs = receivedMonoMs,
                routeGeneration = routeGeneration,
                connectionGeneration = connectionGeneration,
                eventKey = receivedMonoMs,
            ) ?: return
        }
    }

    /** 2001 明确撤旧（`rg_on_lane_line_show=false`）：立刻丢掉广播组，不等 TTL。 */
    fun retractBroadcastLane() {
        synchronized(lock) { broadcastLane = null }
    }

    /**
     * 广播 2004（区间测速）ACCEPTED 帧（2026-11-28）。
     *
     * 只做互补观测：`rg_on_speed_zone_camera_speed`（当前限速）、
     * `..._avg_speed`（区间均值）、`..._remain_dist`（区间剩余）。
     * 三项全空就不存 —— 一份什么都读不出来的帧不该把上一份好值打掉。
     */
    fun offerBroadcastZone(
        observations: Map<String, String>,
        receivedAtMs: Long,
        receivedMonoMs: Long,
    ) {
        val zone = BroadcastZone(
            speedLimitKph = observations["rg_on_speed_zone_camera_speed"]
                ?.toIntOrNull()?.takeIf { it in 1..300 },
            averageSpeedKph = observations["rg_on_speed_zone_camera_avg_speed"]
                ?.toIntOrNull()?.takeIf { it in 1..300 },
            remainM = observations["rg_on_speed_zone_camera_remain_dist"]
                ?.toIntOrNull()?.takeIf { it >= 0 },
            receivedAtMs = receivedAtMs,
            receivedMonoMs = receivedMonoMs,
        )
        if (zone.speedLimitKph == null && zone.averageSpeedKph == null && zone.remainM == null) return
        synchronized(lock) {
            if (!started) return
            broadcastZone = zone
        }
    }

    /** 2004 明确结束（`rg_on_speed_zone_camera=false`）：立刻撤，不等 TTL。 */
    fun retractBroadcastZone() {
        synchronized(lock) { broadcastZone = null }
    }

    /**
     * 广播 2005（高速出口 / 服务区）ACCEPTED 帧（2026-11-28）。
     *
     * `next` / `next_next` 两档由腾讯自己给出，`type` 码表未标定 —— 原样透传。
     */
    fun offerBroadcastHighway(observations: Map<String, String>, receivedMonoMs: Long) {
        val highway = BroadcastHighway(
            nextName = observations["rg_on_high_way_next_name"]?.takeIf { it.isNotBlank() },
            nextDistM = observations["rg_on_high_way_next_dist"]?.toIntOrNull()?.takeIf { it >= 0 },
            nextType = observations["rg_on_high_way_next_type"]?.toIntOrNull(),
            next2Name = observations["rg_on_high_way_next_next_name"]?.takeIf { it.isNotBlank() },
            next2DistM = observations["rg_on_high_way_next_next_dist"]?.toIntOrNull()?.takeIf { it >= 0 },
            next2Type = observations["rg_on_high_way_next_next_type"]?.toIntOrNull(),
            receivedMonoMs = receivedMonoMs,
        )
        if (highway.nextName == null && highway.nextDistM == null &&
            highway.next2Name == null && highway.next2DistM == null
        ) {
            return
        }
        synchronized(lock) {
            if (!started) return
            broadcastHighway = highway
        }
    }

    /** 2005 明确结束（`rg_on_high_way=false`）。 */
    fun retractBroadcastHighway() {
        synchronized(lock) { broadcastHighway = null }
    }

    /** 发布到 7714。与 [onPoll] 共用一把锁，保证 fields 与 tracker 是同一拍。 */
    /**
     * 判定"现在是否算在发布导航"。
     *
     * AIDL 轮询停了之后，广播仍可能持续在报引导。只要广播健康且状态明确，
     * 就允许继续"在导航"，否则"AIDL 一断、7714 立刻变 idle"，备用形同虚设。
     *
     * **publish() 与 mappingSnapshot() 必须共用这一个函数**：否则看板显示"在发"、
     * 实际却没发，或者反过来。
     */
    private fun publishActive(current: TencentNaviSnapshot, mono: Long): Boolean {
        val aidlFresh = mono - current.polledMonoMs in 0..POLL_TTL_MS
        val broadcastFresh = broadcastGuide?.let { mono - it.receivedMonoMs in 0..GUIDE_TTL_MS } == true
        return current.navigating == true && (aidlFresh || broadcastFresh)
    }

    /**
     * 只读标准化快照：给 7714 映射看板用。
     *
     * 与 [publish] 用同一把锁、同一套 `evaluate()` 结论 —— 看板看到的就是业务正在用的判断，
     * 不会再出现"业务已发右转、看板说没标定"。
     *
     * 副作用：**没有**。不触发轮询、不写 tracker、不发送。
     */
    fun mappingSnapshot(): TencentMappingInput? = synchronized(lock) {
        val snap = snapshot ?: return null
        val mono = monoNow()
        val wall = System.currentTimeMillis()
        val active = publishActive(snap, mono)
        val v = evaluate(snap, mono, wall, active)
        val liveLane = laneSnapshot()
        val laneAge = liveLane?.let { mono - it.receivedMonoMs } ?: -1L
        val bc = broadcastGuide
        return TencentMappingInput(
            connected = connectionGeneration > 0 && started,
            connectionGeneration = connectionGeneration,
            routeGeneration = routeGeneration,
            // 相位用**本拍**状态：停导后的 -1 必须立刻反映，不能沿用最后已知的"导航中"
            navStateRaw = currentState,
            lastKnownStateRaw = lastKnownState,
            navPhase = NavPhase.of(currentState),
            verdict = v.verdict,
            verdictReason = v.reason,
            positionUsable = v.positionUsable,
            positionReason = v.positionReason,
            guidanceUsable = v.guidanceUsable,
            guidanceReason = v.guidanceReason,
            actionReason = v.actionReason,
            latRaw = snap.rawLatitude,
            lonRaw = snap.rawLongitude,
            latWgs = snap.latitude,
            lonWgs = snap.longitude,
            headingDeg = snap.headingDeg,
            heading48Deg = snap.heading48Deg,
            naviDirection65Deg = snap.naviDirection65Deg,
            headingSource = snap.headingSource,
            speedKph = snap.speedKph,
            locationAgeMs = if (snap.locationMonoMs > 0) mono - snap.locationMonoMs else -1,
            locationSourceAgeMs = snap.locationSourceTimeMs?.let { wall - it } ?: -1,
            guideStatus = snap.guideStatus,
            guideConflict = snap.guideConflict,
            rawTurnCode = snap.rawTurnCode,
            turnCode = snap.turnCode,
            turnSource = snap.turnSource,
            turnDistanceM = snap.turnDistanceM,
            currentRoadName = snap.roadName,
            nextRoadName = snap.nearDirection,
            remainDistanceM = snap.remainDistanceM,
            remainTimeSec = snap.remainTimeSec,
            roadLimitKph = snap.roadLimitKph,
            guideAgeMs = if (snap.guideMonoMs > 0) mono - snap.guideMonoMs else -1,
            guideSource = snap.source,
            matchedLinkId = snap.matchedLinkId,
            roadClassRaw = snap.roadClassRaw,
            laneDiag = run {
                val lane = laneSnapshot()
                val log = logLaneObs(mono)
                TencentMappingInput.LaneDiag(
                    aidlCount = lane?.items?.size ?: 0,
                    logCount = log?.count ?: 0,
                    logCurrent = log?.current ?: -1,
                    visible = laneObs(publishActive(snap, mono), mono).visible,
                    countAgrees = if (lane != null && log != null) lane.items.size == log.count else null,
                )
            },
            // cameraTypes 由诊断页从日志存储的增量直方图补（Bridge 不持日志）

            laneCount = liveLane?.items?.size,
            laneRecommended = liveLane?.items?.mapIndexedNotNull { i, item ->
                if (item.recommended) i + 1 else null
            } ?: emptyList(),
            laneEventAgeMs = laneAge,
            guideBoundaryMonoMs = guideBoundaryMonoMs,
            receivedMonoMs = snap.polledMonoMs,
            pollAgeMs = mono - snap.polledMonoMs,
            unknownTurns = unknownTurnCodes.entries
                .sortedByDescending { it.value.count }
                .take(20)
                .map { (raw, st) ->
                    TencentMappingInput.UnknownTurn(
                        rawCode = raw,
                        count = synchronized(st) { st.count },
                        lastDistanceM = synchronized(st) { st.lastDistanceM },
                        lastRoadName = synchronized(st) { st.lastRoadName },
                        ageMs = (System.currentTimeMillis() - synchronized(st) { st.lastAtMs }).coerceAtLeast(0),
                    )
                },
            broadcast = bc?.let {
                BroadcastCandidate(
                    directionRaw = it.directionRaw,
                    directionMapped = TencentNaviAdapter.mapBroadcastTurnCode(it.directionRaw),
                    distanceM = it.distanceM,
                    remainDistanceM = it.remainDistanceM,
                    remainTimeSec = it.remainTimeSec,
                    roadLimitKph = it.roadLimitKph,
                    roadName = it.roadName,
                    nextRoadName = it.nextRoadName,
                    ageMs = mono - it.receivedMonoMs,
                )
            },
        )
    }

    fun publish(manager: NaviStreamManager) {
        synchronized(lock) {
            val current = snapshot ?: return
            val tracker = trackerInstance ?: return
            val mono = monoNow()
            val active = publishActive(current, mono)
            // 发布边界再查一次定位：轮询停了 feedTracker 就不跑，这里必须兜住
            if (current.locationAtMs > 0 && !positionUsable(current, mono, System.currentTimeMillis())) {
                tracker.clearPosition()
            }
            publishDecision(current, mono, active)
            val fields = current.toFields(active)
            manager.update(
                fields = fields,
                selected = true,
                sourcesOverride = tracker,
                fieldsOverride = fields,
                // 腾讯：48 的车速是可信事实，缺限速时也允许单独发布 current_kph
                speedOnly = true,
            )
        }
    }

    /** AIDL 每次轮询进来（轮询线程）。 */
    private fun onPoll(generation: Long, input: AidlPollInput) {
        synchronized(lock) {
            if (generation != connectionGeneration ||
                input.connectionGeneration != hubInstance?.currentConnectionGeneration()
            ) {
                Log.v(TAG, "丢弃旧连接回调 gen=$generation current=$connectionGeneration")
                return
            }
            val tracker = trackerInstance ?: return

            /*
             * 只有 0/1/3 是**已知**状态。-1 表示未知（实车首尾都会出现）：
             * 未知可以撤销控制资格，但**不能据此宣布结束、更不能换代** ——
             * 否则 "-1 → 1" 会被当成"新导航开始"，凭空多一条路线。
             */
            val state = input.state
            // 本拍状态每拍都记（-1 也要记）：相位与"最后已知"必须能分开看
            currentState = state
            val stateKnown = state != null && state != LAST_FAILED && state in KNOWN_STATES
            if (stateKnown) {
                val wasNavigating = lastKnownState == STATE_NAVIGATING
                val isNavigating = state == STATE_NAVIGATING
                if (isNavigating && lastKnownState != null && !wasNavigating) {
                    routeGeneration += 1
                    hubInstance?.bumpRouteEpoch()
                    routeBoundaryMonoMs = input.monoMs
                    guideBoundaryMonoMs = input.monoMs - 1_200
                    // 新路线开始：旧路线的引导/限速/路线统计立即作废
                    tracker.invalidate("guidance_current", "guidance_next", "route", "road_limit", "navigation_status")
                }
                if (!isNavigating && wasNavigating) {
                    // 结束/到达/巡航：立即清场，不等下一拍
                    tracker.invalidate("guidance_current", "guidance_next", "route", "road_limit", "navigation_status")
                    broadcastGuide = null // 结束之后旧备用值不能复活
                    /*
                     * 车道事实与偏航/区间测速观测都属于**旧路线**，必须一起清。
                     *
                     * 2026-11-28（体检报告 P0-3）：这里原来是手写的清理清单 ——
                     * `removeExtra("laneGroup")` 连写两遍，却漏了 `broadcastLane`
                     * （2001 广播车道组）和 `zoneObs`/偏航状态。结果停导后切到新路线
                     * 的瞬间，旧路线的广播车道图与区间测速观测可能还挂着。
                     * 统一走既有的两个清理函数，以后加字段也不会再漏。
                     */
                    clearLaneFacts()
                    clearYawAndZone()
                }
                lastKnownState = state
            }

            val parsed = TencentNaviAdapter.toSnapshot(
                input = input,
                routeGeneration = routeGeneration,
                guideBoundaryMonoMs = guideBoundaryMonoMs,
                guideTtlMs = GUIDE_TTL_MS,
            )
            if (parsed.guideConflict) hubInstance?.recordGuideConflict()
            // 未标定码聚合：为了让 8088 能按"出现次数/最近距离"补码表
            parsed.rawTurnCode?.let { raw ->
                if (TencentNaviAdapter.mapAidlTurnCode(raw) == null) {
                    recordUnknownTurn(raw, parsed.turnDistanceM, parsed.roadName)
                }
            }
            val next = preferBroadcastTurn(mergeBroadcastFallback(parsed, input.monoMs), input.monoMs)
            snapshot = next

            applyLaneEvent(generation, input.laneEvent, input.monoMs)

            feedTracker(tracker, next, input.monoMs)
            feedYawFallback(tracker, next.navigating == true)
            refreshZone(input.monoMs)
            publishDashboard(generation, next)
            // 判定跟着轮询走：车端没连也能看到真实结论（页面不该靠猜）
            publishDecision(next, input.monoMs, next.navigating == true)
        }
    }

    /**
     * 看板摘要。**挂在轮询上而不是 publish()**：publish 只在 7714 就绪时才跑，
     * 车端没连时看板会永远是空的。
     */
    private fun publishDashboard(generation: Long, snap: TencentNaviSnapshot) {
        val group = laneGroup
        runCatching {
            com.jixiexiaoge.drivingassist.data.DashboardStore.publishAidl(
                com.jixiexiaoge.drivingassist.data.AidlDashboard(
                    connected = generation == connectionGeneration && hubInstance != null,
                    state = when (snap.navigating) {
                        true -> 1
                        false -> 0
                        null -> -1
                    },
                    latencyMs = hubInstance?.currentLatencyMs() ?: 0,
                    guideTurn = snap.turnCode ?: -1,
                    guideDistanceM = snap.turnDistanceM ?: -1,
                    remainDistanceM = snap.remainDistanceM ?: -1,
                    remainTimeSec = snap.remainTimeSec ?: -1,
                    roadLimitKph = snap.roadLimitKph ?: -1,
                    lightsText = hubInstance?.currentLightsText(),
                    laneCount = group?.items?.size ?: 0,
                    laneCandidates = group?.recommendedCandidates?.size ?: 0,
                    rawState = hubInstance?.currentState() ?: -1,
                    laneAgeMs = group?.let { (System.nanoTime() / 1_000_000 - it.receivedMonoMs).coerceAtLeast(0) } ?: -1,
                    lightsAgeMs = hubInstance?.currentLightEvent()?.let {
                        (System.nanoTime() / 1_000_000 - it.monoMs).coerceAtLeast(0)
                    } ?: -1,
                    guideFromPush = snap.guideFromPush,
                    source = snap.source,
                    monoMs = monoNow(),
                ),
            )
        }
    }

    /**
     * 消费车道事件。**事件序号由 Hub 在真收到回调时产生**，轮询不会制造新事件。
     *
     * - HIDE（空串）：立即撤销，不等任何 TTL；
     * - SHOW：只有「在导航中」且「事件时间 ≥ 当前路线边界」才作为当前图；
     *   否则只作历史展示，绝不贴上新代次（这就是"结束后又被装回来"的根因）。
     */
    /**
     * 车道事件消费。**事件身份 = 连接代次 + 序号**，不能只比序号。
     *
     * 三条规矩：
     * - HIDE 立即撤（业务组/展示组/看板一起清），不等下一轮轮询；
     * - 解析失败的 SHOW 只把旧图降级为展示，**不能继续当"当前图"**；
     * - 只有「导航中 且 事件晚于路线边界」才可能是当前图，其余一律只进展示。
     */
    private fun applyLaneEvent(generation: Long, event: AidlLaneEvent?, monoMs: Long) {
        if (event == null) {
            expireLaneDisplay(monoMs)
            return
        }
        if (event.connectionGeneration != hubInstance?.currentConnectionGeneration()) return
        if (generation != lastLaneGeneration) {
            // 换了连接：旧事件一律作废（新连接的序号从 1 开始）
            lastLaneGeneration = generation
            lastLaneSeq = 0L
        }
        if (event.seq <= lastLaneSeq) {
            expireLaneDisplay(monoMs)
            return
        }
        lastLaneSeq = event.seq

        if (event.kind == LaneEventKind.HIDE) {
            clearLaneFacts()
            return
        }

        val parsed = TencentLaneParser.parse(
            json = event.json,
            receivedAtMs = event.atMs,
            receivedMonoMs = event.monoMs,
            routeGeneration = routeGeneration,
            connectionGeneration = generation,
            eventKey = event.seq,
        )
        if (parsed == null) {
            // 坏包：旧图不能再当"当前图"，但保留展示以便排查
            laneGroup = null
            return
        }

        laneGroupForDisplay = parsed
        val navigating = snapshot?.navigating == true
        laneGroup = if (navigating && event.monoMs >= routeBoundaryMonoMs) parsed else null
        hubInstance?.putExtra("laneGroup", parsed.toJson())
    }

    private fun expireLaneDisplay(monoMs: Long) {
        val display = laneGroupForDisplay ?: return
        // 用展示上限而不是旧的 60s：60s 会在一次长空窗里把缓存抹掉，与"保持显示"矛盾
        if (monoMs - display.receivedMonoMs > LANE_DISPLAY_HOLD_MS) clearLaneFacts()
    }

    /** 统一清车道事实（当前图 / 展示图 / 看板 extras）。 */
    private fun clearLaneFacts() {
        laneGroup = null
        laneGroupForDisplay = null
        // 广播组也一起撤：换路线/停导后它属于旧路线，留着会被当成"新路的车道"
        broadcastLane = null
        hubInstance?.removeExtra("laneGroup")
    }

    /** 车道事件即时到达（binder 回调线程），不必等下一次轮询。 */
    private fun onLaneEvent(generation: Long, event: AidlLaneEvent) {
        synchronized(lock) {
            if (!started || generation != connectionGeneration) return
            applyLaneEvent(generation, event, monoNow())
        }
    }

    /**
     * 选路事件（47 计算完成 / 48 选定）：导航中收到就视为**路线变更**，
     * 递增代次并立刻撤掉旧路线的全部事实。
     */
    private fun onRouteEvent(generation: Long, code: Int) {
        synchronized(lock) {
            if (!started || generation != connectionGeneration) return
            if (snapshot?.navigating != true) return
            routeGeneration += 1
            hubInstance?.bumpRouteEpoch()
            routeBoundaryMonoMs = monoNow()
            guideBoundaryMonoMs = routeBoundaryMonoMs // 严格：早于事件一律旧路线
            broadcastGuide = null
            clearLaneFacts()
            trackerInstance?.invalidate(
                "guidance_current", "guidance_next", "route", "road_limit", "sdi", "sdi_secondary",
                "section", "navigation_status", "traffic_signal",
            )
            Log.i(TAG, "选路事件 $code → 路线代次 $routeGeneration，旧事实已撤销")
        }
    }

    /**
     * 转向码「广播为主、AIDL 辅助」。
     *
     * 2026-11-25 用户口径：**方向码以广播 2002 为主，其它为辅助**。
     * 落点是**只换转向码这一个字段**，不动距离/限速/路名 —— 那些仍按各自的仲裁走，
     * 这样"广播为主"不会顺带把距离也换成广播的（两者时间基准不同）。
     *
     * 决策顺序（每一步都写清为什么）：
     * 1. 没在导航 / 广播过期（> [TURN_BROADCAST_TTL_MS]）/ 广播早于本路线边界 → 不动，留给 AIDL；
     * 2. 广播确实给了码：
     *    - 能映射 → 用广播（`turnSource="broadcast"`）；
     *    - 是 87（到达）→ 明确置 null（`turnSource="broadcast-arrival"`）：
     *      到达是"没有转向"，不能因为广播给不出 Carrot 码就退回 AIDL 上一个路口的旧动作；
     *    - 给了码但我们没标定 → 退回 AIDL（`turnSource="aidl"`）：这叫"主源没给可用结论"，
     *      与"主源明确说没有动作"是两件事，必须分开。
     *
     * TTL 用 3s 而不是 GUIDE_TTL_MS(5s)：转向码在路口前后变化最快，
     * 5 秒前的方向已经不能代表当前动作；广播 2002 实测约 1Hz，3 秒容得下丢两帧。
     */
    private fun preferBroadcastTurn(snap: TencentNaviSnapshot, monoNow: Long): TencentNaviSnapshot {
        if (snap.navigating != true) return snap
        val bc = broadcastGuide ?: return snap
        if (monoNow - bc.receivedMonoMs !in 0..TURN_BROADCAST_TTL_MS) return snap
        // 旧路线的广播不能给新路线定方向（与备用引导同一条边界）
        if (bc.receivedMonoMs < guideBoundaryMonoMs) return snap
        val raw = bc.directionRaw ?: return snap

        if (raw == TencentNavPhaseMachine.DIRECTION_ARRIVAL) {
            return snap.copy(turnCode = null, rawTurnCode = raw, turnSource = "broadcast-arrival")
        }
        val mapped = TencentNaviAdapter.mapBroadcastTurnCode(raw) ?: return snap
        return snap.copy(turnCode = mapped, rawTurnCode = raw, turnSource = "broadcast")
    }

    /**
     * AIDL 主源引导过期时，用广播 2002 顶上。
     *
     * **不继承**主源已过期的字段：广播没给的，就按缺失走（宁可撤回，也不把旧值挂上新时间）。
     * 也不能因为"收到过 2002"就推定在导航 —— 导航状态必须来自显式状态证据。
     */
    private fun mergeBroadcastFallback(snap: TencentNaviSnapshot, monoNow: Long): TencentNaviSnapshot {
        if (snap.navigating != true) return snap
        // 冲突时不能拿广播"随便兜一个"：归属同样没确认
        if (snap.guideStatus != GuideStatus.UNAVAILABLE) return snap
        val fallback = broadcastGuide ?: return snap
        if (monoNow - fallback.receivedMonoMs !in 0..GUIDE_TTL_MS) return snap
        // 广播备用也要过路线边界：旧路线的 2002 不能给新路线补引导
        if (fallback.receivedMonoMs < guideBoundaryMonoMs) return snap

        return snap.copy(
            turnCode = TencentNaviAdapter.mapBroadcastTurnCode(fallback.directionRaw),
            turnDistanceM = fallback.distanceM,
            remainDistanceM = fallback.remainDistanceM,
            remainTimeSec = fallback.remainTimeSec,
            roadLimitKph = fallback.roadLimitKph,
            roadName = fallback.roadName,
            nearDirection = fallback.nextRoadName,
            guideAtMs = fallback.receivedAtMs,
            guideMonoMs = fallback.receivedMonoMs,
            guideStatus = GuideStatus.AVAILABLE,
            source = "broadcast-fallback",
        )
    }

    /**
     * 位置是否可用：**feedTracker 与 publish 共用这一个函数**。
     *
     * 五项全过才算可用：坐标合法、读取未过期、测量未过期、上游源时间未陈旧、
     * 以及"测量时间确实存在"（缺 time 的样本不能借旧基线获准）。
     */
    /** 位置准入结果：为什么不可用要能说清，页面/日志都靠它 */
    private data class PositionCheck(val writable: Boolean, val reason: String)

    /**
     * 三项时间各司其职，不互相顶替：
     *
     * - **读取年龄**（≤3s）：证明"现在还在读"；
     * - **测量年龄**（≤120s，且必须存在）：证明"这条测量没有倒退/丢失"，
     *   但时间不前进是这台 SDK 的常态（实测 40s 不动），所以上限放宽到 120s；
     * - **源时间年龄**（≤10s）：上游给的测量时刻；导航期间实测最大 1.03s，
     *   导航前会长时间不动（1807 帧 >10s），所以它只在真正导航时才有意义。
     */
    private fun checkPosition(snap: TencentNaviSnapshot, monoNow: Long, wallNow: Long): PositionCheck {
        if (snap.locationAtMs <= 0) return PositionCheck(false, "location_unavailable")
        val lat = snap.latitude
        val lon = snap.longitude
        if (lat == null || lon == null) return PositionCheck(false, "coordinate_contract_unknown")
        if (!NaviPositionSample.validCoordinates(lat, lon)) return PositionCheck(false, "coordinate_invalid")
        if (!snap.locationFreshAt(monoNow, LOCATION_TTL_MS)) return PositionCheck(false, "read_expired")
        if (snap.locationMeasuredMonoMs <= 0) return PositionCheck(false, "measurement_missing")
        if (monoNow - snap.locationMeasuredMonoMs !in 0..LOCATION_MEASURED_TTL_MS) {
            return PositionCheck(false, "measurement_expired")
        }
        val sourceTime = snap.locationSourceTimeMs ?: return PositionCheck(false, "source_time_missing")
        if ((wallNow - sourceTime) !in 0..SOURCE_TIME_MAX_AGE_MS) {
            return PositionCheck(false, "source_time_expired")
        }
        return PositionCheck(true, "")
    }

    private fun positionUsable(snap: TencentNaviSnapshot, monoNow: Long, wallNow: Long): Boolean =
        checkPosition(snap, monoNow, wallNow).writable

    /**
     * 把快照喂给来源追踪器。只调通用接口，不碰高德语义入口。
     *
     * 一律用数据**自己的**时刻，而不是本拍时间 —— 缓存值不会续命。
     */
    /**
     * 偏航事件 → tracker（7714 `navigation_status.off_route` 的**唯一**写入点）。
     *
     * 2026-11-24 复核后修了三处：
     *
     * 1. **代次比错对象**：原来拿 `yaw.generation`（Hub 的连接代次）跟 `connectionGeneration`
     *    （Bridge 自己的启动代次）比。两者是独立计数器 —— AIDL 断线重连后 Hub 递增而 Bridge 不变，
     *    之后所有偏航事件会被静默丢弃。改为跟 `hub.currentConnectionGeneration()` 比。
     * 2. **事件被重算边界丢弃**：原来只在轮询时消费，而实测顺序是
     *    "偏航开始 → 664ms 重算成功 → 164ms 后轮询"，轮询时边界已推进 → 开始事件被当成旧路线丢掉。
     *    现在 START/END 走 [onYawEvent] 即时写入（`fromCallback = true`），不做边界判断：
     *    回调送达时它按定义就是"当前路线"的事件。
     * 3. 轮询路径仅作**补投**（Bridge 启动前 Hub 已收到的状态），那条路必须过边界判断。
     *
     * 注意：重算成功会推进 `routeGeneration`，旧代次回执会被发布侧过滤掉 ——
     * 即"新路线一建立就不再处于偏航"。这是新路线的定义，**不是**"重算证明车已回路线"。
     */
    private fun applyYaw(
        tracker: NaviSourceTracker,
        obs: YawObservation,
        navigating: Boolean,
        fromCallback: Boolean,
    ) {
        val hub = hubInstance ?: return
        // Hub 的连接代次，不是 Bridge 自己的
        val hubGeneration = hub.currentConnectionGeneration()
        val decision = YawFeed.decide(
            eventSeq = obs.seq,
            lastSeq = lastYawSeq,
            eventGeneration = obs.generation,
            lastEventGeneration = lastYawGeneration,
            hubGeneration = hubGeneration,
            active = obs.active,
            navigating = navigating,
            fromCallback = fromCallback,
            eventMonoMs = obs.receivedMonoMs,
            routeBoundaryMonoMs = routeBoundaryMonoMs,
        )
        if (decision == YawFeed.Verdict.FOREIGN_GENERATION) return
        /*
         * 换过连接就重置序号空间：Hub 重连后 seq 从 1 重来，
         * 旧的 lastYawSeq 会让新事件全被判成重复（这条以前会一直丢事件）。
         */
        if (obs.generation != lastYawGeneration) {
            lastYawGeneration = obs.generation
            lastYawSeq = 0L
        }
        if (decision != YawFeed.Verdict.FEED) {
            // 重复/非导航/旧路线：也要记住序号，避免同一帧反复被"重新考虑"
            if (decision != YawFeed.Verdict.NOT_DECISIVE) lastYawSeq = maxOf(lastYawSeq, obs.seq)
            return
        }
        lastYawSeq = obs.seq
        tracker.updateOffRoute(obs.active == true, routeGeneration, obs.receivedWallMs)
    }

    /** 轮询兜底：补投 Hub 里已存在、但回调没送达（或 Bridge 启动较晚）的偏航状态。 */
    private fun feedYawFallback(tracker: NaviSourceTracker, navigating: Boolean) {
        val obs = hubInstance?.currentYaw() ?: return
        applyYaw(tracker, obs, navigating, fromCallback = false)
    }

    /** 偏航事件回调（binder 线程）：立即写入，不等轮询。 */
    private fun onYawEvent(generation: Long, obs: YawObservation) {
        synchronized(lock) {
            if (!started || generation != connectionGeneration) return
            val tracker = trackerInstance ?: return
            applyYaw(tracker, obs, snapshot?.navigating == true, fromCallback = true)
        }
    }

    /**
     * 消化新的区间测速帧。
     *
     * 归属按**原始接收时刻**算，不按"我读到的时刻"：
     * 重算边界附近的旧帧若用消费时刻包装，就会被当成新路线的新鲜观察。
     */
    private fun refreshZone(monoNow: Long) {
        val frame = hubInstance?.currentSpeedLimitZone() ?: return
        if (frame.seq == zoneSeq) return
        zoneSeq = frame.seq
        val hub = hubInstance ?: return
        if (frame.generation != hub.currentConnectionGeneration()) {
            zoneObs = null
            return
        }
        // 帧早于当前路线边界 → 属于旧路线，丢掉；区间段内约 1 帧/秒，等下一帧即可
        if (frame.receivedMonoMs < routeBoundaryMonoMs) {
            zoneObs = null
            return
        }
        zoneObs = SpeedLimitZone.of(frame.json)?.let { ZoneObs(it, routeGeneration, frame.receivedMonoMs) }
        if (zoneObs == null) Log.v(TAG, "区间测速帧无可信字段，忽略（seq=${frame.seq}）")
    }

    /**
     * 区间测速的**观察**载荷（7714 `route.observations.speed_limit_zone`）。
     *
     * 明确不做的三件事：
     * - 不填 `nSdiSection` / `nSdiBlockType`：该 model 没有这两个字段；
     * - 不发独立 SDI 流：车端对"区间限速"的 SDI 语义未核准；
     * - 不因保留旧值而延长有效期：超过 TTL 直接不给，宁可观察区少一项。
     */
    internal fun speedLimitZoneObservation(): org.json.JSONObject? {
        synchronized(lock) {
            if (!started) return null
            val body = org.json.JSONObject()
            var hasAidl = false
            /*
             * 主源：AIDL `SpeedLimitZoneInfoModel`。代次与 TTL 两个判据都不能少：
             * 换代后旧路线的区间限速自动失效；超 TTL 说明已经开过这个区间。
             */
            zoneObs?.takeIf { it.routeGeneration == routeGeneration }?.let { z ->
                val age = monoNow() - z.monoMs
                if (age in 0..ZONE_TTL_MS) {
                    val o = z.obs
                    o.speedLimitKph?.let { body.put("speed_limit_kph", it) }
                    o.averageSpeedKph?.let { body.put("average_kph", it) }
                    o.remainLengthM?.let { body.put("remain_m", it) }
                    o.averageStatus?.let { body.put("status_raw", it) }
                    body.put("age_ms", age)
                    body.put("source", "aidl")
                    hasAidl = true
                }
            }
            /*
             * 互补源：广播 2004（2026-11-28）。
             *
             * **一律带 `bc_` 前缀**：车端按 `speed_limit_kph` 读主源，
             * 广播值不会在它不知情的情况下顶替上去；这里只解决"能不能交叉核对"。
             * AIDL 缺失时本对象仍会存在（只有 bc_* 字段），页面据此能看出
             * "AIDL 没给、但广播在报"——这恰好是以前完全看不到的状态。
             */
            broadcastZone?.let { bc ->
                val age = monoNow() - bc.receivedMonoMs
                if (age in 0..BROADCAST_ZONE_TTL_MS) {
                    bc.speedLimitKph?.let { body.put("bc_speed_limit_kph", it) }
                    bc.averageSpeedKph?.let { body.put("bc_average_kph", it) }
                    bc.remainM?.let { body.put("bc_remain_m", it) }
                    body.put("bc_age_ms", age)
                    if (!hasAidl) body.put("source", "broadcast")
                }
            }
            if (body.length() == 0) return null
            // 状态语义未核准：写清"只能看"，避免有人拿 status_raw 当"区间开始/结束"
            body.put("status_semantics", "unverified")
            return org.json.JSONObject().apply { put("speed_limit_zone", body) }
        }
    }

    /**
     * 广播 2005 的观测载荷（7714 `route.observations.broadcast_highway`，2026-11-28）。
     *
     * 只观测：`type` 码表未标定（服务区/出口/收费站都没有实证映射），原样透传。
     * 车端不读这个键，加它只是让"广播明明在推、页面却空白"这种事能被查出来。
     */
    internal fun broadcastHighwayObservation(): org.json.JSONObject? {
        synchronized(lock) {
            if (!started) return null
            val hw = broadcastHighway ?: return null
            val age = monoNow() - hw.receivedMonoMs
            if (age !in 0..BROADCAST_HIGHWAY_TTL_MS) return null
            val body = org.json.JSONObject()
            hw.nextName?.let { body.put("next_name", it) }
            hw.nextDistM?.let { body.put("next_dist_m", it) }
            hw.nextType?.let { body.put("next_type_raw", it) }
            hw.next2Name?.let { body.put("next2_name", it) }
            hw.next2DistM?.let { body.put("next2_dist_m", it) }
            hw.next2Type?.let { body.put("next2_type_raw", it) }
            body.put("age_ms", age)
            body.put("type_semantics", "unverified")
            return org.json.JSONObject().apply { put("broadcast_highway", body) }
        }
    }

    /**
     * 引擎日志的引导线自车观测（7714 `route.observations.guide_line_ego`）。
     *
     * 只读 [EngineLogObservation]，**不持 Bridge 的 lock**：那边的数据由
     * EngineLogStore 自己的锁保护，这里锁的是 AIDL 状态，混用只会互相拖慢。
     * group 是地图车道组 ID、不是车道序号，所以只能观察。
     */
    internal fun engineGuideObservation(): org.json.JSONObject? =
        com.jixiexiaoge.drivingassist.tencentcar.logcat.EngineLogObservation.guideLineEgo()

    /**
     * 定位诊断观察项（吸附偏移 / 下一路口剩余）。
     *
     * 只读引擎日志快照，只进 `route.observations`；不碰控车字段、不进 7714。
     */
    internal fun positionDiagnosisObservation(): org.json.JSONObject? =
        com.jixiexiaoge.drivingassist.tencentcar.logcat.EngineLogObservation.positionDiagnosis()

    /**
     * HD 变道段观察项（`HdNaviDataManager: Switch:`）。
     *
     * 只进 `route.observations`；**绝不能**映射到 `current_lane` / `off_route` /
     * `crossroad.distance_m` / 任何变道指令 —— 语义都不同，见方案 §5.2 红线表。
     */
    internal fun switchLaneObservation(): org.json.JSONObject? =
        com.jixiexiaoge.drivingassist.tencentcar.logcat.EngineLogObservation.switchLane()

    /**
     * 车道匹配工作态观察项（`onLaneMatchResultUpdate`，2026-11-28）。
     *
     * 只进 `route.observations`。**红线**：`is_changing_lane` 不能映射成 `off_route`，
     * 也不能作为变道/撤引导的判据 —— 它是"引擎认为正在变道"，不是"车不在路线上"。
     */
    internal fun laneMatchUpdateObservation(): org.json.JSONObject? =
        com.jixiexiaoge.drivingassist.tencentcar.logcat.EngineLogObservation.laneMatchUpdate()

    /**
     * 引擎上下文观察项（隧道/室内 + 纵向加速度 + 路线进度，2026-11-28）。
     *
     * 只进 `route.observations`；三块各自带 `age_ms`，不进 `vehicle.*`、不进控车。
     */
    internal fun engineContextObservation(): org.json.JSONObject? =
        com.jixiexiaoge.drivingassist.tencentcar.logcat.EngineLogObservation.engineContext()

    /**
     * 隧道/匝道观察项（AIDL 回调 12 `EntranceAndExitModel`，2026-11-28）。
     *
     * `type=0 隧道 / 1 匝道`、`action=0 进 / 1 出`（反编译 bean 常量）。
     * 只进 `route.observations`：它能解释"为什么这几百米定位变差"，但**不能**
     * 拿来改限速或下发任何控制。
     */
    internal fun entranceExitObservation(): org.json.JSONObject? {
        val event = hubInstance?.currentEntranceExit() ?: return null
        val age = monoNow() - event.monoMs
        if (age !in 0..ENTRANCE_EXIT_TTL_MS) return null
        val body = entranceExitBody(event.type, event.action, age) ?: return null
        return org.json.JSONObject().apply { put("entrance_exit", body) }
    }

    /**
     * 回调 12 的码 → 观察载荷（纯函数，便于单测）。
     *
     * 码值来自反编译 bean：`type 0=隧道 / 1=匝道`、`action 0=进 / 1=出`。
     * 两个字段都认不出来时返回 null —— 一份只有未知码的事件没有观察价值。
     */
    internal fun entranceExitBody(type: Int?, action: Int?, ageMs: Long): org.json.JSONObject? {
        val scene = when (type) {
            ENTRANCE_TYPE_TUNNEL -> "tunnel"
            ENTRANCE_TYPE_RAMP -> "ramp"
            else -> null
        }
        val act = when (action) {
            ENTRANCE_ACTION_ENTER -> "enter"
            ENTRANCE_ACTION_EXIT -> "exit"
            else -> null
        }
        if (scene == null && act == null) return null
        return org.json.JSONObject().apply {
            scene?.let { put("scene", it) }
            act?.let { put("action", it) }
            type?.let { put("type_raw", it) }
            action?.let { put("action_raw", it) }
            put("age_ms", ageMs)
            put("semantics", "unverified_observation_only")
        }
    }

    private fun feedTracker(tracker: NaviSourceTracker, snap: TencentNaviSnapshot, monoNow: Long) {
        // 定位：本地 3 秒窗口 + 上游时间不得明显陈旧
        val wallNow = System.currentTimeMillis()
        val lat = snap.latitude
        val lon = snap.longitude
        if (positionUsable(snap, monoNow, wallNow) && lat != null && lon != null) {
            tracker.updatePosition(
                NaviPositionSample(
                    latitude = lat,
                    longitude = lon,
                    speedKph = snap.speedKph,
                    headingDeg = snap.headingDeg,
                    receivedAtMs = snap.locationAtMs,
                    /*
                     * 道路名**跟着引导走**，不跟着定位走。
                     * 以前每次定位更新都把 roadName 一起写进去，等于用定位的时间给旧路名续期。
                     */
                    roadName = if (snap.navigating == true && snap.guideFreshAt(monoNow, GUIDE_TTL_MS) &&
                        snap.guideMonoMs >= guideBoundaryMonoMs
                    ) {
                        snap.roadName.orEmpty()
                    } else {
                        ""
                    },
                ),
                // 只在**确实有道路匹配证据**时声明匹配：
                // 17 的 locationMatch 带 rawLinkId，才算匹配上；48 只是定位本身。
                mapMatched = hubInstance?.currentMatchedLinkId()?.let { it > 0 } == true,
            )
        } else {
            /*
             * 只要"这一组位置"不再整体有效（缺坐标 / 源时间过旧 / 本地过期）就撤。
             * 以前只处理"本地过期"，于是"源时间很旧但刚好又收到一次"会把旧坐标继续挂着。
             */
            tracker.clearPosition()
        }

        /*
         * 灯态（2026-11-28）：`NaviSourceTracker.updateSignalFrame()` 一直存在、
         * `NaviStreamManager` 也早就写好"按收到至今扣减倒计时"的发布逻辑，
         * 但**全项目零调用** —— 腾讯模式下 `traffic_signal` 永远是空的。
         *
         * 放在冲突判断之前：引导冲突说的是"两份引导不属于同一路线"，
         * 灯态是另一条通道的事实，不该被连坐撤销。
         */
        feedSignal(tracker, snap, monoNow)

        val guideFresh = snap.guideFreshAt(monoNow, GUIDE_TTL_MS)
        // 引导还必须属于当前路线：换代前取到的缓存不能贴上新代次
        val guideBelongs = snap.guideMonoMs >= guideBoundaryMonoMs
        if (snap.guideStatus == GuideStatus.CONFLICT) {
            /*
             * 冲突：两份引导不属于同一条路线，无法确认哪份是对的。
             * **明确撤销**控制类数据（不是靠"guide 为 null"顺带失效），
             * 但保留真实导航状态 —— 引导不可用 ≠ 导航结束。
             */
            tracker.invalidate("guidance_current", "guidance_next", "route", "road_limit", "navigation_status")
            return
        }
        if (snap.navigating == true && snap.guideStatus == GuideStatus.AVAILABLE && guideFresh && guideBelongs) {
            val remain = snap.remainDistanceM
            val remainTime = snap.remainTimeSec
            if (remain != null && remainTime != null) {
                /*
                 * 总里程：优先用广播 2002 的 `rg_on_total_distance`（2026-11-28）。
                 *
                 * 以前这里恒 `null`，理由写的是"腾讯没有可信总里程"—— 实测不成立：
                 * 广播一直在发，只是从没读过。仍然要过两道闸：
                 * 1. 新鲜（[GUIDE_TTL_MS]）且不早于当前路线边界；
                 * 2. **总 ≥ 剩余**（[totalDistanceOf]），否则两个数不是同一趟行程。
                 */
                val bcTotal = broadcastGuide?.takeIf {
                    monoNow - it.receivedMonoMs in 0..GUIDE_TTL_MS &&
                        it.receivedMonoMs >= guideBoundaryMonoMs
                }?.totalDistanceM
                tracker.updateRoute(
                    AmapRouteSource(
                        remainingDistanceM = remain,
                        remainingTimeSec = remainTime,
                        totalDistanceM = totalDistanceOf(bcTotal, remain),
                        routeGeneration = snap.routeGeneration,
                        receivedAtMs = snap.guideAtMs,
                    ),
                )
            } else {
                tracker.invalidate("route")
            }
            // 字段级撤销：新帧没有限速**不代表沿用旧的**
            val limit = snap.roadLimitKph
            if (limit != null) {
                tracker.updateRoadSpeedLimit(limit, snap.routeGeneration, snap.guideAtMs)
            } else {
                tracker.invalidate("road_limit")
            }
            // 腾讯 NavRoadGrade (0=高速, 1=城市快速路 -> Carrot 1; 2/3/4/6/8/9/10 -> Carrot 8)
            val mappedRoadType = tencentRoadClassToAmapRoadType(snap.roadClassRaw)
            if (mappedRoadType != null) {
                tracker.updateRoadCategory(mappedRoadType, snap.routeGeneration, snap.guideAtMs)
            } else {
                tracker.invalidate("road_category")
            }
            if (snap.turnCode != null && snap.turnDistanceM != null) {
                tracker.update("guidance_current", nowMs = snap.guideAtMs)
            } else {
                tracker.invalidate("guidance_current")
            }
            /*
             * `guidance_next` 独立判（2026-11-28）。
             *
             * 以前它只跟着 guidance_current 一起被撤销、**从来没有被更新过** ——
             * 车端下一段永远是空的。现在按 `closeIntersection*` 自己判：
             * 两个路口离得远时腾讯不给这组字段，那就撤销（而不是拿上一段顶替）。
             */
            if (snap.nextTurnCode != null && snap.nextTurnDistanceM != null) {
                tracker.update("guidance_next", nowMs = snap.guideAtMs)
            } else {
                tracker.invalidate("guidance_next")
            }
            tracker.update("navigation_status", nowMs = snap.guideAtMs)
        } else {
            /*
             * 明确的"非导航"**或**引导已过期：撤掉控制类数据。
             * 入口停止更新不等于最后一份已失效 —— 接收器那边的 TTL 比我们宽，
             * 不能让它替我们续命。
             */
            tracker.invalidate("guidance_current", "guidance_next", "route", "road_limit", "road_category", "navigation_status")
        }
        feedBroadcastSection(tracker, snap, monoNow)
    }

    /**
     * push74（`AidlLights`）→ `traffic_signal`（2026-11-28）。
     *
     * 三道闸：导航中、帧在 [LIGHT_TTL_MS] 内、**同一条路线**（由 tracker 的
     * `acceptControlReceipt` 用 routeGeneration + `ui_route_changed` 边界再查一遍）。
     *
     * 撤销（`value = null`）也要**每次都送**：`updateSignalFrame` 的撤销分支刻意
     * 不受"receipt 必须前进"约束（灯帧 receipt 是回拨过的事件时刻），否则停更之后
     * 那条撤销会被静默丢弃，车端把上一帧的相位一直显示到发布 TTL 到期。
     */
    private fun feedSignal(tracker: NaviSourceTracker, snap: TencentNaviSnapshot, monoNow: Long) {
        val event = hubInstance?.currentLightEvent()
        val fresh = event != null && monoNow - event.monoMs in 0..LIGHT_TTL_MS
        val data = if (snap.navigating == true && fresh) {
            com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlLights
                .toTrafficSignalData(event!!.json)
        } else {
            null
        }
        // 没有灯帧时用引导时刻作 receipt：撤销不看它，但保持参数可解释
        tracker.updateSignalFrame(data, snap.routeGeneration, event?.atMs ?: snap.guideAtMs)
    }

    /**
     * 广播 2004 → `speed.section`（2026-11-28）。
     *
     * ## 为什么这条路是"直接可接"
     *
     * AIDL 的 `SpeedLimitZoneInfoModel` 里 `averageSpeedStatus` 枚举没标定，所以以前只能放
     * `observations` 里看；而广播 2004 的 `rg_on_speed_zone_camera` 是**明确的布尔**
     * （`true` = 在区间内、`false` = 已退出）—— 这就是 `AmapSectionSource.authoritative`
     * 想要的那个"真实区间事件"，不需要猜任何枚举。
     *
     * ## 三道闸（缺一不可）
     *
     * 1. 导航中 —— 非导航时不产生区间事实；
     * 2. 帧新鲜（[BROADCAST_ZONE_TTL_MS]）且**不早于当前路线边界**（换代前的 2004 属于旧路线）；
     * 3. 限速 1..300、剩余 ≥1 —— 与 [NaviSourceTracker.updateSection] 的校验同口径。
     *
     * 不满足时**只在曾经喂过的情况下**发一次撤销：每拍都发会让 `section` 的时间戳一直刷新，
     * 页面看到的是"刚更新但没值"，排障时会误判成采集异常。
     */
    private fun feedBroadcastSection(tracker: NaviSourceTracker, snap: TencentNaviSnapshot, monoNow: Long) {
        val zone = broadcastZone?.takeIf {
            snap.navigating == true &&
                monoNow - it.receivedMonoMs in 0..BROADCAST_ZONE_TTL_MS &&
                it.receivedMonoMs >= routeBoundaryMonoMs &&
                it.speedLimitKph != null && (it.remainM ?: 0) >= 1
        }
        if (zone != null) {
            tracker.updateSection(
                remainingM = zone.remainM?.toDouble(),
                averageKph = zone.averageSpeedKph?.toDouble(),
                // 2004 不给百分比进度；填 null 让车端按"未知"处理，别拿 0 冒充
                progress = null,
                nowMs = zone.receivedAtMs,
                speedLimitKph = zone.speedLimitKph,
                routeGeneration = snap.routeGeneration,
                authoritative = true,
            )
            sectionFed = true
        } else if (sectionFed) {
            tracker.updateSection(
                remainingM = null, averageKph = null, progress = null,
                nowMs = System.currentTimeMillis(),
                routeGeneration = snap.routeGeneration,
                authoritative = true,
            )
            sectionFed = false
        }
    }

    /** 一次判定的结构化结果；发布器与页面诊断共用。 */
    private data class PublishVerdict(
        val verdict: String,
        val reason: String,
        val positionUsable: Boolean,
        val positionReason: String,
        val guidanceUsable: Boolean,
        val guidanceReason: String,
        val rawTurnCode: Int?,
        val mappedTurnCode: Int?,
        val mappingStatus: String,
        /** 当前动作本身能否作为可执行动作发布（与定位/引导能力分开） */
        val actionUsable: Boolean,
        val actionReason: String,
    )

    /**
     * 无副作用的准入判定：**publish 与诊断共用同一份**，避免"页面说可发、实际被撤"。
     *
     * active 由调用方给（发布器看轮询/广播健康，诊断看导航态），其余条件一致。
     */
    private fun evaluate(snap: TencentNaviSnapshot, mono: Long, wall: Long, active: Boolean): PublishVerdict {
        val pos = checkPosition(snap, mono, wall)
        val guidanceUsable = snap.navigating == true &&
            snap.guideStatus == GuideStatus.AVAILABLE &&
            snap.guideFreshAt(mono, GUIDE_TTL_MS) &&
            snap.guideMonoMs >= guideBoundaryMonoMs
        val guidanceReason = when {
            snap.guideStatus == GuideStatus.CONFLICT -> "guide_conflict"
            snap.navigating != true -> "not_navigating"
            snap.guideStatus != GuideStatus.AVAILABLE -> "guide_unavailable"
            !snap.guideFreshAt(mono, GUIDE_TTL_MS) -> "guide_expired"
            snap.guideMonoMs < guideBoundaryMonoMs -> "guide_before_route_boundary"
            else -> ""
        }
        val rawTurn = snap.rawTurnCode
        val mapped = snap.turnCode
        val mappingStatus = when {
            rawTurn == null -> "absent"
            mapped != null -> "mapped"
            else -> "unmapped"
        }
        /*
         * 动作资格独立判定：未映射的转向码只撤销"动作"这一项，
         * 位置/行程摘要/限速不受连坐。
         */
        val actionReason = when {
            rawTurn == null -> "turn_absent"
            mapped == null -> "turn_unmapped"
            snap.turnDistanceM == null -> "distance_missing"
            else -> ""
        }
        val verdict = when {
            !active -> "withdrawn"
            snap.guideStatus == GuideStatus.CONFLICT -> "withdrawn"
            !pos.writable -> "degraded"
            !guidanceUsable -> "degraded"
            else -> "ok"
        }
        val reason = when {
            !active -> "not_navigating"
            snap.guideStatus == GuideStatus.CONFLICT -> "guide_conflict"
            !pos.writable -> pos.reason
            guidanceReason.isNotEmpty() -> guidanceReason
            else -> ""
        }
        return PublishVerdict(
            verdict = verdict,
            reason = reason,
            positionUsable = pos.writable,
            positionReason = pos.reason,
            guidanceUsable = guidanceUsable,
            guidanceReason = guidanceReason,
            rawTurnCode = rawTurn,
            mappedTurnCode = mapped,
            mappingStatus = mappingStatus,
            actionUsable = actionReason.isEmpty(),
            actionReason = actionReason,
        )
    }

    /**
     * 发布判定摘要（页面只渲染，不解释）。
     *
     * 带 `decisionMonoMs`：页面据此判断"判定本身是否过期"——
     * 轮询停了以后旧 ok 不能继续显示成可发布。
     */
    private fun publishDecision(snap: TencentNaviSnapshot, mono: Long, active: Boolean) {
        val wall = System.currentTimeMillis()
        val v = evaluate(snap, mono, wall, active)
        val guideAge = if (snap.guideMonoMs > 0) mono - snap.guideMonoMs else -1
        val locAge = if (snap.locationMonoMs > 0) mono - snap.locationMonoMs else -1
        val measuredAge = if (snap.locationMeasuredMonoMs > 0) mono - snap.locationMeasuredMonoMs else -1
        val json = "{\"verdict\":\"${v.verdict}\",\"reason\":\"${v.reason}\"," +
            "\"guideStatus\":\"${snap.guideStatus.name}\",\"guideAgeMs\":$guideAge," +
            "\"locationAgeMs\":$locAge,\"measuredAgeMs\":$measuredAge," +
            "\"sourceTimeAgeMs\":${snap.locationSourceTimeMs?.let { wall - it } ?: -1}," +
            "\"positionUsable\":${v.positionUsable},\"positionReason\":\"${v.positionReason}\"," +
            "\"guidanceUsable\":${v.guidanceUsable},\"guidanceReason\":\"${v.guidanceReason}\"," +
            "\"rawTurnCode\":${v.rawTurnCode ?: -1},\"mappedTurnCode\":${v.mappedTurnCode ?: -1}," +
            "\"mappingStatus\":\"${v.mappingStatus}\"," +
            "\"actionUsable\":${v.actionUsable},\"actionReason\":\"${v.actionReason}\"," +
            "\"active\":$active,\"decisionMonoMs\":$mono," +
            "\"routeGeneration\":$routeGeneration,\"connectionGeneration\":$connectionGeneration}"
        hubInstance?.putExtra("publishDecision", json)
    }

    /** 快照 → 发布器认识的字段对象（独立实例，绝不写全局 CarrotManFields）。 */
    /*
     * `szFarDirName`（guidance_next 的近方向）**故意保持为空**。
     *
     * 实测 2026-11-23 17:57 全程 1400 帧 code4：
     * - `nextIntersectionNextRoadName` 不存在（0 帧）；
     * - `closeIntersectionNextRoadName` 只有 188 帧非空，且值是 "夏蓉街  秋枫街"
     *   这种**路口两端路名对**（双空格分隔），不是"再下一段路名"。
     * 直接填进去会让车端把同一路口的另一端画成下一段方向 —— 宁可空着。
     */
    private fun TencentNaviSnapshot.toFields(active: Boolean): CarrotManFields {
        val laneObs = laneObs(active, monoNow())
        return CarrotManFields(
        isNavigating = active,
        noaRouteGeneration = routeGeneration,
        nTBTDist = turnDistanceM ?: -1,
        nTBTTurnType = turnCode ?: -1,
        szTBTMainText = nearDirection.orEmpty(),
        /*
         * 紧邻下一段（2026-11-28）。`szTBTMainTextNext` 保持空串：
         * `closeIntersectionNextRoadName` 实测是"路口两端路名对"（"夏蓉街  秋枫街"），
         * 填进去会让车端把同一路口的另一端画成下一段方向 —— 见 [toFields] 顶部注释。
         * 转向与距离则没有这个歧义（它们是路口自己的属性）。
         */
        nTBTTurnTypeNext = nextTurnCode ?: -1,
        nTBTDistNext = nextTurnDistanceM ?: -1,
        szNearDirName = nearDirection.orEmpty(),
        szPosRoadName = roadName.orEmpty(),
        nGoPosDist = remainDistanceM ?: 0,
        nGoPosTime = remainTimeSec ?: 0,
        nRoadLimitSpeed = roadLimitKph ?: 0,
        latitude = latitude ?: 0.0,
        longitude = longitude ?: 0.0,
        heading = headingDeg ?: 0.0,
        // 7000 载荷的 gps_speed 约定是 m/s（与 VehicleData 的 km/h 不同），这里是唯一换算点
        gps_speed = speedKph?.div(3.6) ?: 0.0,
        // 车道：AIDL 车道组优先（与 turn_info/available 一一对应），缺失时才用日志数量
        tencentLaneCount = laneObs.count,
        tencentLaneCurrent = laneObs.current,
        tencentLaneVisible = laneObs.visible,
        tencentLaneRecommended = laneObs.recommended,
        tencentLaneAvailable = laneObs.available,
        )
    }

    /** 一趟车道观测的归并结果（AIDL 结构 + 日志数量/自车位置的仲裁）。 */
    private data class LaneObs(
        val count: Int,
        val current: Int,
        val visible: Boolean,
        val recommended: List<Boolean>,
        val available: List<Boolean?>,
    )

    /**
     * 车道数量与自车位置的**仲裁**。
     *
     * - 数量：AIDL 车道组长度优先（turn_info/available 必须与它等长），日志只作兜底；
     * - 自车位置：只有日志给 laneNum 时才有值，且必须 ≤ 数量；
     * - 推荐/可驶入：只来自 AIDL（`recommend` + `flag=='a'`），日志没有逐车道信息。
     * - 可见性：导航中 + 任一来源新鲜；AIDL 事件过期但日志仍在报时，仍算"可见"。
     */
    private fun laneObs(active: Boolean, monoNow: Long): LaneObs {
        val lane = laneSnapshot()
        val log = logLaneObs(monoNow)
        // 仲裁规则在 LaneArbitration 里（纯函数、可单测），这里只负责取数
        val r = LaneArbitration.of(
            aidlCount = lane?.items?.size ?: 0,
            aidlRecommended = lane?.items?.map { it.recommended } ?: emptyList(),
            /*
             * 可通行只看 enterability，**不看推荐**：
             * 以前用 `enterableRecommended`（推荐 && 允许），把"没推荐"和"不允许"混成 false，
             * 车端会读成"这条道不能走"。未知必须保持 null。
             *
             * 2026-11-25 新增 SPECIAL（flag=1 特殊车道）：它**不是**"不可驶入"，
             * 但它也不是普通行驶道 —— 车端只认 true/false，所以这里给 null（未知），
             * 而不是 false。给 false 会变成"明确禁行"，比不知道更糟。
             */
            /*
             * 2026-11-26 决策 3：可变车道（property='g' / arrow='!'）**仍下发 true**。
             *
             * 理由是"可变"在这个字段上的语义就是"可驶入，但可能按时段/信号变化"，
             * 与车端 `available` 的口径一致；"可变"只体现在车道卡琥珀色 + "可变"字样。
             * 是否把它排除出自动变道目标，属于策略层另案评估，不在这里改语义。
             *
             * flag='b' 在模型层已并入 ALLOWED，因此这里自动下发 true（决策 2）。
             */
            aidlAvailable = lane?.items?.map {
                when (it.enterability) {
                    LaneEnterability.ALLOWED -> true as Boolean?
                    LaneEnterability.BLOCKED -> false as Boolean?
                    LaneEnterability.SPECIAL, LaneEnterability.UNKNOWN -> null
                }
            } ?: emptyList(),
            logCount = log?.count,
            logCurrent = log?.current,
            navigating = active,
            // laneNum 的基准（左起第几个 / 1-based?）没有独立证据 → 默认不下发自车位置
            laneCurrentCalibrated = LANE_CURRENT_CALIBRATED,
        )
        return LaneObs(r.count, r.current, r.visible, r.recommended, r.available)
    }

    /**
     * 日志侧车道观测（`dumpLaneSummary`）。
     *
     * AIDL 的 LineInfoModel 是**事件驱动**的（一个路口常常只推一帧），
     * 日志则持续在报 laneCount / laneNum。两者一个给结构、一个给数量与自车位置。
     */
    private data class LogLaneObs(
        val count: Int,
        /** 1-based 自车车道；null = 该帧没给或超出范围 */
        val current: Int?,
        /** 结构化完整（未被截断） */
        val complete: Boolean,
    )

    private fun logLaneObs(monoNow: Long): LogLaneObs? {
        val snap = runCatching {
            EngineLogProbe.instance()?.store?.latestSnapshotByKind()?.get("dumpLaneSummary")
        }.getOrNull() ?: return null
        if (snap.monoMs <= 0 || monoNow - snap.monoMs !in 0..LOG_LANE_TTL_MS) return null
        val count = snap.fields["laneCount"]?.toIntOrNull()?.takeIf { it in 1..12 } ?: return null
        // 与 count 不同帧/串位时作废：laneNum > laneCount 一定不是同一份观测
        val current = snap.fields["laneNum"]?.toIntOrNull()?.takeIf { it in 1..count }
        return LogLaneObs(count, current, snap.complete)
    }

    private fun monoNow(): Long = System.nanoTime() / 1_000_000

    private const val STATE_NAVIGATING = 1

    /** 实车出现过的**已知**状态：0 规划 / 1 导航 / 3 巡航。其余（含 -1）一律未知 */
    private val KNOWN_STATES = setOf(0, 1, 3)

    private const val LAST_FAILED = Int.MIN_VALUE

    /** 日志车道观测的有效期：路口段约 1~3 秒一条，5 秒足够且不会拿几十秒前的数量 */
    private const val LOG_LANE_TTL_MS = 5_000L

    /**
     * 区间测速观测的有效期。
     *
     * 实测区间段内约 1 帧/秒（192 帧 / 约 3 分钟），8 秒足够吸收抖动；
     * 一出区间就停帧，8 秒后自然消失，不会挂着一个已经开过去的路段。
     */
    private const val ZONE_TTL_MS = 8_000L

    /**
     * 广播 2004 观测的有效期（2026-11-28）。
     *
     * 2004 的推送节拍没有实测样本（只有它的字段表），所以给 10 秒：
     * 比 AIDL 的 8 秒宽一档，避免"广播本来就更稀疏"被误判成过期。
     * 拿到真实 2004 帧间隔后按实测重定。
     */
    private const val BROADCAST_ZONE_TTL_MS = 10_000L

    /**
     * 广播 2005 观测的有效期。
     *
     * 2005 只在"进出高速/换下一个出口"时推，属**事件驱动**，给 60 秒；
     * 出现 `rg_on_high_way=false` 时走 [retractBroadcastHighway] 立即撤，不等 TTL。
     */
    private const val BROADCAST_HIGHWAY_TTL_MS = 60_000L

    /**
     * 灯态（push74）的有效期。
     *
     * 实测 1Hz 推送；3 秒 = 允许丢两帧。超过就撤销 —— 灯态是"此刻的事实"，
     * 拿一份 10 秒前的绿灯继续倒计时，比显示"没有灯态"危险得多。
     */
    private const val LIGHT_TTL_MS = 3_000L

    /** 隧道/匝道事件的有效期：进出是低频事件，15 秒足够覆盖一次完整通过。 */
    private const val ENTRANCE_EXIT_TTL_MS = 15_000L

    /** 反编译 `EntranceAndExitModel` 常量（`guide/EntranceAndExitModel.java`）。 */
    private const val ENTRANCE_ACTION_ENTER = 0
    private const val ENTRANCE_ACTION_EXIT = 1
    private const val ENTRANCE_TYPE_TUNNEL = 0
    private const val ENTRANCE_TYPE_RAMP = 1

    /**
     * 日志 `laneNum` 的基准是否已标定。
     *
     * 目前**没有**独立证据能证明它是"左起第 N 条"（也可能是 0-based，或含应急车道），
     * 所以 `current_lane` 一律 -1。等抓到"日志 laneNum + 路口实际车道画面"能对齐的样本再置 true。
     * 车道卡片（5 号格）是本地预览，仍会用 laneNum 画车，并标注为推测。
     */
    private const val LANE_CURRENT_CALIBRATED = false

    /**
     * 腾讯 NavRoadGrade（`guide.roadClass`）→ 兼容 `AmapRoadCategorySource` 的 roadType。
     * - 腾讯 `0`（高速）/ `1`（城市快速路）→ `0`（`carrotCategory() == 1`，高速/快速路）
     * - 腾讯 `2/3/4/6/8/9/10`（国/省/县/乡/其他/九级/轮渡）→ `1`（`carrotCategory() == 8`，普通道路）
     */
    internal fun tencentRoadClassToAmapRoadType(roadClassRaw: Int?): Int? = when (roadClassRaw) {
        0, 1 -> 0
        2, 3, 4, 6, 8, 9, 10 -> 1
        else -> null
    }
}
