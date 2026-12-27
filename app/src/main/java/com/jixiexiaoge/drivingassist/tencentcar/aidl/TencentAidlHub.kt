package com.jixiexiaoge.drivingassist.tencentcar.aidl

import android.util.Log
import com.jixiexiaoge.drivingassist.tencentcar.LaneSymbolCrossCheck
import com.jixiexiaoge.drivingassist.tencentcar.TencentCodes
import com.jixiexiaoge.drivingassist.tencentcar.TencentLaneIconParser

/**
 * AIDL 观测的**唯一共享点**：轮询线程写、binder 回调线程写、HTTP 线程读。
 *
 * 纪律：
 * - 所有跨线程状态都是 `@Volatile` 的不可变值（整包替换），不共享可变集合；
 * - 录制走 [TencentAidlLog]（内部加锁），这里不自己维护队列；
 * - 这里**不碰任何业务字段**（carrotManFields / NaviSources / 7714 一律不写）。
 *
 * 数据分三类，页面也按这三类展示：
 * 1. **拉取**（poll）：39 状态 / 42 路况 / 48 定位 / 49 引导；
 * 2. **异步拉取**（pull）：24 车道 / 61 灯态列表 / 91 路况段 / 56 备选路线 / 37 途经点；
 * 3. **推送**（push）：17 个 `ICommonStateListener` 回调，其中 73/74 单独成卡。
 */
internal enum class LaneEventKind { SHOW, HIDE }

/**
 * 一条车道事件。**不可变整体替换**：JSON、接收时刻、单调时刻、序号永远同一拍，
 * 不会出现"读到新 JSON 配旧时间"的错位。
 */
internal data class AidlLaneEvent(
    val seq: Long,
    val kind: LaneEventKind,
    val json: String,
    val atMs: Long,
    val monoMs: Long,
    val connectionGeneration: Long = 0L,
    /**
     * 这条车道图是不是**偏航重算之后**重建的（2026-11-27）。
     *
     * 实测：每次 YawEventModel（2/3 成对）完成后 ≤1s 必跟一条 LineInfoModel 更新，
     * 即偏航重算会重建车道图。打上标记是为了区分"常规引导"与"偏航重建"的瞬时状态，
     * 避免把重算后的一帧误读成稳定推荐。
     */
    val afterYaw: Boolean = false,
)

/**
 * 一次"推荐车道"快照（2026-11-27）。
 *
 * 把两个不同源的读数配在一起：
 * - `recommend` 位串来自 LineInfoModel 推送（知道"推荐第几条"）；
 * - 路口距离来自 code4 推送（知道"当时距路口多远"）。
 *
 * 两者是**不同回调、不同拍**，只能按 `monoMs` 近邻配对，不能假设同帧。
 * 配对时差超过 [WEAK_PAIR_MS] 标 `weak=true`，只作标定参考、不进结论。
 */
internal data class AidlRecommendation(
    val seq: Long,
    val atMs: Long,
    val monoMs: Long,
    val generation: Long,
    /** 推荐车道序号（1-based）+ 该车道的 arrow 语义；未标定的 meaning 为 null */
    val lanes: List<TencentCodes.ArrowLane>,
    val recommendRaw: String,
    val arrowRaw: String,
    /** code4 最近邻路口距离（米）；null = 没配到 */
    val intersectionDistanceM: Int?,
    val intersectionType: Int?,
    /** 配对时差（ms）；null = 没配到 */
    val pairDeltaMs: Long?,
    val weakPair: Boolean,
    val afterYaw: Boolean,
) {
    companion object {
        /** 配对时差上限：超过它就不是"同一次事件"了。 */
        const val WEAK_PAIR_MS = 2_000L
        /** 配对可用上限：比它更远直接判"没配到"。 */
        const val MATCH_WINDOW_MS = 10_000L
    }
}

/** 一次轮询的原始输入，交给业务层做标准化（Hub 只负责观测，不做业务解释）。 */
internal data class AidlPollInput(
    val state: Int?,
    /** 引导 JSON 可能是缓存值，[guideAtMs] 是它**真正取到**的时刻（0 = 从未取到） */
    val guideJson: String?,
    val guideAtMs: Long,
    val conditionJson: String?,
    val locationJson: String?,
    val locationAtMs: Long,
    val receivedAtMs: Long,
    /** 本拍单调时钟（ms）。有效期判断一律用它，避免系统校时把数据"续命"。 */
    val monoMs: Long,
    /** 引导真正取到的单调时刻；缓存不推进 */
    val guideMonoMs: Long,
    /** 定位真正取到的单调时刻 */
    val locationMonoMs: Long,
    /** 同一次测量的首次接收时刻（单调）；48.time 不变时不推进 */
    val locationMeasuredMonoMs: Long = 0L,
    /** 实时引导推送（回调 4）原文；比 5 秒轮询的 49 更新 */
    val pushedGuideJson: String? = null,
    val pushedGuideAtMs: Long = 0L,
    val pushedGuideMonoMs: Long = 0L,
    /**
     * 最近一次车道事件（SHOW/HIDE）及其序号。
     *
     * 序号由 Hub 在**真正收到回调时**产生，Bridge 只消费未处理过的序号 ——
     * 轮询、页面读取都不能制造新事件。
     */
    val laneEvent: AidlLaneEvent? = null,
    /** code65 `NaviDirectionModel` 原文与接收单调时刻（0 = 本拍没有新鲜值） */
    val naviDirectionJson: String? = null,
    val naviDirectionMonoMs: Long = 0L,
    val connectionGeneration: Long = 0L,
)

// 当前事实与诊断序列化保持同一Hub，避免拆分路线/连接提交的单锁边界。
@Suppress("LargeClass")
internal class TencentAidlHub(val log: TencentAidlLog = TencentAidlLog()) {

    /**
     * 业务订阅口：每完成一次轮询回调一次。
     *
     * 为什么挂在 Hub 上而不是让业务自己轮询：轮询线程只有一个，业务再轮询会重复 transact；
     * 而且 Hub 是**观测**，业务是**消费者**，方向只能是 Hub → 业务，不能反过来。
     * 回调在轮询线程执行，订阅方必须自己保证轻量（本项目的 Bridge 只做解析+赋值）。
     */
    @Volatile var onPoll: ((AidlPollInput) -> Unit)? = null
    @Volatile var onConnectionLost: (() -> Unit)? = null

    /** 明确的偏航事件（START/END）即时回调；ERROR/INVALID 不触发。 */
    @Volatile var onYawEvent: ((YawObservation) -> Unit)? = null
    @Volatile private var connectionGeneration = 0L

    fun currentConnectionGeneration(): Long = connectionGeneration

    @Synchronized
    fun setConnectionGeneration(generation: Long) {
        connectionGeneration = generation
        // 换连接 = 旧需求与旧指纹失效：新连接第一拍就插一次 86 是白打 binder
        guidanceDemandVersion = 0L
        guidanceConsumedVersion = 0L
        lastIntersectionFingerprint = null
        /*
         * 重连后必须清掉**样本**与**推荐事件**（2026-11-27）。
         *
         * 否则页面会显示上一代连接的车道图/推荐位 —— 那份数据对应的可能是完全不同的位置。
         * 但 `symbolCounts`（字符频次）**故意保留**：它是跨路的标定资产，
         * 重连时清掉等于每次断线都从零开始攒，永远凑不够样本。
         */
        synchronized(symbolLock) { symbolSamples = emptyMap() }
        recommendation = null
        code4IntersectionDistanceM = null
        code4IntersectionType = null
        code4MonoMs = 0L
    }

    /**
     * 路由/选路事件（业务码 47 计算完成 / 48 选定方案）。
     *
     * 只做通知，**不在回调线程里发请求** —— Binder 回调里递归 transact 会和腾讯的
     * 回调线程互相等待。消费方置一个 pending 标记，由轮询线程发一次有界请求。
     */
    @Volatile var onRouteEvent: ((Int) -> Unit)? = null

    /**
     * 选路事件的**业务**订阅（与 [onRouteEvent] 分开）。
     *
     * 之前两者共用一个槽：Client 先注册（触发 56 请求），Bridge 后注册就被覆盖，
     * 结果「选路换代清场」从来没生效过。两个消费者必须各占一个槽。
     */
    @Volatile var onRouteChanged: ((Int) -> Unit)? = null

    /**
     * 车道事件到达时**立即**通知业务（binder 回调线程）。
     *
     * 之前只在下一轮 poll 里被消费：HIDE 要等最多 1 秒才生效，期间旧图还是"当前图"。
     * 回调里只做赋值与撤销（有界的 Map 操作），不解析大对象、不发 binder 请求。
     */
    @Volatile var onLaneEvent: ((AidlLaneEvent) -> Unit)? = null

    /** 一条回调的当前状态（同一个 code 只保留最新一条 + 累计次数）。 */
    internal data class CallbackState(
        val code: Int,
        /** 事务 9 的业务码（73/74）；其它 -1 */
        val arg: Int = -1,
        val atMs: Long,
        val json: String,
        val summary: String,
        val count: Long,
    )

    @Volatile private var active = false
    @Volatile private var connected = false
    @Volatile private var incompatible = false
    @Volatile private var error: String? = null
    @Volatile private var naviState: Int? = null

    /**
     * 86（`guidanceSegment`）的**按需拉取需求版本**（0 = 无需求）。
     *
     * ## 为什么不是"路口临近就提频"
     *
     * 上一版按"距下一路口 <300m 就把 86 提到 2s、保持 15s"实现，1944 实证**证伪**了它：
     *
     * | 实测 | 数字 |
     * |---|---|
     * | 相邻两帧 86 payload 不同 | **1 / 185（0.5%）** |
     * | 全程 22 分钟 payload 变化次数 | **2 次** |
     * | remain ≤300m 的时长占比 | 35%（654s） |
     * | 窗口内请求量 | 194 → 约 320（**+65%**） |
     * | 真正"内容可能变化"的点 | 6 次（6 个路口段） |
     *
     * 86 是**整条路线的引导段数组**，一次规划后就基本固定；提频拿不到新内容，纯打 binder。
     *
     * ## 现在的做法：只在"内容可能失效"时提一次
     *
     * 用 code4 推送里的**路口指纹**（`nextIntersectionType` + 路名）做变化检测，
     * 变了就 `+1` 提需求，由轮询线程在下一拍拉一次，然后自然回落到静态表的 10s。
     *
     * 版本号而不是布尔量：回调线程提需求、轮询线程清标志，中间隔着一次 binder 调用，
     * 用版本可以避免"提需求的同时到来第二帧推送，清标志把新需求也一起清掉"
     * （与 `demandNaviRefresh()` 同一套范式）。
     */
    @Volatile private var guidanceDemandVersion = 0L
    /**
     * 已消费水位（单调）。
     *
     * **不能**用"消费时把 version 清回 0"：版本会重复使用，出现 ABA ——
     * 旧版本的迟到消费（"发出去了"回调晚一拍）会把刚提出的新需求一起清掉，
     * 那一次"路口变了"的机会就永久丢失。用单调水位则 `max()` 天然免疫迟到消费。
     */
    @Volatile private var guidanceConsumedVersion = 0L

    /** 上一次 code4 推送的路口指纹；null = 本连接还没有基线 */
    @Volatile private var lastIntersectionFingerprint: String? = null

    /** 轮询线程调用：取当前**未消费**的需求版本（可能有多个积压，返回最新那个）；null = 无需求。 */
    fun pendingGuidanceVersion(): Long? =
        guidanceDemandVersion.takeIf { it > guidanceConsumedVersion }

    /**
     * 轮询线程调用：**只有请求真的发出去了**才算消费。
     *
     * 槽位被占 / binder 失败时 `sent=false`，需求必须留着 —— 否则这次"内容变了"的机会永久丢失。
     *
     * ## 为什么要 generation（2026-11-25 修 bug）
     *
     * 没有代次校验时存在一条真实的吞需求路径：
     * 1. 轮询线程取到 `V=12` → 进 `requestAsync(86)`，binder 调用进行中；
     * 2. 服务断开 → [onDisconnected] 把两个水位清零；
     * 3. 轮询线程回来 `consume(12, true)` → `12 > 0` → `consumed=12`；
     * 4. 新连接第一次路口变化 `demand=1`，`1 > 12` 为假 → **86 拿不到**，
     *    要等第 13 个路口才恢复。
     *
     * 加上代次后，旧连接的迟到消费被直接丢弃。
     */
    fun consumeGuidanceVersion(version: Long, sent: Boolean, generation: Long) {
        if (!sent) return
        if (generation != connectionGeneration) return
        if (version > guidanceConsumedVersion) guidanceConsumedVersion = version
    }

