package com.jixiexiaoge.drivingassist.tencentcar

import com.jixiexiaoge.drivingassist.data.DashboardMetric
import com.jixiexiaoge.drivingassist.data.DashboardPanel

internal data class TencentCarObservation(
    val packet: TencentCarPacket,
    /** 收到广播的单调时刻（诊断/冷却用） */
    val atMs: Long,
    val sender: String?,
    val signatureFiltered: Boolean,
    /**
     * 收到广播的墙钟。**必须放在最后并带默认值**：既有测试/调用按位置传参，
     * 插在中间会把 sender 挤到 wallMs 位上（编译期就炸，已踩）。
     */
    val wallMs: Long = System.currentTimeMillis(),
) {
    val frame: TencentCarBroadcast? get() = packet.frame

    /** 只有 ACCEPTED / RETRACTED 才算「有可用数据」 */
    val usable: Boolean get() = packet.outcome.usable
}

/**
 * 一条本地事件记录，仅用于复盘，不参与任何实时显示。
 *
 * 刻意只保留枚举、类型码与三个原始串；不存目的地、坐标或整包 Extras。
 */
internal data class TencentEventRecord(
    val seq: Long,
    /** 本地会话代次：本地自增计数，**不是**腾讯提供的路线 ID，不能用来证明迟到包归属 */
    val session: Long,
    val type: Int?,
    val subtype: Int?,
    val outcome: TencentCarOutcome,
    val atMs: Long,
    val detail: String,
)

/**
 * 一条 2002 引导样本，只用于给 2001 取证做**临近对照**。
 *
 * 刻意只留原始转向码与动作距离：不存道路名、目的地、坐标或整包。
 */
internal data class TencentGuideSample(
    val atMs: Long,
    val session: Long,
    val direction: Int?,
    val distanceM: Int?,
) {
    fun summary(gapMs: Long): String {
        val parts = buildList {
            direction?.let { add("转向码=$it") }
            distanceM?.let { add("动作距离=${it}m") }
            add("Δ=${gapMs}ms")
        }
        return parts.joinToString(" ")
    }
}

/**
 * 一路下来才看得出的事实（不是单帧观测）。
 *
 * 全部来自 2000 事件帧与 2002 引导帧，**不跨会话继承**（新会话从空开始）。
 * 依据是 2026-11-20 的两份真机日志：
 * - `2000/5` 的 TAG = 备选路线名（`大众常走;夜间大路;备选三;`，**名字随场景变**）；
 * - `10`→`11` 之间是「多方案选择中」，实测 8.3~8.9 秒；
 * - `rg_on_total_distance` 是**首规划长度**，重规划后不更新，到达时归零；
 * - `rg_on_current_road_limit=0` 是「未报」，`rg_on_over_speed` 在限速未知时
 *   几乎恒为 true（两份样本 113/160、33/183），**不能拿来判超速**；
 * - 重规划**双向**都会跳：骤增（+337/+795）与骤减（−233）都出现过。
 */
internal data class TencentRouteFacts(
    /** 2000/5 的原串，展示时再拆 */
    val routeOptions: String? = null,
    /** 双向跳变计数的重规划次数 */
    val reroutes: Int = 0,
    val lastDistToDestM: Int? = null,
    /** 上一次引导帧的时刻：算"这段时间最多能走多远"，用来剔除物理上不可能的跳变 */
    val lastGuidanceAtMs: Long? = null,
    val lastLimitKph: Int? = null,
    val lastOverSpeed: Boolean? = null,
    /**
     * 2002 `rg_on_current_speed` 的车速（km/h）。
     *
     * 2026-11-26 新增：`rg_on_over_speed` 是**原始布尔**，限速未知（limit=0）时
     * 241 帧照样报 true（车速 2~8km/h 也报）。要判"真超速"必须拿车速和限速自己比。
     */
    val lastSpeedKph: Float? = null,
    /** 最近一帧的方向码 / 路名：只作为重规划的旁证，不参与判定 */
    val lastDirection: Int? = null,
    val lastRoadName: String? = null,
)