    /**
     * 从 code4 推送识别"86 内容可能失效"的变化点。
     *
     * 三条纪律：
     * 1. **只在导航/巡航态认**：停导后残留的推送不能提需求；
     * 2. 载荷里既没有路口类型也没有路名 → 不建指纹、不提需求（脏帧不能反复触发）；
     * 3. 首帧建立基线时**也会提一次**：刚进导航时拉一份最新的引导段是合理的。
     */
    private fun noteGuidanceInvalidation(json: String) {
        val state = naviState
        if (state != 1 && state != 3) return
        val map = runCatching { AidlJson.parse(json) as? Map<*, *> }.getOrNull() ?: return
        val type = map["nextIntersectionType"]
        val road = map["nextIntersectionRoadName"] ?: map["newRoadName"]
        if (type == null && road == null) return
        /*
         * 顺带留一份路口读数（2026-11-27）：给"推荐车道"配距离用。
         *
         * 只在这里记，不发布 —— 因为 `nextIntersectionRemainDistance` 的语义
         * （到路口 vs 到变道点）还没标定，单独展示会被误读成"还有多远该变道"。
         */
        code4IntersectionType = (type as? Number)?.toInt()
        code4IntersectionDistanceM = listOf(
            "nextIntersectionRemainDistance",
            "nextIntersectionRemainDistanceM",
            "remainDistance",
        ).firstNotNullOfOrNull { key -> (map[key] as? Number)?.toInt() }
        code4MonoMs = System.nanoTime() / 1_000_000
        val fingerprint = "$type|$road"
        if (fingerprint != lastIntersectionFingerprint) {
            lastIntersectionFingerprint = fingerprint
            guidanceDemandVersion += 1
        }
    }

    @Volatile private var guideJson: String? = null

    /** 引导/定位的**真实获取时刻**（0 = 从未取到过）。只在真的拉到值时才前进。 */
    @Volatile private var guideAtMs = 0L
    @Volatile private var locationAtMs = 0L
    @Volatile private var guideMonoMs = 0L
    @Volatile private var locationMonoMs = 0L
    @Volatile private var locationMeasuredMonoMs = 0L
    @Volatile private var conditionJson: String? = null
    @Volatile private var locationJson: String? = null
    @Volatile private var lightsJson: String? = null

    /**
     * 最近一次 `RouteEventModel` 原文。
     *
     * 本批 6 次「成功重算」（isRouteSucc=true / resultCode=0 / routeType=2）之后引导内容
     * 确实换了（剩余距离 3084→3853、动作 2→4），但 routeEpoch 一直没动 ——
     * 因为换代只在 47/48 上做。这里把重算当**独立的换代证据**：失败不换代，成功才换代。
     */
    @Volatile private var routeModelJson: String? = null
    private var routeModelSeq = 0L
    /** 最近一次成功重算的去重键（诊断用：载荷没有 routeId 时它是内容指纹） */
    private var lastRouteModelKey: String? = null
    /** 最近一次成功重算的时刻：载荷可能完全相同，只能靠时间窗区分多次事件 */
    private var lastRouteModelSuccessAtMs = 0L
    @Volatile private var locationStatusJson: String? = null
    @Volatile private var lastPushCode: Int? = null
    @Volatile private var lastPushAtMs = 0L
    @Volatile private var latencyMs = -1L
    @Volatile private var startedAtMs = 0L
    /** 异步拉取结果：key 见 [AidlAsyncRequests.KEYS] */
    @Volatile private var extras: Map<String, String> = emptyMap()

    /**
     * 异步结果（extras）的**接收单调时刻**。
     *
     * `extras` 本身没有时间：直接读可能拿到几秒前的 code65。
     * 这一层只给异步抓取值补时间戳，不改 `extras` 的结构（其它字段仍在用）。
     */
    private val extraMonoAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** 只读：异步结果原文 + 接收单调时刻（0 = 从未收到）。 */
    fun extraWithMono(key: String): Pair<String?, Long> = extras[key] to (extraMonoAtMs[key] ?: 0L)
    /** 17 个回调的最新值 */
    @Volatile private var callbacks: Map<Int, CallbackState> = emptyMap()
    /**
     * `updateNaviInfo`（回调 8）的子通道：**按 protocolID/标签分开存**。
     *
     * 实测一次行程 400 条 code 8 里，378 条不带 protocolID（OverSpeed 之类），
     * 只留"最新一条"的话，`LineInfoModel`（含 recommend 推荐位）、`StartStopEventModel`
     * （起终点/到达）、`CameraUpdateModel`（电子眼）会被它反复覆盖 —— 等于没收到。
     */
    @Volatile private var naviUpdates: Map<String, CallbackState> = emptyMap()

    /*
     * 偏航（YawEventModel）—— 7714 `navigation_status.off_route` 的唯一来源。
     *
     * 状态与时间分开存：只存 boolean 的话，页面无法判断"这是 3 秒前的偏航还是 3 分钟前的"。
     * `yawActive` 只在明确的 START/END 上改写；ERROR/INVALID 不动它（识别失败 ≠ 已回路线）。
     */
    private val yaw = YawTracker()

    /**
     * 区间测速帧：序号 + 原文 + **原始接收时刻**。
     *
     * 只给序号不够：上层要判断"这一帧是不是晚于当前路线边界"，
     * 必须拿到接收时刻本身，不能用"我读到它的时刻"代替。
     */
    @Volatile private var zoneSeq = 0L
    @Volatile private var zoneMonoMs = 0L
    @Volatile private var zoneGeneration = 0L

    /**
     * 灯态事件（不可变）。轮询/页面读它**不会**推进序号或刷新时间 ——
     * 否则"每秒读一次缓存"就能让旧灯一直"新鲜"。
     */
    internal data class LinkTrailEntry(
        val atMs: Long,
        val rawLinkId: Long,
        val lat: Double?,
        val lon: Double?,
        val matchedIndex: Int?,
        val routeEpoch: Long,
    )

    internal data class AidlLightEvent(
        val seq: Long,
        val json: String,
        val atMs: Long,
        val monoMs: Long,
    )

    /**
     * 回调 12 `EntranceAndExitModel`：进/出隧道或匝道（2026-11-28）。
     *
     * 字段名来自反编译 bean（`guide/EntranceAndExitModel.java`）：
     * `ACTION_ENTER=0 / ACTION_EXIT=1`、`TYPE_TUNNEL=0 / TYPE_RAMP=1`。
     * SDK 序列化成 JSON 时键名可能是 `action`/`type`，也可能是带 `m` 前缀的原字段，
     * 两种都收（不做"只认一种"的猜测）。
     */
    internal data class EntranceExitEvent(
        val action: Int?,
        val type: Int?,
        val atMs: Long,
        val monoMs: Long,
    )

    @Volatile private var entranceExit: EntranceExitEvent? = null

    /** 当前隧道/匝道事件；调用方自己按 [EntranceExitEvent.monoMs] 判过期。 */
    internal fun currentEntranceExit(): EntranceExitEvent? = entranceExit

    @Volatile private var lightEvent: AidlLightEvent? = null
    private var lightSeq = 0L

    /** 实时引导推送（回调 4）：主源，49 只做补充 */
    @Volatile private var pushedGuideJson: String? = null
    @Volatile private var pushedGuideAtMs = 0L
    @Volatile private var pushedGuideMonoMs = 0L

    /**
     * 车道事件（LineInfoModel）—— 车道图的唯一来源。
     *
     * `json` 为空串是腾讯 `onLaneGuideHide()` 的**明确隐藏**，不是"这次没数据"，
     * 必须当成一条事件推进序号并让业务立即撤销。
     */
    @Volatile private var laneEvent: AidlLaneEvent? = null
    private var laneSeq = 0L

    /**
     * 电子眼列表摘要（CameraUpdateModel）。
     *
     * 只做**观测**：类型/名称/限速是腾讯给的原始事实；距离不在这个模型里，
     * 所以这里既不做目标选择，也不生成 SDI。
     */
    @Volatile private var camerasJson: String? = null
    @Volatile private var camerasAtMs = 0L

    /** push74 的 HD 气泡（linkId/point/引导线标记）：只观测，不推断归属 */
    @Volatile private var hdBubbles: List<HdBubble> = emptyList()
    @Volatile private var hdIsHd: Boolean? = null
    @Volatile private var hdAtMs = 0L

    /**
     * 自车 link 轨迹（有界环形缓冲）。
     *
     * 真车证明 `rawLinkId` 是**逐点更新**的连续流（22 分钟 135 个真值），
     * 但之前每次回调都覆盖写 `extras.locationMatch`，只留最后一帧的标量 ——
     * 序列信息（正是逐点匹配需要的）被丢掉了。这里按帧 append，最多 600 条。
     *
     * 注意 `matchedIndex` 是**道路匹配序号**（值域 0..22），不是车道号。
     */
    private val linkTrail = ArrayDeque<LinkTrailEntry>()

    /** code15 `onRouteLinkInfoUpdate`：链路列表漏网通道 */
    @Volatile private var routeLinkJson: String? = null
    @Volatile private var routeLinkCount = 0
    @Volatile private var routeLinkSeq = 0L
    @Volatile private var routeLinkAtMs = 0L

    /** code34 NaviStateModel 里的导航态（HD/AR/mode），只读 */
    /** 最近一次发布判定的接收时刻（页面据此判断"判定本身是否过期"） */
    @Volatile private var publishDecisionAtMs = 0L

    /** 路况来源（push 19 / pull 42）：页面用它显示"数据源"徽章 */
    @Volatile private var conditionSource: String? = null
    @Volatile private var conditionAtMs = 0L

    /** 80 getHighwayInstructionAll：服务区/收费站上下文 */
    @Volatile private var highwayInstructionJson: String? = null
    @Volatile private var highwayInstructionAtMs = 0L

    @Volatile private var hdNaviState: String? = null
    @Volatile private var hdNaviAtMs = 0L
    @Volatile private var hdNaviMonoMs = 0L
    @Volatile private var hdNaviGeneration = -1L
    @Volatile private var hdNaviEpoch = -1L
    /** 清理原因（route_change / disconnected / stopped / empty） */
    @Volatile private var hdNaviCleared: String? = null

    /**
     * 车道四串的**逐字符频次**（标定用）。
     *
     * 为什么放在 Hub：字符核准需要"见过多少次、长什么样"，光看当前帧不够；
     * 页面关掉也照样累计。只统计字符与原文，不做任何语义判断。
     */
    private val symbolCounts = HashMap<String, HashMap<Char, Long>>()
    @Volatile private var symbolSamples: Map<String, String> = emptyMap()
    private val symbolLock = Any()

    /**
     * `recommend='1'` 却落在 `flag='0'`（禁行）车道上的累计次数（2026-11-27，P2-3）。
     *
     * 理论上不该出现 —— 20:39 日志 0 次。一旦 >0，说明我们对 **recommend 的位序**
     * 或 **flag 字符** 的理解有误，这是最早的纠错信号，比等到"推荐了一条不能走的道"
     * 才在车上发现要早得多。只计数、不改变任何渲染（禁行永远压过推荐）。
     */
    @Volatile private var recommendFlagConflicts = 0L

    /**
     * 双源自校准（2026-11-27，P1-2）：code8 四串 vs 同刻 code24 drawable 名的逐车道比对。
     *
     * `drawableName` 是腾讯自家的机器编码（`lane_{arrow}_{flag}_{prop}`），语义自解释，
     * 是唯一"不用人工猜"的标定源；它是 `flag='d'` 这类剩余字符唯一可靠的核准途径。
     *
     * 两个计数器都按**车道**计：`checks` 是实际比过的车道数，`mismatch` 是不一致的车道数；
     * `alignByField` 再细分到字段，便于判断是 arrow 口径问题还是 flag 口径问题。
     * 窗口 ±1.5s 与历史人工对齐口径一致（超过这个窗口多半是路口切换，比了也没意义）。
     */
    private var alignChecks = 0L
    private var alignMismatch = 0L
    private val alignByField = HashMap<String, Long>()

    /**
     * 路线纪元：业务层在"换代/结束"时 +1。
     *
     * 异步请求（56/92/94…）发出时记下当时的纪元，结果回来时若纪元已变，
     * 说明这是**旧路线的答案**，直接丢弃 —— 不能贴上新的 routeGeneration。
     */
    @Volatile private var routeEpoch = 0L

    fun currentRouteEpoch(): Long = routeEpoch

    @Synchronized
    fun bumpRouteEpoch() {
        routeEpoch += 1
        extras = extras - "routeShape"
        // 换代后旧的 HD 状态不再属于当前路线
        clearHdNavi("route_change")
    }

    /** HD 状态统一清理：换路线、断线、停止、空返回都走这里 */
    private fun clearHdNavi(reason: String) {
        hdNaviState = null
        hdNaviAtMs = 0
        hdNaviMonoMs = 0
        hdNaviGeneration = -1
        hdNaviEpoch = -1
        hdNaviCleared = reason
        if (extras.containsKey("naviStateModel")) extras = extras - "naviStateModel"
    }

    /** 异步结果入口：带请求纪元，跨代结果直接丢弃并计数。 */
    @Synchronized
    fun putAsyncExtra(key: String, json: String?, epoch: Long, generation: Long = connectionGeneration): Boolean {
        if (!active) return false
        val stale = epoch != routeEpoch || generation != connectionGeneration
        if (stale) {
            staleAsyncDrops += 1
        } else {
            if (json.isNullOrBlank()) {
                removeExtra(key)
                extraMonoAtMs.remove(key)
            } else {
                putExtra(key, json)
                // 用单调时钟：系统校时不能把旧值"续命"
                extraMonoAtMs[key] = System.nanoTime() / 1_000_000
            }
        }
        return !stale
    }

    @Volatile private var staleAsyncDrops = 0L
    /** 同一次定位测量被重复读取的次数（48.time 未前进） */
    @Volatile private var locationRepeatReads = 0L
    /** 缺测量时间的样本数 */
    @Volatile private var locationMissingTime = 0L
    /** 上游时间倒退的样本数 */
    @Volatile private var locationTimeBackwards = 0L
    /** 推送与轮询引导明显矛盾的次数 */
    @Volatile private var guideConflicts = 0L
    private val asyncLatency = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    /**
     * 路况推送（trans 19 回调）。
     *
     * 与 42 轮询同源同对象：字段一个不少，只是**更及时**。写同一个 [conditionJson]，
     * 页面不用改就能显示；额外记一条 push 帧，方便 NDJSON 里按来源筛。
     */
    /**
     * 路况推送（19/20）。
     *
     * [generation] 必须校验（2026-11-25 修 bug）：旧连接排队的帧若被写进来，
     * 会被打上**当下**的 `conditionAtMs`，UI 就把过期路况当最新。
     */
    fun onRoadConditionPush(json: String, generation: Long = connectionGeneration) {
        if (!active || json.isBlank()) return
        if (generation != connectionGeneration) return
        conditionJson = json
        conditionSource = "push"
        conditionAtMs = System.currentTimeMillis()
        log.recordPush(ROAD_CONDITION_LOG_CODE, json, conditionAtMs, elapsedMs(), "roadCondition")
    }

    fun recordLocationRepeatRead() { locationRepeatReads += 1 }

    fun recordLocationMissingTime() { locationMissingTime += 1 }

    fun recordLocationTimeBackwards() { locationTimeBackwards += 1 }

    fun recordGuideConflict() { guideConflicts += 1 }

    /**
     * 异步结果的**唯一录制入口**：日志（带 outcome/requestId/纪元）+ 页面统计。
     *
     * 锁内不做这件事（日志写盘、统计更新都可能较重），由调用方在锁外调用。
     */
    fun recordPullOutcome(
        code: Int,
        outcome: String?,
        requestId: Long,
        json: String?,
        errorCode: Int,
        message: String,
        generation: Long = 0,
        latencyMs: Long = 0,
        requestRouteEpoch: Long = routeEpoch,
    ) {
        if (!active || outcome == null) return
        val key = com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlAsyncRequests.KEYS[code]
        log.recordPullResult(
            code = code,
            outcome = outcome,
            requestId = requestId,
            generation = generation,
            routeEpoch = requestRouteEpoch,
            latencyMs = latencyMs,
            payload = json,
            errorCode = errorCode,
            message = message,
        )
        if (key != null) {
            asyncStats[key] = AsyncStat(outcome, errorCode, message, System.currentTimeMillis())
        }
    }

    /** 记录一次异步往返耗时（诊断：看出哪个接口在拖 binder） */
    fun recordAsyncLatency(code: Int, latencyMs: Long, requestId: Long) {
        asyncLatency[code] = latencyMs.coerceAtLeast(0)
    }

    /** 异步通道的失败次数：区分「取不到」和「取到空 JSON」 */
    @Volatile private var extraFails: Map<String, Long> = emptyMap()
    @Volatile private var locationStatusAtMs = 0L

    private val startedNanos = System.nanoTime()

    /** 位串长度不一致的累计次数（2026-11-27）：脏数据频率是标定期的关键信号。 */
    @Volatile private var laneSymbolMismatch = 0L

    /** 最近一次 code4 推送里的路口读数：只用于给推荐事件配距离，不单独发布。 */
    @Volatile private var code4IntersectionDistanceM: Int? = null
    @Volatile private var code4IntersectionType: Int? = null
    @Volatile private var code4MonoMs = 0L

    /** 最近一次"推荐车道"事件（含配对结果）；null = 从未出现非零推荐位。 */
    @Volatile private var recommendation: AidlRecommendation? = null

    /**
     * 累计一次车道串的字符频次。只认这四个字段，长度不一致就不统计（避免脏数据污染）。
     *
     * @param monoMs 本帧的单调时刻，用于与 code24 做 ±[ALIGN_WINDOW_MS] 双源对齐
     */
    private fun recordLaneSymbols(json: String, monoMs: Long) {
        val root = AidlJson.parse(json) as? Map<*, *> ?: return
        val fields = listOf("arrow", "flag", "property", "recommend")
        val values = fields.associateWith { root[it] as? String }
        val length = values["arrow"]?.length ?: return
        if (length == 0) return
        if (fields.any { (values[it]?.length ?: -1) != length }) {
            /*
             * 静默丢弃会让"脏数据频率"完全不可见（2026-11-27 加计数）。
             * 长度不一致若高频出现，说明上游混进了别的事件类型，是标定期的关键信号。
             */
            laneSymbolMismatch += 1
            return
        }
        synchronized(symbolLock) {
            for (field in fields) {
                val text = values[field] ?: continue
                val bucket = symbolCounts.getOrPut(field) { HashMap() }
                for (ch in text) bucket[ch] = (bucket[ch] ?: 0L) + 1L
            }
            symbolSamples = fields.associateWith { values[it].orEmpty() }
        }
        countRecommendConflicts(values)
        alignWithIconLanes(values, monoMs)
    }

    /**
     * P2-3：推荐位落在禁行位上的次数。
     *
     * 只统计、不渲染 —— 禁行压过推荐这条纪律不变，这里要的是"我们的码表理解
     * 是否自洽"的度量。第一次出现时打一条 warn，方便随车排查。
     */
    private fun countRecommendConflicts(values: Map<String, String?>) {
        val recommend = values["recommend"] ?: return
        val flag = values["flag"] ?: return
        val conflicts = LaneSymbolCrossCheck.recommendFlagConflicts(recommend, flag)
        if (conflicts <= 0) return
        val before = recommendFlagConflicts
        recommendFlagConflicts += conflicts
        if (before == 0L) {
            Log.w(
                TAG,
                "recommend×flag 冲突首次出现：rec=${values["recommend"]} flag=$flag " +
                    "（说明 recommend 位序或 flag 语义理解有误，禁行仍按禁行渲染）",
            )
        }
    }

    /**
     * P1-2：与同刻 code24 `drawableName` 数组逐车道比对（±[ALIGN_WINDOW_MS]）。
     *
     * 只做**计数**，不改任何展示/下发：两个通道本来就可能有 1~2 秒错位（路口切换），
     * 拿它反过来修数据会把瞬时的口径差变成长期错误。价值在于积累：
     * `flag='d'` 这类未核准字符，靠 drawable 名 + 频次就能推出语义。
     */
    private fun alignWithIconLanes(values: Map<String, String?>, monoMs: Long) {
        val (raw, iconMono) = extraWithMono("lane")
        if (raw.isNullOrBlank() || iconMono <= 0L) return
        if (monoMs - iconMono !in -ALIGN_WINDOW_MS..ALIGN_WINDOW_MS) return
        val group = runCatching {
            TencentLaneIconParser.parse(
                json = raw,
                receivedAtMs = System.currentTimeMillis(),
                receivedMonoMs = iconMono,
                routeGeneration = routeEpoch,
                connectionGeneration = connectionGeneration,
                eventKey = iconMono,
            )
        }.getOrNull() ?: return
        if (group.items.isEmpty()) return

        // 比对逻辑全在纯函数里（LaneSymbolCrossCheck.align），这里只管累加计数
        val result = LaneSymbolCrossCheck.align(
            arrow = values["arrow"].orEmpty(),
            flag = values["flag"].orEmpty(),
            property = values["property"].orEmpty(),
            lanes = group.items,
        )
        if (!result.hasData) return
        synchronized(symbolLock) {
            alignChecks += result.checks
            alignMismatch += result.mismatchedLanes
            if (result.arrowMiss > 0) {
                alignByField["arrow"] = (alignByField["arrow"] ?: 0L) + result.arrowMiss
            }
            if (result.flagMiss > 0) {
                alignByField["flag"] = (alignByField["flag"] ?: 0L) + result.flagMiss
            }
            if (result.propertyMiss > 0) {
                alignByField["property"] = (alignByField["property"] ?: 0L) + result.propertyMiss
            }
        }
    }

    /**
     * 把"推荐车道"和"当时的路口距离"配成一条事件（2026-11-27）。
     *
     * 两个源不同拍：`recommend` 来自 LineInfoModel 推送，路口距离来自 code4 推送。
     * 只能按 `monoMs` 近邻配，**绝不能假设同帧**：
     * - 时差 ≤ [AidlRecommendation.WEAK_PAIR_MS] → 正常配对；
     * - 介于它与 [AidlRecommendation.MATCH_WINDOW_MS] 之间 → 配出来但标 `weak`，只作参考；
     * - 更远 → 判"没配到"，distance 留 null（宁可没有，也不给一个错的距离）。
     *
     * 这种做法产出的就是标定数据：一次驾驶就能知道"recommend 出现时距路口多远"。
     */
    private fun noteRecommendation(
        json: String,
        seq: Long,
        wallMs: Long,
        monoMs: Long,
        generation: Long,
        afterYaw: Boolean,
    ) {
        val map = runCatching { AidlJson.parse(json) as? Map<*, *> }.getOrNull() ?: return
        val recommend = map["recommend"] as? String ?: return
        val picked = TencentCodes.recommendedIndexes(recommend)
        if (picked.isEmpty()) return
        val arrow = map["arrow"] as? String ?: ""
        val decoded = TencentCodes.decodeArrow(arrow)
        // 只带出被推荐的那几条车道（序号可能超出 arrow 长度，如实跳过）
        val lanes = picked.mapNotNull { idx -> decoded.getOrNull(idx - 1) }
        val code4At = code4MonoMs
        val delta = if (code4At > 0) monoMs - code4At else null
        val matched = delta != null && delta in 0..AidlRecommendation.MATCH_WINDOW_MS
        recommendation = AidlRecommendation(
            seq = seq,
            atMs = wallMs,
            monoMs = monoMs,
            generation = generation,
            lanes = lanes,
            recommendRaw = recommend,
            arrowRaw = arrow,
            intersectionDistanceM = if (matched) code4IntersectionDistanceM else null,
            intersectionType = if (matched) code4IntersectionType else null,
            pairDeltaMs = if (matched) delta else null,
            weakPair = matched && delta!! > AidlRecommendation.WEAK_PAIR_MS,
            afterYaw = afterYaw,
        )
    }