internal class TencentCarDiagnostics private constructor(
    private val latest: Map<Int, TencentCarObservation>,
    private val history: List<TencentEventRecord>,
    /** 2002 的滚动窗口：只留最近几条，**不占历史环**，免得把 2001 边界挤掉 */
    private val guides: List<TencentGuideSample>,
    private val session: Long,
    private val nextSeq: Long,
    private val received: Long,
    private val usable: Long,
    private val rejected: Long,
    private val lastOutcome: String,
    /** 最近一条 2001 的结论：用于区分「没收到」和「收到了但字段不完整」 */
    private val laneOutcome: TencentCarOutcome?,
    /**
     * 本趟导航的目的地（2000/6|22 回吐）。
     *
     * 必须**跨帧保留**：目的地只在导航开始那一帧出现，而 2000/12 每秒都在刷同一个
     * `latest[2000]` 槽，如果从槽里现取，1 秒后就取不到了。导航结束（2/7/23/26）清空。
     */
    private val destination: TencentDestination?,
    /** 跨帧累积的路线事实：备选路线 / 重规划次数 / 最近限速与超速原值 */
    private val facts: TencentRouteFacts,
    /**
     * 合法但本版本**未解析**的类型（1054、2003 等）。
     *
     * 必须与"拒收"分开：1054 是腾讯正常推送的事件（STATUS=33/34），
     * 计进 reject 会让面板看起来像在丢包。实测一份 12 分钟日志里 11 条 1054
     * 全被算成了拒收。
     */
    private val unrecognized: Long,
    /** 显式阶段：未开始 / 规划 / 多方案 / 导航中 / 已到达 / 巡航中 / 已结束 */
    private val phase: TencentNavPhase,
    private val phaseSinceMs: Long,
    private val phaseEvidence: String,
) {
    constructor() : this(
        emptyMap(), emptyList(), emptyList(),
        0L, 0L, 0L, 0L, 0L, "尚未收到广播", null, null, TencentRouteFacts(),
        0L, TencentNavPhase.IDLE, 0L, "尚未收到导航事件",
    )

    /**
     * 记一条包。
     *
     * 关键约束：**不能用空包、坏包续原数据的期限**——`latest` 只在 [TencentCarOutcome.usable]
     * 时更新。2000 的导航边界会清空实时槽，因为那些槽描述的是上一条路线。
     */
    fun withObservation(event: TencentCarObservation): TencentCarDiagnostics {
        val packet = event.packet
        val frame = packet.frame
        val type = packet.type
        val subtype = frame?.observations?.get("TYPE")?.toIntOrNull()
        val boundary = type == 2000 && subtype in NAVIGATION_BOUNDARIES
        val nextSession = if (boundary) session + 1 else session
        val nextLatest = when {
            // 导航边界：撤掉实时槽，只保留这条边界本身，便于面板显示「最近广播类型」
            boundary -> mapOf(2000 to event)
            packet.outcome.usable && type != null -> (latest - type) + (type to event)
            else -> latest
        }
        // 2002 只进滚动窗口（限频），不进历史环：否则长路线会把 2001 边界挤光
        val nextGuides = when {
            boundary -> emptyList()
            type == 2002 && packet.outcome == TencentCarOutcome.ACCEPTED -> {
                val rateLimited = guides.lastOrNull()?.let { event.atMs - it.atMs < GUIDE_MIN_INTERVAL_MS } == true
                if (rateLimited) guides else (guides + TencentGuideSample(
                    event.atMs, nextSession,
                    frame?.observations?.get("rg_on_direction")?.toIntOrNull(),
                    frame?.observations?.get("rg_on_distance")?.toIntOrNull(),
                )).takeLast(GUIDE_CAPACITY)
            }
            else -> guides
        }
        // 2001 取证时附上同会话、短窗口内最近的 2002 摘要
        val guide = if (type == 2001) nearestGuide(event.atMs, nextSession) else null
        val record = recordOf(event, subtype, nextSession, guide)
        val nextHistory = if (record == null) history
        else (history + record).takeLast(HISTORY_CAPACITY)
        // 阶段迁移先于事实累积：重规划只允许发生在 NAVIGATING
        val nextPhase = TencentNavPhaseMachine.next(phase, type, subtype)
        val phaseAfter = nextPhase ?: phase
        return TencentCarDiagnostics(
            nextLatest, nextHistory, nextGuides, nextSession, nextSeq + 1,
            received + 1,
            usable + if (packet.outcome.usable) 1 else 0,
            // 拒收只算"坏包"：类型缺失 / 字段不完整 / 键冲突
            rejected + if (packet.outcome.usable ||
                packet.outcome == TencentCarOutcome.UNSUPPORTED) 0 else 1,
            "${packet.outcome.wire} · ${packet.reason}",
            laneOutcome = when {
                type != 2001 -> if (boundary) null else laneOutcome
                else -> packet.outcome
            },
            destination = when {
                // 导航开始：带上新的目的地（可能为空，空就不覆盖上一趟 —— 由结束事件负责清）
                frame?.destination != null -> frame.destination
                type == 2000 && subtype in TencentDestinations.END_SUBTYPES -> null
                else -> destination
            },
            facts = nextFacts(event, subtype, phaseAfter),
            unrecognized = unrecognized + if (packet.outcome == TencentCarOutcome.UNSUPPORTED) 1 else 0,
            phase = phaseAfter,
            phaseSinceMs = if (nextPhase != null) event.atMs else phaseSinceMs,
            phaseEvidence = if (nextPhase != null) "TYPE=$subtype" else phaseEvidence,
        )
    }

    /**
     * 累积路线事实。只看 2000 事件与 2002 引导帧，跨帧但**不跨会话**。
     *
     * 重规划判定（12.0.0-rc.15 改）：**双向 + 物理合理性**。
     * 旧实现只认"距终点突增 >100m"，2026-11-20 20:41 那份日志里
     * 20:29:23 的 `2372→2139（−233m，1 秒内、当时 8km/h）` 被整条漏掉。
     * 现在的阈值是 `max(50m, 车速 × Δt × 1.5 + 20m)`：
     * - 正常行驶 1 秒最多走十几米，远超这个值才可能是改路；
     * - `dist == 0` 视为"无值"（到达/巡航的哨兵），不参与比较；
     * - 只有 NAVIGATING 阶段才计数（到达后的 +281m 是巡航切换，不是改路）。
     */
    private fun nextFacts(
        event: TencentCarObservation,
        subtype: Int?,
        phaseAfter: TencentNavPhase,
    ): TencentRouteFacts {
        val type = event.packet.type
        /*
         * 计数口径（12.0.0-rc.15）：
         * - `6/22`（导航开始、模拟开始）= **新一趟** → 次数与基线一起归零；
         * - `2/7/23/26`（退出/结束/到达）= 本趟**暂停或收尾** → 只清基线，
         *   保留次数；否则到达那一刻面板会把"本次重规划"刷成 0，
         *   正好在复盘时丢掉最关键的信息。
         */
        val newTrip = type == 2000 && subtype in NEW_TRIP_SUBTYPES
        var next = when {
            newTrip -> facts.copy(lastDistToDestM = null, lastGuidanceAtMs = null, reroutes = 0)
            type == 2000 && subtype in TRIP_PAUSE_SUBTYPES ->
                facts.copy(lastDistToDestM = null, lastGuidanceAtMs = null)
            else -> facts
        }
        if (type != 2000 && type != 2002) return next
        val fields = event.frame?.observations.orEmpty()
        if (type == 2000) {
            if (subtype == TencentNavPhaseMachine.ROUTE_PLAN_SUCCESS) {
                next = next.copy(routeOptions = fields["TAG"]?.takeIf { it.isNotBlank() })
            }
            return next
        }
        if (event.packet.outcome != TencentCarOutcome.ACCEPTED) return next
        val dist = fields["rg_on_dist_to_dest"]?.toIntOrNull()?.takeIf { it > 0 }
        val speedKph = fields["rg_on_current_speed"]?.toDoubleOrNull()
        val direction = fields["rg_on_direction"]?.toIntOrNull()
        val road = fields["rg_on_current_road_name"]?.takeIf { it.isNotBlank() }
        val previous = facts.lastDistToDestM
        val dtMs = facts.lastGuidanceAtMs?.let { (event.atMs - it).coerceAtLeast(0) }
        // 这段时间物理上最多能走多远（1.5 倍余量 + 20m 误差）
        val plausible = if (dtMs != null && speedKph != null && dtMs in 1..GUIDE_GAP_LIMIT_MS) {
            speedKph / 3.6 * (dtMs / 1000.0) * 1.5 + 20.0
        } else {
            0.0
        }
        val threshold = maxOf(REROUTE_JUMP_M.toDouble(), plausible)
        val jumped = dist != null && previous != null && dtMs != null &&
            dtMs <= GUIDE_GAP_LIMIT_MS && kotlin.math.abs(dist - previous) > threshold
        val countReroute = jumped && phaseAfter == TencentNavPhase.NAVIGATING
        return next.copy(
            reroutes = if (countReroute) facts.reroutes + 1 else facts.reroutes,
            lastDistToDestM = dist ?: previous,
            lastGuidanceAtMs = event.atMs,
            lastLimitKph = fields["rg_on_current_road_limit"]?.toIntOrNull() ?: facts.lastLimitKph,
            lastOverSpeed = fields["rg_on_over_speed"]?.toBooleanStrictOrNull() ?: facts.lastOverSpeed,
            lastSpeedKph = speedKph?.toFloat() ?: facts.lastSpeedKph,
            lastDirection = direction ?: facts.lastDirection,
            lastRoadName = road ?: facts.lastRoadName,
        )
    }

    private fun nearestGuide(atMs: Long, session: Long): String? = guides
        .filter { it.session == session }
        .map { it to (atMs - it.atMs) }
        .filter { (_, gap) -> gap in -GUIDE_MATCH_WINDOW_MS..GUIDE_MATCH_WINDOW_MS }
        .minByOrNull { (_, gap) -> kotlin.math.abs(gap) }
        ?.let { (sample, gap) -> sample.summary(kotlin.math.abs(gap)) }

    private fun recordOf(
        event: TencentCarObservation,
        subtype: Int?,
        session: Long,
        guide: String?,
    ): TencentEventRecord? {
        val type = event.packet.type
        // 历史环只留导航边界与车道事件；2002 走 guides 滚动窗口
        val take = when (type) {
            2000 -> subtype in NAVIGATION_BOUNDARIES
            2001 -> true
            else -> false
        }
        if (!take) return null
        val detail = when (type) {
            2001 -> event.frame?.let { frame ->
                val keys = listOf("arrow", "flag", "property").map { "rg_on_lane_lines_$it" }
                val codes = keys.map { frame.observations[it] }
                val head = if (codes.all { it != null }) {
                    "显示=${frame.observations["rg_on_lane_line_show"]} 原始串=${codes.joinToString("/")}"
                } else {
                    "显示=${frame.observations["rg_on_lane_line_show"] ?: "未知"}"
                }
                if (guide != null) "$head · 对照[$guide]" else "$head · 对照[无临近 2002]"
            } ?: event.packet.reason
            else -> event.frame?.observations?.get("TYPE")?.let { "子类型=$it" } ?: event.packet.reason
        }
        return TencentEventRecord(
            nextSeq, session, type, subtype, event.packet.outcome, event.atMs, detail.take(140),
        )
    }

    fun panel(now: Long): DashboardPanel? {
        if (received == 0L) return null
        val fresh = latest.values.filter { it.usable && now - it.atMs in 0 until TTL_MS }
        val current = fresh.lastOrNull()
        val expiry = fresh.minOfOrNull { it.atMs + TTL_MS } ?: now
        val lane = latest[2001]
        val laneStatus = when {
            lane == null -> when (laneOutcome) {
                // 收到了 2001，但字段不完整/非法：这不是「没收到」，必须说清楚
                TencentCarOutcome.INCOMPLETE -> "2001 要求显示 · 数据不完整"
                TencentCarOutcome.INVALID -> "2001 非法包（已拒收）"
                else -> "未收到 2001"
            }
            lane !in fresh -> "2001 已过期"
            else -> when (lane.frame?.laneDisplayStatus) {
                TencentCarBroadcast.LaneDisplayStatus.HIDDEN -> "2001 明确隐藏（合法撤旧）"
                TencentCarBroadcast.LaneDisplayStatus.RAW_GROUP -> "2001 原始显示组 · 码义未核实"
                TencentCarBroadcast.LaneDisplayStatus.INCOMPLETE, null -> "2001 要求显示 · 数据不完整"
            }
        }
        /*
         * 状态只有三档，且「收到过包」不等于「有可用数据」：
         * - fresh：有 ACCEPTED/RETRACTED 且在 TTL 内
         * - expired：曾经可用、现已到期
         * - missing：只收到过无用包（空 2003、坏包），仍在等待
         */
        val status = when {
            current != null -> "fresh"
            latest.isEmpty() -> "missing"
            else -> "expired"
        }
        val currentSessionHistory = history.filter { it.session == session }
        val olderHistory = history.count { it.session != session }
        val historyMetrics = currentSessionHistory.takeLast(6).map { record ->
            DashboardMetric(
                "tc-event-${record.seq}",
                "#${record.seq} ${record.type ?: "?"} ${record.outcome.wire}",
                "${record.detail} · ${(now - record.atMs).coerceAtLeast(0)} ms 前",
            )
        } + listOfNotNull(
            olderHistory.takeIf { it > 0 }?.let {
                DashboardMetric("tc-history-older", "历史会话（已分组）", "$it 条 · 不作为当前事实")
            },
        )
        /*
         * 目的地只来自 2000/6|22，是一趟路线的**事实**，不跟 4 秒 TTL 一起掉，
         * 也不跟着 2000/12 的刷新被顶掉（见构造参数 destination）。
         * 只显示名称：坐标已经写进 CarrotManFields 供 6 号格下发，不铺到局域网页面上。
         */
        val destinationMetric = destination?.let {
            DashboardMetric(
                "tc-destination",
                "腾讯目的地（导航开始时）",
                it.name.ifBlank { "未命名（仅坐标）" },
            )
        }
        /*
         * 距离与 ETA 只在「导航中且没到达」时才显示。
         *
         * 到达后（TYPE=26）腾讯仍以 1 Hz 推 2002，但那条数据是巡航态的：
         * 速度 0、总里程 0、距终点 328→163 缓慢递减（实测 50 帧），
         * 显示出来就是一个凭空的"还剩 200 米"。
         */
        val guidance = latest[2002]?.frame?.observations.orEmpty()
        val totalM = guidance["rg_on_total_distance"]?.toIntOrNull()
        val routeActive = TencentNavPhaseMachine.routeActive(phase, totalM)
        val distToDest = guidance["rg_on_dist_to_dest"]?.toIntOrNull()
        val timeToDest = guidance["rg_on_time_to_dest"]?.toIntOrNull()
        val nextActionDist = guidance["rg_on_distance"]?.toIntOrNull()
        val direction = guidance["rg_on_direction"]?.toIntOrNull()
        val routeMetrics = listOf(
            DashboardMetric(
                "tc-phase", "路线状态",
                phase.label + if (phaseSinceMs > 0) " · ${(now - phaseSinceMs).coerceAtLeast(0) / 1000}s · $phaseEvidence" else "",
            ),
            DashboardMetric(
                "tc-remain-dist", "到终点距离",
                if (routeActive) distToDest?.let { "$it m" } ?: "未知" else "—（无路线）",
            ),
            DashboardMetric(
                "tc-remain-eta", "剩余时间",
                if (routeActive) timeToDest?.let { "$it s" } ?: "未知" else "—（无路线）",
            ),
            DashboardMetric(
                "tc-next-action", "到下一动作点",
                // 0 = 刚过动作点，不是"现在就要转"
                when {
                    nextActionDist == null -> "未知"
                    nextActionDist == 0 -> "0 m（已过动作点）"
                    else -> "$nextActionDist m"
                },
            ),
            DashboardMetric("tc-direction", "方向码", directionText(direction)),
        )
        val laneMetrics = lane?.frame?.let { frame ->
            val arrows = frame.observations["rg_on_lane_lines_arrow"].orEmpty()
            val flags = frame.observations["rg_on_lane_lines_flag"].orEmpty()
            val props = frame.observations["rg_on_lane_lines_property"].orEmpty()
            // 逐车道拆位展示（只拆位、不给码义：箭头/标记码尚未标定）
            arrows.indices.map { index ->
                DashboardMetric(
                    "tc-lane-${index + 1}",
                    "车道 ${index + 1}",
                    "箭头 ${arrows.getOrNull(index) ?: "-"} · 标记 ${flags.getOrNull(index) ?: "-"} · 属性 ${props.getOrNull(index) ?: "-"}",
                )
            }
        }.orEmpty()
        return DashboardPanel(
            id = "tencent-diag",
            title = "腾讯车机广播 · 只读",
            source = TencentCarBroadcast.ACTION,
            status = status,
            remainingMs = expiry - now,
            metrics = listOf(
                DashboardMetric("tc-type", "最近可用类型", current?.packet?.type?.toString() ?: "无"),
                DashboardMetric("tc-sender", "系统报告发送方", current?.sender ?: "未知"),
                DashboardMetric(
                    "tc-sender-filter", "发送方签名权限",
                    if (current?.signatureFiltered == true) "已启用（签名权限过滤）" else "未验证（仅供观察）",
                ),
                DashboardMetric("tc-wire", "7714 腾讯广播发布", "未启用 · 只读，未接入发送"),
                DashboardMetric("tc-lane-status", "车道广播状态", laneStatus),
                // 收 / 用 / 未识别 / 拒：未识别（1054 等）不是丢包，必须与拒收分开
                DashboardMetric(
                    "tc-count", "收 / 用 / 未识别 / 拒",
                    "$received / $usable / $unrecognized / $rejected",
                ),
                DashboardMetric("tc-last-outcome", "最近一条结论", lastOutcome),
            ) + routeMetrics + listOf(
                DashboardMetric("tc-route-options", "备选路线（2000/5）", optionText(facts.routeOptions)),
                DashboardMetric(
                    "tc-multi-route", "多方案选择中",
                    if (phase == TencentNavPhase.MULTI_ROUTE) "是 · 10 已到、11 未到" else "否",
                ),
                DashboardMetric(
                    "tc-reroutes", "本次重规划",
                    "${facts.reroutes} 次 · 距终点双向跳变 >${REROUTE_JUMP_M}m 且超出行驶可能才计",
                ),
                DashboardMetric("tc-limit-known", "当前限速", limitText(facts.lastLimitKph)),
                DashboardMetric(
                    "tc-over-speed", "超速判定",
                    derivedOverSpeedText(facts.lastOverSpeed, facts.lastLimitKph, facts.lastSpeedKph),
                ),
            ) + listOfNotNull(destinationMetric) + laneMetrics + fresh.flatMap { sample ->
                sample.frame?.observations.orEmpty().map { (key, value) ->
                    DashboardMetric("tc-${sample.packet.type}-$key", "${sample.packet.type} $key", value)
                }
            } + historyMetrics,
            note = "原始观测；收≠用，坏包不续期。到达后 total_distance=0，距离/ETA 一律显示「无路线」。" +
                "2000/12 与 2002 同源同值；total 是首规划长度、重规划不更新。" +
                "灯数不是灯态，显示组不是自车车道。",
            tone = "orange",
        )
    }

    /** `大众常走;备选二;备选三;` → `大众常走、备选二、备选三` */
    private fun optionText(raw: String?): String {
        val names = raw?.split(';')?.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.orEmpty()
        return if (names.isEmpty()) "未提供" else names.joinToString("、")
    }

    /** 0 = 腾讯没报限速，**不是 0 km/h**（实测 160/270 帧都是 0） */
    private fun limitText(kph: Int?): String = when {
        kph == null -> "无 2002"
        kph <= 0 -> "未报（0 不是限速值）"
        else -> "$kph km/h"
    }

    /** 限速未知时这个标志几乎恒为 true，只能当原始值看 */
    /**
     * 超速**判定**文案（2026-11-26 修）。
     *
     * 不再把 2002 的原始布尔当结论：1126 实测 limit=0 时 241 帧报 true
     * （车速 2~8km/h 也报），因为"限速未知"被当成了 0km/h。
     *
     * 限速/车速任一缺失就明确说"不判超速"，而不是把 raw 值当事实展示。
     */
    private fun derivedOverSpeedText(
        raw: Boolean?,
        limitKph: Int?,
        speedKph: Float?,
    ): String {
        if (raw == null) return "无 2002"
        if (limitKph == null || limitKph <= 0 || speedKph == null) {
            return "限速未知（原始标志 $raw，不判超速）"
        }
        val speed = speedKph.toInt()
        return if (speedKph > limitKph) {
            "超速（$speed > $limitKph km/h）"
        } else {
            "未超速（$speed ≤ $limitKph km/h）"
        }
    }

    /**
     * 方向码展示。
     *
     * 翻译只走 [TencentDirection.label] 的**广播**表（这里拿到的就是 `rg_on_direction`）；
     * 补码后每一档都带**证据等级** —— 以前硬写"（已核准）"，会让弱证据的码
     * 也被当成结论，排障时反而误导。未登记的码仍然显示原码。
     */
    private fun directionText(code: Int?): String = when {
        code == null -> "未知（无 2002）"
        // 87 是"到达细分"，与 60 同义（1125B 1260/1260 全对齐）。它不是转向，
        // 所以标签给出来、但**不产生动作**（码表侧继续返回 null）。
        code == TencentNavPhaseMachine.DIRECTION_ARRIVAL ->
            "$code · ${TencentDirection.label(code)} · 不产生动作"
        else -> TencentDirection.label(code)?.let {
            "$code · $it（${TencentDirection.evidence(code)?.zh ?: "未分级"}）"
        } ?: "$code · 码义待标定"
    }

    private companion object {
        const val TTL_MS = 4_000L
        const val HISTORY_CAPACITY = 64
        /** 2002 滚动窗口容量与最小记录间隔（限频） */
        const val GUIDE_CAPACITY = 8
        const val GUIDE_MIN_INTERVAL_MS = 800L
        /** 2001 只和这个窗口内的 2002 做对照 */
        const val GUIDE_MATCH_WINDOW_MS = 3_000L
        /** 两帧引导间隔超过这个值就不做跳变比较（中间断过，基线不可比） */
        const val GUIDE_GAP_LIMIT_MS = 4_000L
        /** 距终点一次跳这么多就记一次重规划（实测重规划跳 230~795m，双向都出现） */
        const val REROUTE_JUMP_M = 100
        /** 新一趟导航开始：重规划次数与基线一起归零 */
        val NEW_TRIP_SUBTYPES = setOf(6, 22)
        /** 本趟暂停/收尾：只清基线，保留次数（到达时不能把复盘信息刷掉） */
        val TRIP_PAUSE_SUBTYPES = setOf(2, 7, 23, 26)
        val NAVIGATION_BOUNDARIES = setOf(2, 6, 7, 22, 23, 26)
    }
}