    /**
     * 推荐车道事件 → JSON；没有就返回 `null`。
     *
     * 只输出**读数**：车道序号、该车道的 arrow 语义、当时的路口距离、配对时差。
     * **不输出任何"请变道 / 还有 X 米"的结论** —— `nextIntersectionRemainDistance`
     * 的语义（到路口 vs 到变道点）还没标定，把它写成引导语就是猜。
     */
    private fun recommendationJson(monoNow: Long): String {
        val r = recommendation ?: return "null"
        return buildString {
            append('{')
            append("\"seq\":").append(r.seq)
            append(",\"generation\":").append(r.generation)
            append(",\"ageMs\":").append((monoNow - r.monoMs).coerceAtLeast(0))
            append(",\"recommendRaw\":").append(AidlJson.quote(r.recommendRaw))
            append(",\"arrowRaw\":").append(AidlJson.quote(r.arrowRaw))
            append(",\"lanes\":[")
            r.lanes.forEachIndexed { i, lane ->
                if (i > 0) append(',')
                append("{\"index\":").append(lane.index)
                append(",\"raw\":").append(AidlJson.quote(lane.raw.toString()))
                append(",\"meaning\":").append(lane.meaning?.let(AidlJson::quote) ?: "null")
                append('}')
            }
            append(']')
            append(",\"intersectionDistanceM\":").append(r.intersectionDistanceM ?: "null")
            append(",\"intersectionType\":").append(r.intersectionType ?: "null")
            append(",\"pairDeltaMs\":").append(r.pairDeltaMs ?: "null")
            append(",\"weakPair\":").append(r.weakPair)
            append(",\"afterYaw\":").append(r.afterYaw)
            append('}')
        }
    }

    /** 标定表数据：字段 → 字符 → 次数；samples 是各字段最近一次原文。 */
    internal fun laneSymbolsJson(): String {
        val counts = synchronized(symbolLock) { symbolCounts.mapValues { HashMap(it.value) } }
        val samples = symbolSamples
        return buildString {
            append('{')
            append("\"fields\":{")
            counts.entries.forEachIndexed { fi, (field, bucket) ->
                if (fi > 0) append(',')
                append(AidlJson.quote(field)).append(":{")
                bucket.entries.sortedByDescending { it.value }.forEachIndexed { ci, (ch, n) ->
                    if (ci > 0) append(',')
                    append(AidlJson.quote(ch.toString())).append(':').append(n)
                }
                append('}')
            }
            append("},\"mismatch\":").append(laneSymbolMismatch)
            /*
             * 自洽性与自校准（2026-11-27）：
             * - recommendConflicts：rec='1' 落在 flag='0' 上的次数，理论恒 0，非 0 即有理解错误；
             * - alignment：与同刻 code24 逐车道比对的累积结果（checks/mismatch/byField），
             *   是 `flag='d'` 这类剩余字符的唯一自动标定途径。
             */
            append(",\"recommendConflicts\":").append(recommendFlagConflicts)
            append(",\"alignment\":{")
            append("\"windowMs\":").append(ALIGN_WINDOW_MS)
            append(",\"checks\":").append(synchronized(symbolLock) { alignChecks })
            append(",\"mismatch\":").append(synchronized(symbolLock) { alignMismatch })
            append(",\"byField\":{")
            synchronized(symbolLock) {
                alignByField.entries.sortedByDescending { it.value }.forEachIndexed { i, (field, n) ->
                    if (i > 0) append(',')
                    append(AidlJson.quote(field)).append(':').append(n)
                }
            }
            append("}}")
            append(",\"samples\":{")
            samples.entries.forEachIndexed { i, (field, text) ->
                if (i > 0) append(',')
                append(AidlJson.quote(field)).append(':').append(AidlJson.quote(text))
            }
            append('}')
            /*
             * 逐车道语义（2026-11-27）：arrow 位串按 [TencentCodes.ARROW_MEANINGS] 解码。
             * 只对**已标定**的字符给中文，未标定原样带出 —— 展示层据此决定写
             * "第 N 条：6" 还是 "第 N 条：左转+右转"。
             */
            append(",\"decoded\":[")
            TencentCodes.decodeArrow(samples["arrow"].orEmpty()).forEachIndexed { i, lane ->
                if (i > 0) append(',')
                append("{\"index\":").append(lane.index)
                append(",\"raw\":").append(AidlJson.quote(lane.raw.toString()))
                append(",\"meaning\":").append(lane.meaning?.let(AidlJson::quote) ?: "null")
                append('}')
            }
            append(']')
            append('}')
        }
    }

    /** 当前灯事件（含真实时间与序号）；没有则 null */
    internal fun currentLightEvent(): AidlLightEvent? = lightEvent

    /** 原始导航状态（-1/0/1/3），看板要能区分"未知"与"非导航" */
    internal fun currentState(): Int? = naviState

    /**
     * 当前灯态摘要（"绿 12s"）。
     *
     * 取的是**同一条事件**的 JSON：以前摘要读 `lightsJson` 缓存、年龄读 `lightEvent`，
     * 两者可能来自不同帧，页面会出现"红 48s + 年龄 600ms"这种自相矛盾的组合。
     */
    /**
     * 80 `getHighwayInstructionAll`：服务区/收费站。
     *
     * 只做展示：`channelsType` 是**位掩码**（bit2=ETC），不是车道几何，
     * 更不能用来填 7714 的车道/动作字段。
     */
    private fun highwayJson(now: Long): String {
        val json = highwayInstructionJson ?: return "null"
        val root = AidlJson.parse(json)
        val list = when (root) {
            is List<*> -> root
            is Map<*, *> -> (root["list"] ?: root["instructions"] ?: root["data"]) as? List<*>
            else -> null
        } ?: return "null"
        return buildString {
            append("{\"ageMs\":").append((now - highwayInstructionAtMs).coerceAtLeast(0))
            append(",\"items\":[")
            list.take(10).forEachIndexed { i, item ->
                val map = item as? Map<*, *> ?: return@forEachIndexed
                if (i > 0) append(',')
                val channels = (map["channelsType"] as? Number)?.toInt() ?: 0
                append("{\"name\":").append(AidlJson.quote((map["name"] as? String).orEmpty()))
                append(",\"type\":").append((map["type"] as? Number)?.toInt() ?: -1)
                append(",\"distance\":").append((map["distance"] as? Number)?.toInt() ?: -1)
                append(",\"saDesc\":").append(AidlJson.quote((map["saDesc"] as? String).orEmpty()))
                append(",\"channelsType\":").append(channels)
                append(",\"etc\":").append((channels and 4) != 0)
                append('}')
            }
            append("]}")
        }
    }

    /**
     * push73 `matchResultInfo` 里的道路类型（高架/主路的原生字段）。
     *
     * 缺字段给 -1（"未匹配"），不补 0；`mFuncClass=5` 的中文含义仍待类表核准，
     * 页面标注为"推断"。
     */
    private fun roadClassJson(): String {
        val root = AidlJson.parse(locationStatusJson ?: "") as? Map<*, *> ?: return "null"
        // 有载荷但没有 matchResultInfo：字段全 -1（未匹配），不整体返回 null
        val info = root["matchResultInfo"] as? Map<*, *> ?: emptyMap<Any?, Any?>()
        fun n(key: String) = (info[key] as? Number)?.toInt() ?: -1
        return "{\"funcClass\":${n("mFuncClass")},\"roadKind\":${n("mRoadKind")}," +
            "\"matchStatus\":${n("mRoadMatchStatus")},\"sourceType\":${n("mSourceType")}}"
    }

    /**
     * 当前定位观测（不可变，整份替换）。
     *
     * 以前 `egoPosition()` 每次从 extras / 历史轨迹里现找坐标：换连接后旧轨迹会冒充当前值，
     * 且"来自哪一路、什么坐标系、多旧"全都丢失。现在只认这一份，带来源与资格。
     */
    /** 当前 17 道路匹配的 linkId（>0 才算匹配上）；给发布层判断 mapMatched 用 */
    internal fun currentMatchedLinkId(): Long? = synchronized(linkTrail) { linkTrail.lastOrNull()?.rawLinkId }

    internal data class EgoObservation(
        val lat: Double?,
        val lon: Double?,
        val source: String,
        val datum: String,
        val receivedMonoMs: Long,
        val generation: Long,
        val routeEpoch: Long,
        val gpsQuality: Int,
    )

    @Volatile private var ego: EgoObservation? = null

    /** 当前定位是否可作为"距离计算"的基准；null 表示不可用并给出原因 */
    private fun usableEgo(monoNow: Long): Pair<EgoObservation, String>? {
        val obs = ego ?: return null
        if (!active || !connected) return null
        if (obs.generation != connectionGeneration) return null
        val age = monoNow - obs.receivedMonoMs
        if (age !in 0..EGO_TTL_MS) return null
        val lat = obs.lat ?: return null
        val lon = obs.lon ?: return null
        if (!lat.isFinite() || !lon.isFinite()) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        if (obs.datum != "gcj02") return null // 气泡点来自 74（GCJ），基准不同不算距离
        return obs to ""
    }

    /** 自车坐标：只来自当前观测，不用历史轨迹兜底 */


    /** Haversine（米）。两边同为 GCJ-02，不做坐标转换。 */
    private fun distanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
            kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) *
            kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
        return 2 * r * kotlin.math.atan2(kotlin.math.sqrt(a), kotlin.math.sqrt(1 - a))
    }

    /** HD 气泡：linkId/point/引导线标记；不含 eventData 原文字节 */
    private fun hdBubblesJson(now: Long): String = buildString {
        /*
         * 一次取观测、一次算距离，排序与输出共用同一份结果。
         * 观测不可用时**保持源顺序**，不用旧坐标排序，也不编造距离。
         */
        val usable = usableEgo(now)
        val obs = usable?.first
        val distances = HashMap<Int, Double?>()
        hdBubbles.forEachIndexed { i, b ->
            val lat = b.lat
            val lng = b.lng
            distances[i] = if (obs != null && lat != null && lng != null) {
                distanceMeters(obs.lat!!, obs.lon!!, lat, lng)
            } else {
                null
            }
        }
        val ordered = if (obs == null) {
            hdBubbles.withIndex().toList()
        } else {
            hdBubbles.withIndex().sortedBy { distances[it.index] ?: Double.MAX_VALUE }
        }
        append('[')
        ordered.forEachIndexed { pos, indexed ->
            val b = indexed.value
            val d = distances[indexed.index]
            if (pos > 0) append(',')
            append("{\"linkId\":").append(b.linkId?.toString() ?: "null")
            append(",\"linkIndex\":").append(b.linkIndex)
            append(",\"id\":").append(AidlJson.quote(b.id))
            append(",\"lat\":").append(b.lat?.toString() ?: "null")
            append(",\"lng\":").append(b.lng?.toString() ?: "null")
            append(",\"offsetLength\":").append(b.offsetLength?.toString() ?: "null")
            append(",\"show\":").append(b.show?.toString() ?: "null")
            append(",\"style\":").append(b.style ?: -1)
            append(",\"lightCount\":").append(b.lightCount)
            append(",\"firstLightType\":").append(b.firstLightType ?: -1)
            append(",\"lights\":[")
            b.lights.forEachIndexed { li, light ->
                if (li > 0) append(',')
                append("{\"type\":").append(light.lightType ?: -1)
                append(",\"remain\":").append(light.remainTime ?: -1)
                append(",\"total\":").append(light.totalTime ?: -1)
                append(",\"arrow\":").append(light.turnArrowType ?: -1)
                append('}')
            }
            append("],\"distM\":").append(d?.toInt()?.toString() ?: "null")
            if (d == null) {
                // 说明为什么没有距离，页面直接显示，不用自己猜
                append(",\"distReason\":").append(
                    AidlJson.quote(
                        when {
                            b.lat == null || b.lng == null -> "no_point"
                            obs == null -> "ego_unavailable"
                            else -> "unknown"
                        },
                    ),
                )
            }
            append(",\"eventBytes\":").append(b.eventBytes)
            append(",\"eventMarks\":").append(b.eventMarks.joinToString(",", "[", "]") { AidlJson.quote(it) })
            append('}')
        }
        append(']')
    }

    /** HD/AR 导航态：只取已确认字段，缺字段就是 null（不猜） */
    /**
     * 稳定 HD 判定：只用 34 的 `isHDNavi`，并要求连接/路线身份与 TTL 都成立。
     *
     * push74 的 `isHd` 是成对推送（false/true 每 2ms 一对），逐帧覆盖没有语义。
     */
    private fun hdStableIsHd(): Boolean? {
        val json = hdNaviState ?: return null
        if (hdNaviMonoMs <= 0) return null
        val age = System.nanoTime() / 1_000_000 - hdNaviMonoMs
        if (age !in 0..HD_NAVI_TTL_MS) return null
        if (hdNaviGeneration != connectionGeneration || hdNaviEpoch != routeEpoch) return null
        val root = AidlJson.parse(json) as? Map<*, *> ?: return null
        return root["isHDNavi"] as? Boolean
    }

    private fun hdNaviJson(): String {
        val reason = hdNaviCleared
        val json = hdNaviState
        if (json == null) {
            // 没有当前值：明确给出"被清掉的原因"，页面显示为"历史/未知"而不是 fresh
            return "{\"isHDNavi\":null,\"isNaviMode\":null,\"isARNaviMode\":null," +
                "\"mode\":-1,\"ageMs\":-1,\"cleared\":${reason?.let(AidlJson::quote) ?: "null"}}"
        }
        val root = AidlJson.parse(json) as? Map<*, *> ?: return "null"
        fun bool(key: String) = (root[key] as? Boolean)?.toString() ?: "null"
        // 新鲜度用**单调时钟**：墙钟回拨不能把旧状态变新鲜
        val age = (System.nanoTime() / 1_000_000 - hdNaviMonoMs).coerceAtLeast(0)
        val fresh = age <= HD_NAVI_TTL_MS && hdNaviGeneration == connectionGeneration &&
            hdNaviEpoch == routeEpoch
        return "{\"isHDNavi\":${bool("isHDNavi")},\"isNaviMode\":${bool("isNaviMode")}," +
            "\"isARNaviMode\":${bool("isARNaviMode")}," +
            "\"mode\":${(root["mode"] as? Number)?.toInt() ?: -1}," +
            "\"ageMs\":$age,\"fresh\":$fresh," +
            "\"cleared\":${reason?.let(AidlJson::quote) ?: "null"}}"
    }

    /** code15 摘要：条数 + 更新时间 + 预览（原文仍由 NDJSON 承载） */
    private fun routeLinkJson(now: Long): String {
        val json = routeLinkJson ?: return "null"
        val root = AidlJson.parse(json) as? Map<*, *> ?: return "null"
        val linkList = (root["linkList"] as? List<*>)?.size ?: 0
        val hashList = (root["hashLinkList"] as? List<*>)?.size ?: 0
        return "{\"linkCount\":$linkList,\"hashCount\":$hashList,\"count\":$routeLinkCount," +
            "\"seq\":$routeLinkSeq,\"ageMs\":${if (routeLinkAtMs > 0) (now - routeLinkAtMs).coerceAtLeast(0) else -1}}"
    }

    /**
     * 记录一条 link 轨迹。同一 link 连续重复只更新时间戳，不刷屏。
     */
    private fun recordLinkTrail(json: String) {
        val root = AidlJson.parse(json) as? Map<*, *> ?: return
        // 监听 17 的载荷是 {latitude, longitude, matchedIndex, rawLinkId, ...}
        val linkId = (root["rawLinkId"] as? Number)?.toLong() ?: 0L
        if (linkId <= 0) return // 0 = 没匹配上，不入轨迹（避免把"未知"画成轨迹点）
        val lat = (root["latitude"] as? Number)?.toDouble()
        val lon = (root["longitude"] as? Number)?.toDouble()
        val matched = (root["matchedIndex"] as? Number)?.toInt()
        /*
         * 非有限数兜底（2026-11-25 修 bug）：`AidlJson.readNumber` 已经拒绝 Infinity/NaN，
         * 但这里再判一次，保证"即使解析层放宽也不会把 Infinity 写进快照"——
         * 一旦写进去，`linkTrailJson()` 会输出非法 JSON，8088 整页 `JSON.parse` 失败。
         */
        val safeLat = lat?.takeIf { it.isFinite() }
        val safeLon = lon?.takeIf { it.isFinite() }
        val entry = LinkTrailEntry(
            atMs = System.currentTimeMillis(),
            rawLinkId = linkId,
            lat = safeLat,
            lon = safeLon,
            matchedIndex = matched,
            routeEpoch = routeEpoch,
        )
        synchronized(linkTrail) {
            val last = linkTrail.lastOrNull()
            if (last != null && last.rawLinkId == linkId) {
                linkTrail.removeLast()
            }
            linkTrail.addLast(entry)
            while (linkTrail.size > LINK_TRAIL_MAX) linkTrail.removeFirst()
        }
    }

    /** 自车 link 轨迹：distinct 数 + 最近 N 条 */
    private fun linkTrailJson(now: Long): String {
        val snapshot = synchronized(linkTrail) { linkTrail.toList() }
        val distinct = snapshot.map { it.rawLinkId }.distinct().size
        return buildString {
            append("{\"count\":").append(snapshot.size)
            append(",\"distinct\":").append(distinct)
            append(",\"ageMs\":").append(
                if (snapshot.isEmpty()) -1 else (now - snapshot.last().atMs).coerceAtLeast(0),
            )
            append(",\"items\":[")
            snapshot.takeLast(LINK_TRAIL_PREVIEW).forEachIndexed { i, e ->
                if (i > 0) append(',')
                append("{\"linkId\":").append(e.rawLinkId)
                append(",\"matchedIndex\":").append(e.matchedIndex ?: -1)
                append(",\"lat\":").append(e.lat?.toString() ?: "null")
                append(",\"lng\":").append(e.lon?.toString() ?: "null")
                append(",\"atMs\":").append(e.atMs)
                append('}')
            }
            append("]}")
        }
    }

    /**
     * 电子眼类型分布（类型 → 次数）。
     *
     * 真车 433 帧 push8 全是 `cameraType=0`，单一值无法判断是否覆盖全部电子眼类型；
     * 有了这张分布表，下一次真车跑一眼就能看出"到底出现过几种"。
     */
    private fun cameraTypeCounts(): String {
        val root = AidlJson.parse(camerasJson) as? Map<*, *> ?: return "{}"
        val list = root["cameraInfoList"] as? List<*> ?: return "{}"
        val counts = LinkedHashMap<Int, Int>()
        for (item in list) {
            val type = ((item as? Map<*, *>)?.get("cameraType") as? Number)?.toInt() ?: -1
            counts[type] = (counts[type] ?: 0) + 1
        }
        return counts.entries.joinToString(",", "{", "}") { (k, v) -> "\"$k\":$v" }
    }

    /** 电子眼摘要：只列类型/名称/限速，不选目标、不算距离 */
    private fun camerasSummary(): String {
        val root = AidlJson.parse(camerasJson) as? Map<*, *> ?: return "null"
        val list = root["cameraInfoList"] as? List<*> ?: return "null"
        return buildString {
            append('[')
            /*
             * 只列真实电子眼：`cameraType=0` 是**空限速区模型**（不是"未知类型"），
             * 全量分布仍在 cameraTypes 里保留，作为观测。
             */
            val real = list.filter { item ->
                val cam = item as? Map<*, *> ?: return@filter false
                ((cam["cameraType"] as? Number)?.toInt() ?: 0) > 0 &&
                    (cam["name"] as? String).orEmpty().isNotBlank()
            }
            real.take(30).forEachIndexed { i, item ->
                val cam = item as? Map<*, *> ?: return@forEachIndexed
                if (i > 0) append(',')
                append("{\"type\":").append((cam["cameraType"] as? Number)?.toInt() ?: -1)
                append(",\"name\":").append(AidlJson.quote((cam["name"] as? String).orEmpty()))
                append(",\"speedKph\":").append((cam["speedKmph"] as? Number)?.toInt() ?: 0)
                append('}')
            }
            append(']')
        }
    }

    internal fun currentLightsText(monoNowMs: Long = System.nanoTime() / 1_000_000): String? {
        // 未激活/未连接时没有"当前灯"
        if (!active || !connected) return null
        val event = lightEvent ?: return null
        // 有效期用**单调时钟**：墙钟回拨不能给旧灯续命
        val age = monoNowMs - event.monoMs
        if (age !in 0..LIGHT_TTL_MS) return null
        return AidlLights.summarize(event.json)
    }

    /** 断开/停止：当前灯不再有效（历史仍可由日志回看） */
    internal fun clearCurrentLights() {
        lightEvent = null
        lightsJson = null
        entranceExit = null
    }



    /** 最近一次轮询耗时（ms） */
    internal fun currentLatencyMs(): Long = latencyMs

    /** 测试用：当前 extras 快照 */
    internal fun extrasForTest(): Map<String, String> = extras

    /** 测试/诊断用：当前车道事件（不可变对象） */
    internal fun currentLaneEvent(): AidlLaneEvent? = laneEvent

    /**
     * 当前偏航观测；null = 从未收到过 YawEventModel。
     *
     * **只读**：不推进序号、不改时间，页面/轮询反复读不会给旧偏航续期。
     */
    internal fun currentYaw(): YawObservation? = yaw.observation()

    /** 最后一次 YawEvent 识别失败（类型 + wall 时刻）；0 = 没发生过。 */
    internal fun lastYawError(): Pair<Int, Long> = yaw.lastError()

    /**
     * 区间测速帧（原文 + 原始接收时刻 + 连接代次）。
     *
     * 上层必须用 [ZoneFrame.receivedMonoMs] 与路线边界比较，
     * 不能用"读到它的时刻"——否则重算附近的旧帧会被标成新路线的"新鲜观察"。
     */
    internal fun currentSpeedLimitZone(): ZoneFrame? {
        if (zoneSeq <= 0) return null
        val json = naviUpdates["SpeedLimitZoneInfoModel"]?.json ?: return null
        return ZoneFrame(json = json, seq = zoneSeq, receivedMonoMs = zoneMonoMs, generation = zoneGeneration)
    }

    fun start() {
        active = true
        connected = false
        incompatible = false
        error = null
        naviState = null
        guideJson = null
        guideAtMs = 0
        locationAtMs = 0
        guideMonoMs = 0
        locationMonoMs = 0
        locationMeasuredMonoMs = 0
        conditionJson = null
        locationJson = null
        lightsJson = null
        lightEvent = null
        lightSeq = 0
        locationStatusJson = null
        lastPushCode = null
        lastPushAtMs = 0
        latencyMs = -1
        extras = emptyMap()
        extraFails = emptyMap()
        callbacks = emptyMap()
        naviUpdates = emptyMap()
        yaw.reset()
        zoneSeq = 0
        zoneMonoMs = 0
        zoneGeneration = 0
        pushedGuideJson = null
        pushedGuideAtMs = 0
        pushedGuideMonoMs = 0
        laneEvent = null
        laneSeq = 0
        camerasJson = null
        camerasAtMs = 0
        hdBubbles = emptyList()
        hdIsHd = null
        hdAtMs = 0
        routeLinkJson = null
        routeLinkCount = 0
        routeLinkSeq = 0
        routeLinkAtMs = 0
        clearHdNavi("reset")
        synchronized(linkTrail) { linkTrail.clear() }
        publishDecisionAtMs = 0
        conditionSource = null
        conditionAtMs = 0
        highwayInstructionJson = null
        highwayInstructionAtMs = 0
        synchronized(symbolLock) {
            symbolCounts.clear()
            symbolSamples = emptyMap()
        }
        locationStatusAtMs = 0
        startedAtMs = System.currentTimeMillis()
    }

    fun stop() {
        active = false
        connected = false
        clearHdNavi("stopped")
        // 停止后"当前灯"不再存在（历史仍可从日志回看）
        clearCurrentLights()
        error = "探针已停止（仅腾讯模式运行）"
    }

    fun onConnected() {
        connected = true
        error = null
        /*
         * 2026-11-25 修 bug：`incompatible` 原来只在 `start()` 清零，
         * 任意一次握手的 `T_STATE` 瞬时无响应（服务刚启动未就绪）就会把它永久置 true，
         * `/health` 一直显示"接口不兼容"，实际后面重连完全正常。
         *
         * 放在 `onConnected` 而不是 `onDisconnected`：断开瞬间还应保留"上次因为什么失败"，
         * 等真正连上了再清，语义更准。
         */
        incompatible = false
    }

    fun onDisconnected(reason: String?) {
        synchronized(this) {
            connected = false
            clearCurrentLights()
            naviState = null
            guideJson = null
            pushedGuideJson = null
            guideAtMs = 0
            guideMonoMs = 0
            pushedGuideAtMs = 0
            pushedGuideMonoMs = 0
            locationJson = null
            locationAtMs = 0
            locationMonoMs = 0
            locationMeasuredMonoMs = 0
            conditionJson = null
            laneEvent = null
            /*
             * 断开必须把 86 的需求与指纹一起清掉（上一版漏了 boost 窗口，属于同一类 bug）：
             * 断开 → 15 秒内重连 → 旧状态仍有效 → 新连接一上来就多插一次 86 请求。
             */
            guidanceDemandVersion = 0L
            guidanceConsumedVersion = 0L
            lastIntersectionFingerprint = null
            extras = emptyMap()
            naviUpdates = emptyMap()
            yaw.reset()
            zoneSeq = 0
            zoneMonoMs = 0
            zoneGeneration = 0
            camerasJson = null
            locationStatusJson = null
            // HD 那份独立副本也要清：extras=emptyMap() 只清了 JSON，hdNaviState 还留着
            ego = null
            clearHdNavi("disconnected")
            error = reason ?: "服务断开，正在重连"
        }
        onConnectionLost?.invoke()
    }

    fun onFailure(reason: String) {
        error = reason
    }

    fun markIncompatible() {
        incompatible = true
        error = "接口不兼容：transact ${AidlProtocol.T_STATE} 无响应，腾讯版本可能已变化"
    }

    /** 一次轮询的整包结果。null 表示该项本次没取到（保留上一次的值，不擦掉）。 */
    fun publish(
        state: Int?,
        guide: String?,
        guideAtMs: Long,
        condition: String?,
        location: AidlLocation?,
        locationAtMs: Long,
        latency: Long,
        guideMonoMs: Long,
        locationMonoMs: Long,
        monoMs: Long,
        locationMeasuredMonoMs: Long = 0L,
        generation: Long = connectionGeneration,
    ) {
        val input = synchronized(this) {
            if (!active || generation != connectionGeneration) return
            if (state != null && state != AidlProtocol.FAILED_INT) {
                naviState = state
                /*
                 * 离开导航/巡航 → 清掉 86 的需求与指纹。
                 *
                 * 不清的后果：停导后再进导航，旧指纹还在，第一帧推送"看起来没变化"
                 * 就不会拉那一次 86；而需求版本若留着，会新连接一上来就插一次请求。
                 */
                if (state != 1 && state != 3) {
                    guidanceDemandVersion = 0L
                    guidanceConsumedVersion = 0L
                    lastIntersectionFingerprint = null
                }
            }
            if (guide != null) {
                guideJson = guide
                this.guideAtMs = guideAtMs.coerceAtLeast(this.guideAtMs)
                this.guideMonoMs = guideMonoMs.coerceAtLeast(this.guideMonoMs)
            }
            if (location != null) {
                locationJson = location.toJson()
                this.locationAtMs = locationAtMs.coerceAtLeast(this.locationAtMs)
                this.locationMonoMs = locationMonoMs.coerceAtLeast(this.locationMonoMs)
                this.locationMeasuredMonoMs = locationMeasuredMonoMs
                /*
                 * 观测整份替换：来源=48，坐标系按 type 标注（0/1=GCJ，2=WGS，其它 unknown）。
                 * 只有 0/1 会算距离；unknown 不做"看起来像就先用着"。
                 */
                val root = AidlJson.parse(location.toJson()) as? Map<*, *>
                val type = (root?.get("type") as? Number)?.toInt() ?: -1
                ego = EgoObservation(
                    lat = (root?.get("lat") as? Number)?.toDouble(),
                    lon = (root?.get("lon") as? Number)?.toDouble(),
                    source = "48",
                    datum = when (type) {
                        0, 1 -> "gcj02"
                        2 -> "wgs84"
                        else -> "unknown"
                    },
                    // 必须用单调时钟：snapshotJson 的 now 也是单调值，混用墙钟会让 age 变成负数
                    receivedMonoMs = System.nanoTime() / 1_000_000,
                    generation = connectionGeneration,
                    routeEpoch = routeEpoch,
                    gpsQuality = (root?.get("gpsQuality") as? Number)?.toInt() ?: -1,
                )
            }
            if (condition != null) {
                conditionJson = condition
                conditionSource = "pull"
                conditionAtMs = System.currentTimeMillis()
            }
            latencyMs = latency

            val now = System.currentTimeMillis()
            log.recordPoll(pollSnapshotJson(), now, elapsedMs())
            val (naviDirJson, naviDirMono) = extraWithMono("naviDirection")
            AidlPollInput(
                state = state,
                naviDirectionJson = naviDirJson,
                naviDirectionMonoMs = naviDirMono,
                guideJson = guideJson,
                guideAtMs = this.guideAtMs,
                conditionJson = conditionJson,
                locationJson = locationJson,
                locationAtMs = this.locationAtMs,
                receivedAtMs = now,
                monoMs = monoMs,
                guideMonoMs = this.guideMonoMs,
                locationMonoMs = this.locationMonoMs,
                locationMeasuredMonoMs = this.locationMeasuredMonoMs,
                pushedGuideJson = this.pushedGuideJson,
                pushedGuideAtMs = this.pushedGuideAtMs,
                pushedGuideMonoMs = this.pushedGuideMonoMs,
                laneEvent = this.laneEvent,
                connectionGeneration = generation,
            )
        }
        runCatching { onPoll?.invoke(input) }
    }

    /** 异步拉取结果（24/61/91/56/37）。 */
    /** 明确撤销一个 extras 键（HIDE/结束时要能真删掉，否则页面永远显示上一组）。 */
    @Synchronized
    fun removeExtra(key: String) {
        if (!active) return
        if (key == "naviStateModel") clearHdNavi("empty")
        if (extras.containsKey(key)) extras = extras - key
        extraMonoAtMs.remove(key)
    }

    @Synchronized
    fun putExtra(key: String, json: String?) {
        if (!active || json.isNullOrBlank()) return
        if (isAllZeroGnss(key, json)) return // 全零定位帧会覆盖掉有效值
        if (key == "publishDecision") publishDecisionAtMs = System.currentTimeMillis()
        if (key == "locationMatch") {
            recordLinkTrail(json)
        }
        if (key == "highwayInstruction") {
            highwayInstructionJson = json
            highwayInstructionAtMs = System.currentTimeMillis()
        }
        if (key == "naviStateModel") {
            // 34：HD/AR 导航态。这次就是靠 isHDNavi 翻转才确认进了 HD 态
            hdNaviState = json
            hdNaviAtMs = System.currentTimeMillis()
            hdNaviMonoMs = System.nanoTime() / 1_000_000
            hdNaviGeneration = connectionGeneration
            hdNaviEpoch = routeEpoch
            hdNaviCleared = null
        }
        extras = extras + (key to json)
    }

    /**
     * 定位状态（异步 74）偶尔回一整帧全零：`allSateCount=0 / accuracy=0 / lat=0 / lon=0`。
     * 这不是"定位变差了"，而是没有数据。存下来会把上一帧有效值冲掉。
     */
    private fun isAllZeroGnss(key: String, json: String): Boolean {
        if (key != "locationStatusAsync") return false
        val info = (AidlJson.parse(json) as? Map<*, *>)?.get("gnssStatusInfo") as? Map<*, *> ?: return false
        fun zero(name: String) = ((info[name] as? Number)?.toDouble() ?: 0.0) == 0.0
        return zero("allSateCount") && zero("accuracy") && zero("latitude") && zero("longitude")
    }

    /** 异步通道返回失败（`onFail` / 超时）：页面要能看出是"取不到"而不是"取到空"。 */
    fun onPullFail(key: String, errorCode: Int = 0, message: String = "") {
        if (!active) return
        extraFails = extraFails + (key to ((extraFails[key] ?: 0L) + 1))
        putAsyncStat(key, "fail", errorCode, message)
    }

    /** 返回了空载荷：不是失败，但也不是数据。 */
    fun onPullEmpty(key: String) {
        if (!active) return
        putAsyncStat(key, "empty", 0, "")
    }

    fun onPullParseError(key: String, message: String) {
        if (!active) return
        extraFails = extraFails + (key to ((extraFails[key] ?: 0L) + 1))
        putAsyncStat(key, "parse_error", 0, message)
    }

    /** 请求超时：服务端没回调。这条必须能看见，否则接口会"静悄悄地停更"。 */
    fun recordAsyncTimeout(code: Int, requestId: Long) {
        if (!active) return
        val key = com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlAsyncRequests.KEYS[code] ?: return
        extraFails = extraFails + (key to ((extraFails[key] ?: 0L) + 1))
        putAsyncStat(key, "timeout", 0, "req#$requestId")
    }

    /** 请求 transact 失败（服务端未受理）。 */
    fun recordAsyncFail(code: Int, requestId: Long) {
        if (!active) return
        val key = com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlAsyncRequests.KEYS[code] ?: return
        putAsyncStat(key, "transact_fail", 0, "req#$requestId")
    }

    /** 迟到回调：槽位已易主或连接已换代，结果被拒收。 */
    fun recordAsyncStale(key: String, requestId: Long) {
        if (!active) return
        staleAsyncDrops += 1
        putAsyncStat(key, "stale", 0, "req#$requestId")
    }

    private fun putAsyncStat(key: String, status: String, errorCode: Int, message: String) {
        asyncStats[key] = AsyncStat(status, errorCode, message, System.currentTimeMillis())
    }

    internal data class AsyncStat(
        val status: String,
        val errorCode: Int,
        val message: String,
        val atMs: Long,
    )

    private val asyncStats = java.util.concurrent.ConcurrentHashMap<String, AsyncStat>()

    /**
     * 异步拉取也进录制，便于和推送对照（kind=pull）。
     *
     * 同步空结果保留为 null，不制造失败。异步失败用 recordPullOutcome 留错误码。
     */
    fun recordPull(code: Int, json: String?) {
        if (!active) return
        val payload = json ?: "null"
        log.recordPull(code, payload, System.currentTimeMillis(), elapsedMs())
    }

    /**
     * 17 个回调统一入口。
     *
     * 73/74 仍单独成卡（页面要给灯态和大字号），其余全部进「回调通道」表 ——
     * 以前这些回调被直接丢弃，等于白丢车道线、NMEA、当前路名这些数据。
     */
    /**
     * @param code 事务号（1..17）
     * @param arg  `INT_STRING` 的业务码（73/74）；其它为 -1
     */
    fun onCallback(code: Int, arg: Int, json: String, summary: String, generation: Long = connectionGeneration) {
        var producedLane: AidlLaneEvent? = null
        var producedYaw: YawObservation? = null
        var routeEvent = false
        /** 成功重算（RouteEventModel）也是一次换代；与 47/48 共用同一个入口 */
        var routeRecalculated = false
        synchronized(this) {
            if (!active || generation != connectionGeneration) return
            val now = System.currentTimeMillis()
            // 事务9的业务码与事务号分开保存。
            if (code == AidlCallbacks.AUTO_STATUS_DETAIL) {
                when (arg) {
                    AidlProtocol.CODE_TRAFFIC_LIGHT -> if (json.isNotBlank()) {
                        lightsJson = json
                        lightSeq += 1
                        lightEvent = AidlLightEvent(lightSeq, json, now, System.nanoTime() / 1_000_000)
                        // 气泡层：linkId/point/引导线标记（eventData 只留摘要，原字节仍在 NDJSON）
                        hdBubbles = AidlHdBubble.parse(json)
                        hdIsHd = (AidlJson.parse(json) as? Map<*, *>)?.get("isHd") as? Boolean
                        hdAtMs = now
                    }
                    AidlProtocol.CODE_LOCATION_STATUS -> {
                        if (json.isNotBlank()) locationStatusJson = json
                        locationStatusAtMs = now
                    }
                }
            }
            if (code == AidlCallbacks.ENTRANCE_EXIT) {
                /*
                 * 空串是"离开这个场景"的显式信号：清掉，不要留着上一条隧道。
                 * 非空的坏 JSON 则**不动旧值** —— 一份解析不出来的帧不该把好事实打掉。
                 */
                if (json.isBlank()) {
                    entranceExit = null
                } else {
                    val map = AidlJson.parse(json) as? Map<*, *>
                    val action = (map?.get("action") ?: map?.get("mAction")) as? Number
                    val type = (map?.get("type") ?: map?.get("mType")) as? Number
                    if (action != null || type != null) {
                        entranceExit = EntranceExitEvent(
                            action = action?.toInt(),
                            type = type?.toInt(),
                            atMs = now,
                            monoMs = System.nanoTime() / 1_000_000,
                        )
                    }
                }
            }
            if (code == AidlCallbacks.ROUTE_LINK && json.isNotBlank()) {
            // 15 的数据本来就会进 NDJSON；这里额外留一份结构摘要给页面
            routeLinkJson = json
            routeLinkAtMs = now
            routeLinkSeq += 1
            routeLinkCount = ((AidlJson.parse(json) as? Map<*, *>)?.get("linkList") as? List<*>)?.size ?: 0
        }
        if (code == AidlCallbacks.NAVI_GUIDE && json.isNotBlank()) {
                pushedGuideJson = json
                pushedGuideAtMs = now
                pushedGuideMonoMs = System.nanoTime() / 1_000_000
                // 1Hz 推送是判"86 内容可能失效"最准的信号（路口类型/路名变化）
                noteGuidanceInvalidation(json)
            }
            if (code == AidlCallbacks.NAVI_INFO) {
                val type = summary.ifBlank { "unlabeled" }
                if (type == "CameraUpdateModel" && json.isNotBlank()) {
                    camerasJson = json
                    camerasAtMs = now
                }
                if (type == "RouteEventModel" && json.isNotBlank()) {
                    routeModelJson = json
                    routeModelSeq += 1
                    /*
                     * 只认「明确成功」的重算（isRouteSucc && resultCode==0）。
                     *
                     * **按时间窗去重，不能按内容**：实测 6 次成功重算的载荷**完全相同**
                     * （只有 eventType/isRouteSucc/resultCode/routeType/protocolID，没有 routeId），
                     * 用 JSON 指纹会把后面 5 次真实换代全部误判成重复。
                     */
                    val verdict = RouteModelSignal.of(json)
                    if (verdict != null && verdict.success &&
                        RouteModelSignal.acceptsSuccess(now, lastRouteModelSuccessAtMs, ROUTE_MODEL_DEDUPE_MS)
                    ) {
                        lastRouteModelSuccessAtMs = now
                        lastRouteModelKey = verdict.key
                        routeRecalculated = true
                    }
                }
                if (type == "YawEventModel" && json.isNotBlank()) {
                    /*
                     * 偏航：反编译常量为准（TYPE_START=2 / TYPE_END=3 / TYPE_ERROR=1 / TYPE_INVALID=-1）。
                     * 真机 6 组 2→3 配对，且每个 2 之后 465~726ms 必有一次成功重算。
                     *
                     * 只有明确事件才推进 seq/时间；识别失败只进诊断槽
                     * （否则 Bridge 会看到"新序号 + 旧值"，把几分钟前的偏航当成刚发生重写一遍）。
                     */
                    val verdict = YawSignal.of(json)
                    if (verdict != null) {
                        producedYaw = yaw.onEvent(
                            verdict = verdict,
                            wallMs = now,
                            monoMs = System.nanoTime() / 1_000_000,
                            generation = generation,
                        )
                    }
                }
                if (type == "SpeedLimitZoneInfoModel" && json.isNotBlank()) {
                    /*
                     * 只记账：序号 + 原始接收时刻 + 连接代次。
                     * 7714 语义（要不要绑路线、TTL）由 Bridge 判定，这里不做。
                     */
                    zoneSeq += 1
                    zoneMonoMs = System.nanoTime() / 1_000_000
                    zoneGeneration = generation
                }
                if (type == "LineInfoModel") {
                    // 空串是明确隐藏，必须形成撤销事件。
                    laneSeq += 1
                    val kind = if (json.isBlank()) LaneEventKind.HIDE else LaneEventKind.SHOW
                    val laneMono = System.nanoTime() / 1_000_000
                    /*
                     * 偏航后重建标记（2026-11-27）：实测每次 YawEventModel（2/3 成对）
                     * 完成后 ≤1s 必跟一条 LineInfoModel 更新 —— 偏航重算会重建车道图。
                     * 打标记是为了区分"常规引导"与"偏航重建"的瞬时状态，
                     * 避免把重算后的一帧误读成稳定推荐。
                     */
                    val yawObs = yaw.observation()
                    val afterYaw = yawObs != null &&
                        yawObs.generation == generation &&
                        yawObs.receivedMonoMs > 0 &&
                        laneMono - yawObs.receivedMonoMs in 0..AFTER_YAW_WINDOW_MS
                    laneEvent = AidlLaneEvent(
                        seq = laneSeq,
                        kind = kind,
                        json = json,
                        atMs = now,
                        monoMs = laneMono,
                        connectionGeneration = generation,
                        afterYaw = afterYaw,
                    )
                    if (kind == LaneEventKind.SHOW) {
                        recordLaneSymbols(json, laneMono)
                        noteRecommendation(json, laneSeq, now, laneMono, generation, afterYaw)
                    }
                    producedLane = laneEvent
                }
                val prev = naviUpdates[type]
                naviUpdates = naviUpdates + (
                    type to CallbackState(
                        code = code, arg = arg, atMs = now, json = json,
                        summary = type, count = (prev?.count ?: 0) + 1,
                    )
                )
            }
            val previous = callbacks[code]
            callbacks = callbacks + (
                code to CallbackState(
                    code = code, arg = arg, atMs = now, json = json,
                    summary = summary, count = (previous?.count ?: 0) + 1,
                )
            )
            routeEvent = code == AidlCallbacks.AUTO_STATUS_DETAIL &&
                (arg == ROUTE_LIST_CALCULATED || arg == ROUTE_SELECTED)
            lastPushCode = if (code == AidlCallbacks.AUTO_STATUS_DETAIL && arg > 0) arg else code
            lastPushAtMs = now
            log.recordPush(lastPushCode ?: code, json, now, elapsedMs(), summary)
        }
        // 通知在状态锁外：Bridge 可以回写路线纪元，但不能形成 Hub→Bridge→Hub 锁环。
        producedLane?.let { event -> runCatching { onLaneEvent?.invoke(event) } }
        /*
         * 偏航必须**事件驱动**送达 Bridge，不能等下一次轮询：
         * 实测顺序是"偏航开始 → 664ms 后重算成功 → 164ms 后轮询"，
         * 轮询时路线边界已推进，按边界判会把开始事件当成旧路线丢掉，
         * 于是 off_route 永远发不出去（车端只能继续追旧路线）。
         */
        producedYaw?.let { obs -> runCatching { onYawEvent?.invoke(obs) } }
        if ((routeEvent || routeRecalculated) && generation == connectionGeneration) {
            // 47/48 用业务码；成功重算没有业务码，用一个明确不会撞号的标记
            val signal = if (routeEvent) arg else ROUTE_MODEL_RECALCULATED
            onRouteEvent?.invoke(signal)
            onRouteChanged?.invoke(signal)
        }
    }

    /**
     * 健康摘要（只读、无载荷）：给统一 8088 的 `/health` 用。
     *
     * 与 [snapshotJson] 刻意分开：健康检查不该把导航数据整包搬一遍，
     * 也不该因为页面在看健康而触发任何业务回调。
     */
    internal fun healthSummary(): String = buildString {
        append("{\"registered\":true,\"active\":").append(active)
        append(",\"connected\":").append(connected)
        append(",\"incompatible\":").append(incompatible)
        append(",\"state\":").append(naviState ?: -1)
        append(",\"error\":").append(error?.let(AidlJson::quote) ?: "null")
        append('}')
    }

    fun snapshotJson(): String {
        val now = System.currentTimeMillis()
        // 单调时钟单列一份：给"年龄/距离资格"这类计算用，避免与墙钟混算
        val monoNow = System.nanoTime() / 1_000_000
        val status = log.status(now)
        val snapshotExtras = extras
        val snapshotCallbacks = callbacks
        /*
         * 灯态在函数入口抓一次（2026-11-25 修 bug）。
         *
         * `currentLightsText()` 每次调用都会重新读 `lightEvent` 并重算新鲜度；
         * 原来 `lights` 和 `lightsText` 各调一次，1Hz 灯态回调若正好插在两次之间，
         * 同一份快照就会出现"lights 有值、lightsText 为 null"的自相矛盾。
         */
        val lightAtBuild = lightEvent
        val lightsTextAtBuild = currentLightsText()
        return buildString {
            append('{')
            append("\"active\":").append(active)
            append(",\"connected\":").append(connected)
            append(",\"incompatible\":").append(incompatible)
            append(",\"error\":").append(error?.let(AidlJson::quote) ?: "null")
            append(",\"state\":").append(naviState ?: -1)
            // 86 是否处于"路口临近加速"窗口：8088 用它验证加密有没有真的生效
            append(",\"guidanceBoost\":").append(false)
            // 86 的按需拉取需求：true = 有"内容可能失效"的变化等着下次轮询拉一次
            append(",\"guidanceDemand\":").append(pendingGuidanceVersion() != null)
            append(",\"latencyMs\":").append(latencyMs)
            append(",\"uptimeMs\":").append(if (startedAtMs == 0L) 0 else now - startedAtMs)
            append(",\"guide\":").append(rawOrNull(guideJson))
            append(",\"condition\":").append(rawOrNull(conditionJson))
            append(",\"location\":").append(rawOrNull(locationJson))
            append(",\"lights\":").append(
                if (lightsTextAtBuild != null) displayJson(lightAtBuild?.json) else "null",
            )
            // 灯色语义 3红/5绿/7黄 已在 AidlLights 里定死；这里给一句人话摘要，
            // 页面大字和日志列表都用它，避免两边各写一套映射。
            // 页面/接口一律走带 TTL 的入口，不能绕过它直接读缓存
            append(",\"lightsText\":").append(lightsTextAtBuild?.let(AidlJson::quote) ?: "null")
            append(",\"locationStatus\":").append(displayJson(locationStatusJson))
            append(",\"extras\":{")
            snapshotExtras.entries.forEachIndexed { index, entry ->
                if (index > 0) append(',')
                append(AidlJson.quote(entry.key)).append(':').append(displayJson(entry.value))
            }
            append('}')
            append(",\"naviUpdates\":[")
            naviUpdates.entries.sortedBy { it.key }.forEachIndexed { index, entry ->
                if (index > 0) append(',')
                val item = entry.value
                append("{\"type\":").append(AidlJson.quote(entry.key))
                append(",\"count\":").append(item.count)
                append(",\"at\":").append(item.atMs)
                append(",\"ageMs\":").append((now - item.atMs).coerceAtLeast(0))
                append(",\"size\":").append(item.json.length)
                append(",\"preview\":").append(AidlJson.quote(previewOf(item.json)))
                append('}')
            }
            append(']')
            // 四串含推荐位，不含自车车道位置；24/回调5 只有图标名。
            append(",\"lineInfo\":").append(displayJson(naviUpdates["LineInfoModel"]?.json))
            // push8 另外三种 model 的完整原文：给 8088 补表/核对用，不参与任何发布决策
            append(",\"speedLimitZone\":").append(displayJson(naviUpdates["SpeedLimitZoneInfoModel"]?.json))
            append(",\"startStop\":").append(displayJson(naviUpdates["StartStopEventModel"]?.json))
            append(",\"yaw\":").append(displayJson(naviUpdates["YawEventModel"]?.json))
            /*
             * 偏航状态单独给：页面必须按 `yawAgeMs` 判断新鲜度，
             * 不能因为"字段有值"就认定当前正在偏航（旧事件会一直躺在缓存里）。
             */
            val yawObs = yaw.observation()
            append(",\"yawActive\":").append(yawObs?.active?.toString() ?: "null")
            append(",\"yawEventType\":").append(yawObs?.eventType ?: -1)
            append(",\"yawAgeMs\":").append(
                yawObs?.receivedWallMs?.takeIf { it > 0 }?.let { (now - it).coerceAtLeast(0) } ?: -1,
            )
            append(",\"yawSeq\":").append(yawObs?.seq ?: 0)
            // 识别失败单独一格：它是"没拿到状态"，不能和前一次明确状态混在一起看
            append(",\"yawErrorType\":").append(yaw.lastError().first)
            append(",\"yawErrorAgeMs\":").append(
                yaw.lastError().second.takeIf { it > 0 }?.let { (now - it).coerceAtLeast(0) } ?: -1,
            )
            append(",\"laneSymbols\":").append(laneSymbolsJson())
            /*
             * 推荐车道事件（2026-11-27）：把"推荐第几条"和"当时距路口多远"配在一起。
             * `weakPair=true` 表示两源时差 >2s，只能当标定参考、不能当结论。
             */
            append(",\"recommendation\":").append(recommendationJson(monoNow))
            // 最近一条车道图是不是偏航重建的（区分常规引导与重算瞬时）
            append(",\"laneAfterYaw\":").append(laneEvent?.afterYaw == true)
            append(",\"laneSeqNo\":").append(laneEvent?.seq ?: 0)
            // 页面判定要按年龄而不是"有没有值"：缓存转交的旧值会看起来是新的
            append(",\"rawState\":").append(naviState)
            val light = lightAtBuild
            val lightAgeMs = light?.let { (monoNow - it.monoMs).coerceAtLeast(0) } ?: -1
            append(",\"lightsAgeMs\":").append(lightAgeMs)
            append(",\"lightSeq\":").append(light?.seq ?: 0)
            append(",\"guideAgeMs\":").append(if (guideAtMs > 0) (now - guideAtMs).coerceAtLeast(0) else -1)
            append(",\"locationAgeMs\":").append(if (locationAtMs > 0) (now - locationAtMs).coerceAtLeast(0) else -1)
            append(",\"staleAsyncDrops\":").append(staleAsyncDrops)
            append(",\"locationRepeatReads\":").append(locationRepeatReads)
            append(",\"locationMissingTime\":").append(locationMissingTime)
            append(",\"locationTimeBackwards\":").append(locationTimeBackwards)
            append(",\"guideConflicts\":").append(guideConflicts)
            append(",\"locationMeasuredAgeMs\":").append(
                if (locationMeasuredMonoMs > 0) {
                    (System.nanoTime() / 1_000_000 - locationMeasuredMonoMs).coerceAtLeast(0)
                } else {
                    -1
                },
            )
            append(",\"roadClass\":").append(roadClassJson())
            append(",\"linkTrail\":").append(linkTrailJson(now))
            append(",\"publishDecisionAgeMs\":").append(
                if (publishDecisionAtMs > 0) (now - publishDecisionAtMs).coerceAtLeast(0) else -1,
            )
            append(",\"conditionSource\":").append(AidlJson.quote(conditionSource ?: ""))
            append(",\"conditionAgeMs\":").append(if (conditionAtMs > 0) (now - conditionAtMs).coerceAtLeast(0) else -1)
            append(",\"highwayInstruction\":").append(highwayJson(now))
            append(",\"hdBubbles\":").append(hdBubblesJson(monoNow))
            // 稳定值来自 34 NaviState（实测 12 true / 2 false）；
            // push74 每秒成对推 false/true（662 帧翻 435 次），直接展示会恒为 true，语义失效。
            append(",\"hdIsHd\":").append(hdStableIsHd()?.toString() ?: "null")
            append(",\"hdIsHdRaw\":").append(hdIsHd?.toString() ?: "null")
            append(",\"hdIsHdSource\":").append(AidlJson.quote(if (hdStableIsHd() != null) "naviState34" else "none"))
            append(",\"hdLinkCount\":").append(
                hdBubbles.mapNotNull { it.linkId }.filter { it > 0 }.distinct().size,
            )
            append(",\"hdAgeMs\":").append(if (hdAtMs > 0) (now - hdAtMs).coerceAtLeast(0) else -1)
            append(",\"hdNavi\":").append(hdNaviJson())
            append(",\"routeLink\":").append(routeLinkJson(now))
            append(",\"camerasAgeMs\":").append(if (camerasAtMs > 0) (now - camerasAtMs).coerceAtLeast(0) else -1)
            append(",\"cameras\":").append(camerasSummary())
            append(",\"cameraTypes\":").append(cameraTypeCounts())
            append(",\"asyncStats\":{")
            asyncStats.entries.sortedBy { it.key }.forEachIndexed { i, e ->
                if (i > 0) append(',')
                append(AidlJson.quote(e.key)).append(":{\"status\":")
                    .append(AidlJson.quote(e.value.status))
                    .append(",\"code\":").append(e.value.errorCode)
                    .append(",\"msg\":").append(AidlJson.quote(e.value.message))
                    .append(",\"ageMs\":").append((now - e.value.atMs).coerceAtLeast(0))
                    .append('}')
            }
            append('}')
            append(",\"asyncLatency\":{")
            asyncLatency.entries.sortedBy { it.key }.forEachIndexed { i, e ->
                if (i > 0) append(',')
                append("\"").append(e.key).append("\":").append(e.value)
            }
            append('}')
            append(",\"routeEpoch\":").append(routeEpoch)
            append(",\"extrasFail\":{")
            extraFails.entries.forEachIndexed { index, entry ->
                if (index > 0) append(',')
                append(AidlJson.quote(entry.key)).append(':').append(entry.value)
            }
            append('}')
            append(",\"callbacks\":[")
            snapshotCallbacks.values.sortedBy { it.code }.forEachIndexed { index, item ->
                if (index > 0) append(',')
                append("{\"code\":").append(item.code)
                append(",\"name\":").append(AidlJson.quote(AidlCallbacks.name(item.code)))
                append(",\"label\":").append(AidlJson.quote(AidlCallbacks.label(item.code)))
                append(",\"at\":").append(item.atMs)
                append(",\"ageMs\":").append((now - item.atMs).coerceAtLeast(0))
                append(",\"count\":").append(item.count)
                append(",\"size\":").append(item.json.length)
                append(",\"arg\":").append(item.arg)
                append(",\"summary\":").append(AidlJson.quote(item.summary))
                append(",\"preview\":").append(AidlJson.quote(previewOf(item.json)))
                append('}')
            }
            append(']')
            append(",\"lastPush\":")
            if (lastPushCode == null) {
                append("null")
            } else {
                append("{\"code\":").append(lastPushCode)
                append(",\"at\":").append(lastPushAtMs)
                append(",\"ageMs\":").append((now - lastPushAtMs).coerceAtLeast(0))
                append('}')
            }
            append(",\"log\":{\"count\":").append(status.count)
            append(",\"capacity\":").append(status.capacity)
            append(",\"evicted\":").append(status.evicted)
            append(",\"poll\":").append(status.poll)
            append(",\"pull\":").append(status.pull)
            append(",\"push\":").append(status.push)
            append(",\"lastAgeMs\":").append(status.lastAgeMs)
            append('}')
            append(",\"recentPush\":[")
            log.snapshot(kind = "push", limit = RECENT_PUSH).forEachIndexed { index, entry ->
                if (index > 0) append(',')
                append("{\"seq\":").append(entry.seq)
                append(",\"t\":").append(entry.wallMs)
                append(",\"code\":").append(entry.code)
                append(",\"payload\":").append(displayJson(entry.payload))
                append('}')
            }
            append(']')
            append(",\"now\":").append(now)
            append('}')
        }
    }

    /** 轮询那一行日志的 payload：只放四个取值，不带连接状态。 */
    private fun pollSnapshotJson(): String = buildString {
        append('{')
        append("\"state\":").append(naviState ?: -1)
        append(",\"latencyMs\":").append(latencyMs)
        append(",\"guide\":").append(rawOrNull(guideJson))
        append(",\"condition\":").append(rawOrNull(conditionJson))
        append(",\"location\":").append(rawOrNull(locationJson))
        append('}')
    }

    /** 已经是 JSON 文本就直接嵌，避免嵌套成字符串（`jq .guide.nextIntersectionType` 才可用）。 */
    private fun rawOrNull(raw: String?): String =
        if (raw.isNullOrBlank()) "null"
        else if (AidlJson.parse(raw) != null) raw
        else AidlJson.quote(raw)

    /**
     * 给页面看的版本：压缩成单行 + **去掉 `eventData`**。
     *
     * `eventData` 是腾讯自己塞的 protobuf 字节数组（一盏灯几百个 int），
     * 一条 74 能到 13 KB。页面 1 Hz 刷还要带事件列表，不摘掉每秒要传 100 KB+。
     * 原始内容仍完整留在录制日志里，研究时下载 NDJSON 即可。
     */
    private fun displayJson(raw: String?): String {
        if (raw.isNullOrBlank()) return "null"
        val parsed = AidlJson.parse(raw) ?: return AidlJson.quote(raw)
        return AidlJson.write(withoutEventData(parsed))
    }

    private fun withoutEventData(value: Any?): Any? = when (value) {
        is Map<*, *> -> LinkedHashMap<Any?, Any?>(value.size).apply {
            for ((key, item) in value) if (key != "eventData") put(key, withoutEventData(item))
        }
        is List<*> -> value.map { withoutEventData(it) }
        else -> value
    }

    /** 回调表的预览：压平换行、截断，避免 /api 被一条 NMEA 撑大。 */
    private fun previewOf(json: String): String {
        if (json.isBlank()) return ""
        val compact = AidlJson.parse(json)?.let(AidlJson::write) ?: json
        val flat = compact.replace('\n', ' ').replace('\r', ' ')
        return if (flat.length <= PREVIEW_CHARS) flat else flat.take(PREVIEW_CHARS) + "…"
    }

    private fun elapsedMs(): Long = (System.nanoTime() - startedNanos) / 1_000_000

    private companion object {
        /**
         * HD 状态的展示容错窗口。
         *
         * 34 的采集周期是 30 秒（导航/巡航都查），给 45 秒窗口：既不会因为一次失败立刻变"过期"，
         * 也不会把几分钟前的旧值当当前值。
         */
        const val HD_NAVI_TTL_MS = 45_000L

        /**
         * 偏航后多久内的车道图算"偏航重建"。
         *
         * 实测每次 YawEventModel（2/3 成对）完成后 ≤1s 必跟一条 LineInfoModel 更新，
         * 5s 是给重算链路留的余量。阈值先拍，攒样本后再校准。
         */
        const val AFTER_YAW_WINDOW_MS = 5_000L

        /** 定位观测有效期：超过它就不再拿它算"到气泡的直线距离" */
        const val EGO_TTL_MS = 3_000L

        /** link 轨迹上限：600 帧 ≈ 10 分钟 1Hz，够一次路口群 */
        const val LINK_TRAIL_MAX = 600

        /** 页面只取最近 40 条，避免 /api 变胖 */
        const val LINK_TRAIL_PREVIEW = 40

        /** NDJSON 里给路况推送用的 code：与轮询 42 同名，靠 label 区分来源 */
        const val ROAD_CONDITION_LOG_CODE = 42

        /** 灯态有效期：秒级事实，超过它就不再当"当前灯" */
        const val LIGHT_TTL_MS = 3_000L

        /**
         * 双源对齐窗口（code8 四串 vs code24 drawable）：±1.5s。
         *
         * 与历史人工对齐口径一致（39 帧样本里 33~39 命中，未命中的全是路口切换的 1.2s
         * 时间错位）。窗口放宽只会把"不同路口的两组"比出假不一致。
         */
        const val ALIGN_WINDOW_MS = 1_500L

        /**
         * 只在"标定期异常"上打日志用（recommend×flag 冲突首现）。
         *
         * Hub 平时不打日志 —— 它每秒被调几十次，任何一行 info 都会把 logcat 冲掉，
         * 所以这里只留一个 tag，不做通用日志出口。
         */
        const val TAG = "TencentAidlHub"

        /** SdkAutoStatus：方案计算完成 */
        /** RouteEventModel 成功重算的换代信号（不是 47/48，也不会与业务码撞号） */
        const val ROUTE_MODEL_RECALCULATED = -100

        /**
         * 成功重算的去重窗口。
         *
         * 载荷无 routeId（6 次成功的 JSON 逐字节相同），只能靠时间区分"重复回调"与"两次真重算"。
         * 3 秒是**错的**：实测 2026-11-23 17:57 那一段里两次真实重算相隔 **2237ms**
         * （`…605588` 与 `…607825`），第二次会被静默吞掉 —— 于是不换代、继续沿用旧路线事实。
         *
         * 800ms 的依据：同一事件的重复回调是毫秒级连推；真实连续重算最小间隔 2237ms。
         * 这个窗口只吸收前者。有身份（routeId）时优先用身份，见 [RouteModelSignal]。
         */
        private const val ROUTE_MODEL_DEDUPE_MS = 800L

        const val ROUTE_LIST_CALCULATED = 47
        /** SdkAutoStatus：选定方案 */
        const val ROUTE_SELECTED = 48
        const val RECENT_PUSH = 8
        const val PREVIEW_CHARS = 160
    }
}
