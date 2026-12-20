package com.jixiexiaoge.drivingassist.ui.components

/**
 * 车道卡片的**纯数据层**（不依赖 Compose / Android，可在 JVM 单测）。
 *
 * 数据来源（两路合并，各有各的职责）：
 * - **AIDL `LineInfoModel`**：逐车道的 `arrow` 字符、`flag`（可驶入）、`property`（专用属性）、
 *   `recommend`（推荐）。它是**事件驱动**的，一个路口常常只推一帧。
 * - **日志 `dumpLaneSummary`**：`laneCount`（车道数）与 `laneNum`（自车所在车道，1-based），
 *   持续在报，用来补"自车在哪条"和"AIDL 事件过期后的数量"。
 *
 * 语义边界（2026-11-24 按新设计重排）：
 * - **方向用中文标签**（直行/左转/右转/掉头），不再是细线箭头 —— 车机上"读字"比"辨形状"快；
 * - **可用性是三态**（可用 / 不可用 / 未知），未知不再冒充可用；
 * - 只有日志数量时**不画假车道**：方向 `NONE`、可用性 `UNKNOWN`，卡片显示灰带 + "—"；
 * - 推荐（`recommend='1'`）**覆盖**可用色 —— 同一车道既可用又推荐时只显示推荐绿。
 */
internal enum class LaneDirection(
    val label: String,
    /** 两字的"掉头"竖排：40dp 宽的车道里横排会挤，竖排也与"掉头"本身的纵向动势一致 */
    val vertical: Boolean = false,
) {
    LEFT("左转"),
    STRAIGHT("直行"),
    RIGHT("右转"),
    UTURN("掉头", vertical = true),
    /**
     * `arrow='4'`：直行 + 右转（2026-11-26 用户实车确认，code24 539 帧）。
     *
     * 做成单值 + 两字短标签，而不是 `secondaryDirection`：40dp 芯片放不下两个独立图标，
     * `ChipLabel` 只吃一个方向，`showDirections` 判 `!= NONE` 会自动成立 —— 上下拆分零改动。
     */
    STRAIGHT_RIGHT("直右"),
    /** `arrow='b'/'B'`：左转 + 掉头（2026-11-25 用户实车核准）。横排两字，"左掉"不竖排 */
    LEFT_UTURN("左掉"),
    /*
     * 2026-11-28（体检报告 P2-1）：按反编译矢量资源
     * `resources/res/drawable/map_route_guide_ic_lane_{arrow}_{flag}_{prop}.xml` 补齐组合方向。
     *
     * `arrow` 本来就是**组合码**，不是单向枚举；上面 `'4'→直右` 早就这么处理了，
     * 只是这几种一直落在 UNKNOWN 里显示"待核"。
     * 标签统一取 2~3 个汉字，`ChipLabel` 对 3 字自动缩字号（40dp 芯片放得下）。
     */
    /** `'2'`：直行 + 左转（资源 `2_a_0` 画的就是双箭头，旧实现只显示"直行"） */
    STRAIGHT_LEFT("直左"),
    /** `'6'`：左转 + 右转（资源 `6_b_0` / `6_d_0`） */
    LEFT_RIGHT("左右"),
    /** `'7'`：直行 + 左转 + 右转 */
    STRAIGHT_LEFT_RIGHT("直左右"),
    /** `'8'`：右转 + 掉头 */
    RIGHT_UTURN("右掉"),
    /** `'9'`：直行 + 左掉头 */
    STRAIGHT_LEFT_UTURN("直左掉"),
    /** `'a'`：直行 + 右掉头 */
    STRAIGHT_RIGHT_UTURN("直右掉"),
    /** `'c'`：右转 + 右掉头 */
    RIGHT_RIGHT_UTURN("右右掉"),
    /** `'e'`：右转 + 左掉头（与 `'E'` 同一族，大小写都收） */
    RIGHT_LEFT_UTURN("右左掉"),
    /** `'f'`：直行 + 左转 + 左掉头。40dp 放不下第三个分支，标签只表主形，`rough=true` 标注 */
    STRAIGHT_LEFT_UTURN_EXTRA("直左掉"),
    /**
     * `arrow='!'`：**可变车道**（2026-11-26 方案 A，用户实车确认）。
     *
     * 腾讯在资源名里把它写作 `text`，那只是 Android 资源名转义，不是"文字方向"。
     * 直接显示"可变"两字 + 琥珀底，与 `property='g'` 同一视觉语义。
     */
    VARIABLE_MARK("可变"),
    /**
     * `arrow='q'/'Q'`：**空车道**（2026-11-26 反编译结案）。
     *
     * 证据：`LaneLineView` 的替换表只有 `!→text`，`q` 原样拼出
     * `map_route_guide_ic_lane_q_{flag}_{prop}`；全库仅 `q_0_f/q_1_f/q_z_f` 三例，
     * vector 渲染为竖排汉字"空车道"；1126 日志 `q_1_f` 48 帧与 code8 `BQ004` 逐位对齐。
     *
     * 竖排两行（"空"/"车道"）：复用 ChipLabel 现成的 vertical 分支，40dp 宽放得下。
     * **不要与 [VARIABLE_MARK] 合并**：可变是"按时段变"，空是"当前没车流"，两种语义。
     */
    EMPTY_LANE("空车道", vertical = true),
    /** 有字符，但码表未核准 */
    UNKNOWN("待核"),

    /** 连字符都没有（只有日志数量、没有逐车道结构） */
    NONE("—");

    /**
     * 文字型车道（腾讯资源名里的 `text` 一族）：画的不是方向箭头，而是一块"牌子"。
     *
     * 目前两个成员：[VARIABLE_MARK]（`!` 可变）、[EMPTY_LANE]（`q/Q` 空车道）。
     *
     * 为什么 UI 要单独区分：这两种车道的含义与"能不能直行"无关，只靠颜色差
     * （琥珀/中灰）在强光和色弱下不可靠，必须给一个**形状**上的区别
     * —— 卡片用左侧竖条表示"这是一块牌子"，见 `LanePreviewCard.DirectionChip`。
     */
    val isTextPlate: Boolean get() = this == VARIABLE_MARK || this == EMPTY_LANE
}

/**
 * 车道可用性（2026-11-25 用户实车口径 + 1944 日志核准）。
 *
 * ## 判据优先级 —— **flag 是第一判据**
 *
 * 旧实现是 `property == '0' || flag == 'a'` 才判可用，**这条 OR 让 flag 彻底失去否决权**：
 * 实测 74/75 条车道的 `property` 都是 `0`，于是 `flag='0'`（不可驶入）照样被判成可用、画成蓝色。
 *
 * 现在的顺序（安全否决优先）：
 * 1. `flag='0'` → 不可驶入 → 深灰，**优先级最高**（即使带推荐位也不画绿）；
 * 2. `property='g'` 或 `arrow='!'` → 可变车道 → 琥珀；
 * 3. `flag='1'` → 特殊车道 → 中灰（空车道 `q_1_f` 也走这里）；
 * 4. `flag='a'` 或 `flag='b'` → 明确可行驶 → 蓝（`b` 于 2026-11-26 确认可驶入）；
 * 5. 其余（`d`/…）→ UNKNOWN，不猜。
 */
internal enum class LaneAvailability {
    /** 蓝：`flag='a'` 或 `'b'` */
    AVAILABLE,
    /** 琥珀：`property='g'` 或 `arrow='!'` 可变车道（按时段/信号变化，不作为自动变道目标） */
    VARIABLE,
    /** 中灰：`flag='1'` 特殊车道（有用途但非普通行驶道；空车道 `q_1_f` 在此） */
    SPECIAL,
    /** 深灰：`flag='0'` 不可驶入 */
    UNAVAILABLE,
    UNKNOWN,
}

/** 一个方向的读数：标签 + 是否"待核"（码表未核准）。 */
internal data class LaneReading(
    val direction: LaneDirection,
    /** 未核准：卡片会在标签下方点一个小圆，提示"这个方向是推的" */
    val rough: Boolean = false,
)

internal data class LaneCell(
    /** 1-based，与 `laneNum` 对齐 */
    val index: Int,
    /** 腾讯原始 arrow 字符（未知用 '?'） */
    val arrowRaw: Char,
    val direction: LaneDirection,
    val rough: Boolean,
    val availability: LaneAvailability,
    /** `recommend == '1'` —— 显示时优先于可用色 */
    val recommended: Boolean,
    val flagRaw: Char,
    val propertyRaw: Char,
)

/**
 * 引导线旁路信息（来自 logcat `SetGuideLineData`，**不是** AIDL 四串）。
 *
 * 纪律：它只用于卡片上的「引导状态条」，不参与 availability / direction / currentLane 的判定，
 * 也不提供左右顺序 —— `fromGroup/toGroup` 是地图内部车道组 ID，未做画面对照前没有左右语义。
 */
internal data class LaneGuideInfo(
    val routeId: String,
    /** 引导车道数（实测 3~7）；与 `dumpLaneSummary.laneCount`（候选集合，可达 28）不是同一口径 */
    val guideLaneCount: Int,
    /** 引导线剩余长度（m）；远端约 153m，近路口可到 7m */
    val guideLenM: Int,
    val hasModify: Boolean,
    val fromGroup: String?,
    val toGroup: String?,
    /** 引导帧年龄；超 TTL 时上层直接给 null，不显示旧拓扑 */
    val ageMs: Long,
    /** 自车 tpId 在引导线映射表里命中的 group；null = 不在引导线内 / 映射表不可用 */
    val egoGroup: String? = null,
    /** true=需按引导变道；false=已在目标组或本段无需变道；null=判不了（缺自车 group 或缺拓扑） */
    val needChange: Boolean? = null,
)

/**
 * group 级联动判定（纯函数，不碰 store，可 JVM 单测）。
 *
 * 实证口径（2026-11-24，174 帧真车日志 + 三处 tpId 同源 181/181 命中）：
 * `SetGuideLineData.lane_id`、`_ROUTE.lane_TpId`、`HDLaneMatchResult.laneTpId` 是同一个
 * `{tileId}:{tpId}` 命名空间，所以「自车在哪条地图车道」可以直接换算成「属于哪个车道组」。
 *
 * **只做 group 级，不做格子级**：`group` 数值大小不代表左右顺序，没有路口画面对照标定，
 * 任何"第几条/最左侧"的推断都是编的。
 */
internal object LaneGuideMatcher {

    /** 自车 tpId 在 `guideTpidMap`（tp{n}Id → tp{n}Group）里查组号。 */
    fun egoGroupOf(tpId: String?, tpToGroup: Map<String, String>?): String? {
        if (tpId.isNullOrBlank() || tpToGroup == null) return null
        return tpToGroup[tpId]?.takeIf { it.isNotBlank() }
    }

    /**
     * 是否需要变道。
     *
     * - `egoGroup == fromGroup` → 这一帧的变道段就是给自车的，需要变道；
     * - `egoGroup == toGroup` → 已经在目标组，无需动作；
     * - 其余（自车不在段内、from/to 缺失）→ **null 而不是 false**：宁可不说，
     *   也不能误报"不用变道"；
     * - **没有变道段时返回 false**：这是确定信息（此刻确实不需要变道），
     *   与"不确定"必须区分开。
     */
    fun needChange(
        egoGroup: String?,
        hasModify: Boolean,
        fromGroup: String?,
        toGroup: String?,
    ): Boolean? = when {
        // 空白等同缺失：`egoGroupOf` 已经滤掉空串，这里再兜一次，
        // 免得调用方直接传 "" 时被判成"有组号但不在段内"
        egoGroup.isNullOrBlank() -> null
        !hasModify -> false
        fromGroup.isNullOrEmpty() || toGroup.isNullOrEmpty() -> null
        egoGroup == fromGroup -> true
        egoGroup == toGroup -> false
        else -> null
    }
}

/**
 * 行驶引导（动作 + 距离 + 进入道路）。
 *
 * 与 [LaneGuideInfo] **是两件事**：
 * - 这一条答"下一个动作是什么、还有多远、进哪条路"（AIDL 49 / 广播 2002 / 日志 guideInfo）；
 * - [LaneGuideInfo] 答"这一帧引导线要求我从哪条车道组变到哪条"（logcat `SetGuideLineData`）。
 *
 * 合成一条会让人以为"变道段 432→436"就是"右转 300m"，两者没有对应关系。
 */
internal data class DriveGuideInfo(
    /** "右转" / "靠右" / "直行" / "到达（细分）" */
    val actionLabel: String,
    val distanceM: Int?,
    val nextRoad: String?,
    val currentRoad: String?,
    /** `aidl` / `broadcast` / `log` —— 展示必须能说清动作是从哪一路来的 */
    val source: String,
    val ageMs: Long,
)

internal data class LanePreview(
    val laneCount: Int,
    /** 1-based；-1 = 未知 */
    val currentLane: Int,
    val cells: List<LaneCell>,
    /** `aidl` / `log` / `aidl+log` / `none` —— 逐车道结构 vs 日志数量的合并口径 */
    val source: String,
    /** 最老一路数据的年龄（ms）；-1 = 未知 */
    val ageMs: Long,
    /** 超过 15s 视为过期（与映射页同口径） */
    val stale: Boolean,
    /** 引导线旁路信息；null = 当前无有效引导帧，卡片显示「车道引导：本段无引导线」 */
    val guide: LaneGuideInfo? = null,
    /**
     * 车道图来源：`aidl`（code8 四串）/ `icon24`（code24 图标数组）/ `held`（保持显示）/ `none`
     *
     * 与 [source] 不是一回事：[source] 讲"结构和数量分别来自哪"，这里讲"整张图是谁画的"。
     */
    val sourceLabel: String = "",
    /** true = 画的是"最近一次有效组"，不是刚收到的帧；UI 必须标出来并要求降低对比 */
    val held: Boolean = false,
    /** 行驶引导（动作/距离/路名）；null = 不在导航或没有可用动作。UI 暂不渲染（2026-11-25 简化） */
    val driveGuide: DriveGuideInfo? = null,
    /**
     * 日志侧 `dumpLaneSummary.laneCount`（1..12）；0 = 没有或已过期。
     *
     * 只用于"两侧数量对不对得上"的校验显示，**不参与** laneCount 仲裁
     * （仲裁在 `LanePreviewBuilder.build` 里已经做完）。
     */
    val logCount: Int = 0,
    /**
     * 自车车道的置信度（`hdLaneMatch.curLaneNumConf`，0..1）；null = 引擎没推或已过期。
     *
     * 全库唯一给出"车道号 + 可信度"的来源。**只做展示与交叉校验**，不参与任何下发决策。
     */
    val egoLaneConfidence: Float? = null,
    /** `hdLaneMatch.curLaneNum`：与 [currentLane] 交叉校验"两路对自车在第几条是否一致" */
    val hdLaneNum: Int? = null,
    /**
     * `hdLaneMatch.workMode`：2 = 正常工作，-33 = 降级态。
     *
     * 1944 实证：workMode=-33 的 103 帧**置信度全部 <0.5**，是明确的"别信这个车道号"信号。
     */
    val hdLaneWorkMode: Int? = null,
    /**
     * 引擎声明**不支持车道匹配**（`laneCapability.supportLaneMatch=0`）。
     *
     * 1944 实证：这种情况约占 1/3 时长，`dumpLaneObjects` 全空属于**引擎行为**而不是采集故障。
     * 只用于诊断行的弱提示，不影响 hdLaneMatch（它是另一个 tag，74.8% 时段仍有值）。
     */
    val laneMatchUnsupported: Boolean = false,
    /**
     * 车道图**自身**的年龄（AIDL：code8 / icon24 / 保持显示）。
     *
     * 与 [ageMs] 分开（2026-11-28）：[ageMs] 取的是"最老一路"，日志侧
     * `dumpLaneSummary` 4 秒没有新帧时，会把 1Hz 刚更新过的 icon24 也显示成 4s，
     * 让人以为"车道图 4 秒没动了"。标题行显示这个，日志年龄放到位置行。
     */
    val aidlAgeMs: Long = -1,
    /** 日志侧位置数据的年龄（`dumpLaneSummary` / `laneMatch`）；-1 = 没有 */
    val logAgeMs: Long = -1,
    /**
     * 自车在车道内的横向比例（`_ROUTE.ratio`，0 = 左边界、1 = 右边界）。
     *
     * 11/28 样本 1169/1169 有效（旧字段 `lane_ratio` 是恒 -1000 的哨兵，已弃用）。
     * **只用于位置条里小车的水平微移**，不参与任何"压线/偏离"判定。
     */
    val egoOffsetRatio: Float? = null,
    /**
     * 引擎自报"正在变道"（`onLaneMatchResultUpdate.is_changing_lane`）。
     *
     * null = 没有这一路数据（触发式打印，大部分时间没有）；**不是** false。
     */
    val changingLane: Boolean? = null,
    /**
     * 最近电子眼的距离（米，`_NaviDataCollector: camera.dis`）。
     *
     * 只在 ≤[CAMERA_BADGE_MAX_M] 时有值 —— 300 米之外的信息对驾驶没有帮助，
     * 却会让卡片顶部一直挂一个数字。
     */
    val nearbyCameraDistM: Int? = null,
    /** 比亚迪等非腾讯四串协议的自定义原始排障行；null = 沿用腾讯 arrow/flag/prop 格式 */
    val rawDiagnosticLine: String? = null,
) {
    /**
     * **车道带自身**的年龄（2026-11-28）。
     *
     * 标题行与图例都显示这个，而不是 [ageMs]：后者取"最老一路"，日志侧
     * `dumpLaneSummary` 4 秒没新帧时会把 1Hz 刚更新的 icon24 也说成 4s。
     * 日志侧年龄另有 [logAgeMs]，在位置行单独说。
     */
    val laneBandAgeMs: Long get() = if (aidlAgeMs >= 0) aidlAgeMs else ageMs
    val hasLaneData: Boolean get() = laneCount > 0
    val recommendedCount: Int get() = cells.count { it.recommended }
    val availableCount: Int get() = cells.count { !it.recommended && it.availability == LaneAvailability.AVAILABLE }
    val unavailableCount: Int get() = cells.count { it.availability == LaneAvailability.UNAVAILABLE }
    val unknownCount: Int get() = cells.count { it.availability == LaneAvailability.UNKNOWN }
    /** 可变车道数（`property='g'`）：琥珀，不作为自动变道目标 */
    val variableCount: Int get() = cells.count { it.availability == LaneAvailability.VARIABLE }
    /** 特殊车道数（`flag='1'`）：中灰，非普通行驶道 */
    val specialCount: Int get() = cells.count { it.availability == LaneAvailability.SPECIAL }

    // ---- 支撑"上下拆分"的派生量（2026-11-25）----

    /**
     * 上半（方向芯片）是否显示。
     *
     * 判据是"有没有**字符结构**"，不是"有没有核准方向"：`UNKNOWN`（待核）也算有数据
     * —— 排障时要能一眼看出 AIDL 到底在不在推。只有 `NONE`（纯日志数量画出来的假车道）才不显示。
     */
    val showDirections: Boolean get() = cells.any { it.direction != LaneDirection.NONE }

    /** 有**已核准**方向的车道数（不含待核/无）；只用于图例与文案，不控制显隐。 */
    val directionCount: Int
        get() = cells.count {
            it.direction != LaneDirection.NONE && it.direction != LaneDirection.UNKNOWN
        }

    /** 下半（位置条）是否显示：知道车道总数就显示，不要求知道自车在哪条。 */
    val showPosition: Boolean get() = hasLaneData

    /**
     * 自车位置是否可用。
     *
     * 不能只判 `currentLane > 0`：[LanePreviewBuilder.build] 已把 `logCurrent` 夹到 `1..count`，
     * 但这是 data class，`copy()` 与单测都能造出 `currentLane=9, laneCount=3`。
     * UI 若只判 `> 0`，会把车画到第 9 格以外（带子只画 3 格，车直接消失）。
     */
    val hasEgoPosition: Boolean get() = laneCount > 0 && currentLane in 1..laneCount

    /**
     * 车道数是否可能是「路口合并视图」（2026-11-27）。
     *
     * `laneCount` 来自引擎，实测在路口放大段会跳到 12~28 —— 那是把整个路口各分支
     * 合并后的集合规模，不是"当前行驶路段的车道数"。普通路段 2~5 条。
     *
     * 阈值取 8 是留余量：真实多车道快速路最多见过 6 条。
     * **只是提示，不改数据** —— 引擎口径是唯一原始来源，在它身上做减法会破坏
     * 与日志 laneCount 的一致性校验（`countAgrees`）。
     */
    val laneCountLooksMerged: Boolean get() = laneCount > 8

    /**
     * 自车所在车道是否"能走"。
     *
     * 位置条据此把自车槽从灰蓝改成浅绿：这条槽不只回答"我在第 3 条"，
     * 还要一眼回答"第 3 条能不能走"。
     *
     * ## 两个判据，按优先级（2026-11-27 扩展）
     *
     * 1. **明确可行驶**（[LaneAvailability.AVAILABLE]，即 `flag='a'/'b'`）→ 绿；
     * 2. **被推荐且不是禁行**（`recommended && availability != UNAVAILABLE`）→ 绿。
     *
     * 为什么加第 2 条：上半的芯片在 `recommended` 时画绿，而下半的自车槽原先只认
     * `AVAILABLE` —— 自车停在"推荐绿"车道上时，上下两半会给出矛盾结论
     * （上半说这条推荐，下半自车槽还是灰蓝）。对位阅读是这张卡的根本设计，
     * 两半打架比"少标一次绿"更糟。
     *
     * ## 安全否决不动
     *
     * `UNAVAILABLE`（`flag='0'`）**永远不绿**，即使带推荐位 ——
     * 与上半"深灰压过推荐绿"是同一条纪律。禁行车道不能因为"被推荐"看起来能走。
     *
     * 其余（可变 / 特殊 / 未知，且未被推荐）仍不绿：`flag='d'` 之类的未标定字符
     * 不能因为"没被禁止"就画成能走。
     */
    val egoDrivable: Boolean
        get() {
            if (!hasEgoPosition) return false
            val cell = cells.firstOrNull { it.index == currentLane } ?: return false
            if (cell.availability == LaneAvailability.UNAVAILABLE) return false
            return cell.availability == LaneAvailability.AVAILABLE || cell.recommended
        }

    /**
     * 引擎给的自车车道号是否**可信**（2026-11-25 实证后的门控）。
     *
     * 四道闸缺一不可：
     * 1. `workMode != -33` —— 1944 里 -33 的 103 帧置信度全部 <0.5，是降级态；
     * 2. `conf >= 0.5` —— 全样本 58.1%（194/334）低于这个值；
     * 3. `hdLaneNum in 1..laneCount` —— 曾有 `curLaneNum=9` 配 `laneCount=9` 的样本（语义未核），
     *    超出当前车道数一律不信，否则位置条会画到带子外面；
     * 4. **两源一致**（2026-11-28 补）：`hdLaneNum == currentLane`。
     *    第 4 条是这一轮补的漏洞：`currentLane` 来自 5s TTL 的 `dumpLaneSummary`，
     *    `hdLaneNum` 来自 10s TTL 的**触发式** `hdLaneMatch`。刚完成变道时前者已到第 2 条、
     *    后者还停在 7 秒前的第 1 条且 `conf>=0.5` —— 三道闸全过，卡片会给第 2 条
     *    染上代表"引擎高可信"的绿底，而引擎其实在说第 1 条。
     *
     * **只用于展示**：影响"引擎第 N 条"提示、诊断行颜色、位置条绿态与车身透明度。
     * 不进 7714、不进控车 —— `CarrotManPayloads` 的 `current_lane` 仍恒 -1。
     */
    val egoLaneTrusted: Boolean
        get() = hdLaneNum != null && egoLaneConfidence != null &&
            hdLaneWorkMode != LanePreviewBuilder.DEGRADED_WORK_MODE &&
            egoLaneConfidence >= LanePreviewBuilder.TRUSTED_CONFIDENCE_MIN &&
            hdLaneNum in 1..laneCount.coerceAtLeast(1) &&
            // 不知道自车在第几条时不要求一致（那是"没有第二个源可比"，不是分歧）
            (!hasEgoPosition || hdLaneNum == currentLane)

    /**
     * 两源对"自车在第几条"**明确分歧**（2026-11-28）。
     *
     * 与 [egoLaneTrusted] 的区别：这里只看"两个数都有值且不等"，不看置信度 ——
     * 即使引擎置信度很低，位置行也该写清"引擎说第 N 条"，否则用户只看到车身变淡，
     * 不知道为什么。
     */
    val egoLaneMismatch: Boolean
        get() = hasEgoPosition && hdLaneNum != null && hdLaneNum > 0 && hdLaneNum != currentLane

    /**
     * **有**置信度数据、但不可信（= 明确不可信，而不是"引擎没推"）。
     *
     * 这个区分很重要：`hdLaneMatch` 是 0.25Hz 的触发式 dump，大部分时间根本没有数据。
     * 如果把"没数据"也当"不可信"，位置条会一直画虚、绿底一直不出现，用户会以为坏了。
     */
    val egoLaneDistrusted: Boolean
        get() = egoLaneConfidence != null && !egoLaneTrusted

    // ---- 数据校验（2026-11-25：诊断行改成"两侧对不对得上"）----

    /** AIDL 逐车道结构条数（code8 四串 / code24 图标数组） */
    val aidlCount: Int get() = cells.count { it.direction != LaneDirection.NONE }

    /**
     * 两侧数量是否一致；null = 只有一边有数据。
     *
     * 不一致意味着两路数据描述的不是同一个路口 —— 此时芯片颜色不可信，
     * 诊断行要把它标出来。
     */
    val countAgrees: Boolean?
        get() = if (aidlCount > 0 && logCount > 0) aidlCount == logCount else null

    /**
     * 诊断行第一段的文案（抽成派生量便于单测，UI 不再内联拼）。
     *
     * 2026-11-25 修 bug：原来无条件写"一致 N/M"，导致 AIDL 4 条 / 日志 5 条时
     * 显示"一致 4/5"、同一行却染琥珀 —— 把"两个不同路口"这个排障信号反转成"数据吻合"。
     */
    val countLabel: String
        get() = when {
            source.startsWith("byd:") -> when {
                aidlCount <= 0 && logCount <= 0 -> "两侧均无数量"
                aidlCount <= 0 -> "仅道路数 $logCount"
                logCount <= 0 -> "仅车道图 $aidlCount"
                aidlCount == logCount -> "一致 $aidlCount"
                else -> "不一致 $aidlCount/$logCount"
            }
            laneMatchUnsupported && aidlCount <= 0 -> "引擎不支持车道匹配"
            laneMatchUnsupported -> "仅 AIDL（引擎不支持匹配）"
            aidlCount <= 0 && logCount <= 0 -> "两侧均无数量"
            aidlCount <= 0 -> "仅日志 $logCount"
            logCount <= 0 -> "仅 AIDL $aidlCount"
            aidlCount == logCount -> "一致 $aidlCount"
            else -> "不一致 $aidlCount/$logCount"
        }
}

internal object LanePreviewBuilder {

    /** 与 7714 映射页一致：15s 之外不再当"当前"。 */
    const val STALE_MS = 15_000L

    /** `hdLaneMatch.workMode` 的降级态：该状态下置信度恒不可用（1944 中 103 帧全 <0.5）。 */
    const val DEGRADED_WORK_MODE = -33

    /** 自车车道可信的置信下限：1944 里 58.1% 的帧低于它。 */
    const val TRUSTED_CONFIDENCE_MIN = 0.5f

    /**
     * 电子眼角标的最远距离（米）。
     *
     * 300m 之外的信息对驾驶没有帮助，却会让卡片一直挂着一个数字；
     * 而 100m 内的"提醒"又太少 —— 300m 大约是同速下 10 秒的余量。
     */
    const val CAMERA_BADGE_MAX_M = 300

    data class RawLane(
        val index: Int,
        val arrow: Char,
        val flag: Char,
        val property: Char,
        val recommend: Boolean,
    )

    fun build(
        aidl: List<RawLane>,
        logCount: Int?,
        logCurrent: Int?,
        aidlAgeMs: Long,
        logAgeMs: Long,
        /** 引导旁路；默认 null，既有调用零改动 */
        guide: LaneGuideInfo? = null,
        /** 整张图的来源（`aidl` / `icon24` / `held`）；null = 沿用合并结果 [LanePreview.source] */
        sourceOverride: String? = null,
        /** true = 来自"保持显示"缓存 */
        held: Boolean = false,
        /** 行驶引导；默认 null，既有调用零改动 */
        driveGuide: DriveGuideInfo? = null,
        /** 自车车道置信度（`hdLaneMatch.curLaneNumConf`）；默认 null */
        egoLaneConfidence: Float? = null,
        /** `hdLaneMatch.curLaneNum`；默认 null */
        hdLaneNum: Int? = null,
        /** `hdLaneMatch.workMode`；默认 null。-33 = 降级态，会让 `egoLaneTrusted` 直接为 false */
        hdLaneWorkMode: Int? = null,
        /** 引擎声明不支持车道匹配；默认 false */
        laneMatchUnsupported: Boolean = false,
        /** `_ROUTE.ratio`（0..1）；默认 null */
        egoOffsetRatio: Float? = null,
        /** `onLaneMatchResultUpdate.is_changing_lane`；默认 null（没有这一路数据） */
        changingLane: Boolean? = null,
        /** 最近电子眼距离（米）；默认 null */
        nearbyCameraDistM: Int? = null,
    ): LanePreview {
        val a = aidl.sortedBy { it.index }
        val l = logCount?.takeIf { it in 1..12 }
        val count = if (a.isNotEmpty()) a.size else (l ?: 0)
        val current = logCurrent?.takeIf { count > 0 && it in 1..count } ?: -1
        val cells = when {
            a.isNotEmpty() -> a.map { it.toCell() }
            /*
             * 只有日志数量：画出等宽车道，但**方向未知、可用性未知** ——
             * 以前这里把每条都标成"可行驶"，等于凭空承诺"这 N 条都能走"。
             */
            else -> (1..count).map { i ->
                LaneCell(
                    index = i,
                    arrowRaw = '?',
                    direction = LaneDirection.NONE,
                    rough = false,
                    availability = LaneAvailability.UNKNOWN,
                    recommended = false,
                    flagRaw = '?',
                    propertyRaw = '?',
                )
            }
        }
        val ages = buildList {
            if (a.isNotEmpty() && aidlAgeMs >= 0) add(aidlAgeMs)
            if (l != null && logAgeMs >= 0) add(logAgeMs)
        }
        val age = ages.maxOrNull() ?: -1
        val source = when {
            a.isNotEmpty() && l != null -> "aidl+log"
            a.isNotEmpty() -> "aidl"
            l != null -> "log"
            else -> "none"
        }
        return LanePreview(
            laneCount = count,
            currentLane = current,
            cells = cells,
            source = source,
            ageMs = age,
            stale = age < 0 || age > STALE_MS,
            guide = guide,
            /*
             * 来源标签与 `source` 分开：
             * - `source` 描述"结构和数量各自来自哪"（aidl / log / aidl+log）；
             * - `sourceLabel` 描述"整张图是谁画的"（aidl / icon24 / held / none）。
             * 只有后者能解释"为什么 15 秒前的事件帧还画着"。
             */
            sourceLabel = sourceOverride ?: source,
            held = held,
            driveGuide = driveGuide,
            /*
             * 日志侧数量只在"通过校验"时才有意义：`l` 已经过 `1..12` 过滤，
             * 拿不到就是 0（诊断行显示"仅 AIDL"），不能编一个等于 AIDL 的数出来。
             */
            logCount = l ?: 0,
            egoLaneConfidence = egoLaneConfidence,
            hdLaneNum = hdLaneNum,
            hdLaneWorkMode = hdLaneWorkMode,
            laneMatchUnsupported = laneMatchUnsupported,
            /*
             * 两路年龄分开存（2026-11-28）。`ageMs` 仍取"最老一路"，但它只用于
             * `stale` 判定；展示层要按"车道图年龄"和"位置年龄"分别说话。
             * 传的仍是原始入参（已被调用方按"该源是否有数据"过滤过）：
             * 没有 AIDL 结构时 aidlAgeMs 会被传 -1，反之亦然。
             */
            aidlAgeMs = if (a.isNotEmpty()) aidlAgeMs else -1,
            logAgeMs = if (l != null) logAgeMs else -1,
            egoOffsetRatio = egoOffsetRatio?.takeIf { it.isFinite() && it in 0f..1f },
            changingLane = changingLane,
            nearbyCameraDistM = nearbyCameraDistM?.takeIf { it in 0..CAMERA_BADGE_MAX_M },
        )
    }

    private fun RawLane.toCell(): LaneCell {
        val reading = directionOf(arrow)
        return LaneCell(
            index = index,
            arrowRaw = arrow,
            direction = reading.direction,
            rough = reading.rough,
            availability = availabilityOf(arrow = arrow, flag = flag, property = property),
            recommended = recommend,
            flagRaw = flag,
            propertyRaw = property,
        )
    }

    /**
     * 可用性判定：**flag 是第一判据**（见 [LaneAvailability] 注释）。
     *
     * 绝不写回 `property == '0'` 的放行分支 —— 那是"把不能走的车道画成蓝色"的根因。
     *
     * 2026-11-26：新增 [arrow] 参数（`!` = 可变），`flag='b'` 与 `'a'` 同级可驶入。
     * 顺序仍是"安全否决最高"，可变不能因为带标记就变成明确可驶入。
     */
    fun availabilityOf(arrow: Char, flag: Char, property: Char): LaneAvailability = when {
        // 1) 安全否决：不可驶入。放在 property 之前，flag 才有否决权
        flag == '0' -> LaneAvailability.UNAVAILABLE
        // 2) 可变车道：property='g' 或 arrow='!'，两条路同一个视觉语义。
        //    注意 q（空车道）**不在此列**：空车道按 flag 判可用性
        //    （q_1_f→SPECIAL、q_0_f→UNAVAILABLE、q_z_f→UNKNOWN），
        //    "被推荐"由 rec='1' 走绿底覆盖，不需要把它当可变。
        property == 'g' || arrow == '!' -> LaneAvailability.VARIABLE
        // 3) 特殊车道：有用途但非普通行驶道
        flag == '1' -> LaneAvailability.SPECIAL
        // 4) 明确允许驶入：a 与 b 同级（b 于 2026-11-26 实车确认）
        flag == 'a' || flag == 'b' -> LaneAvailability.AVAILABLE
        // 5) d 等未核准字符：不猜
        else -> LaneAvailability.UNKNOWN
    }

    /**
     * 腾讯 arrow 字符 → 中文方向。
     *
     * 2026-11-25 按用户实车口径重定（1944 日志 39/18/7/7/1/1/1/1 帧覆盖）：
     *
     * | 字符 | 方向 | 证据 |
     * |---|---|---|
     * | `0` | 直行 | 老口径，保留 |
     * | `1` | 左转 | 老口径，保留 |
     * | `2` | **直行** | 用户纠正（此前误标左转） |
     * | `3` | **右转** | 2026-11-26 用户实车确认（769 帧） |
     * | `4` | **直行+右转** | 2026-11-26 用户实车确认（539 帧） |
     * | `5` | **掉头** | 用户核准 |
     * | `b`/`B` | **左转+掉头** | 用户纠正（此前误标掉头）；**大小写都收** |
     * | `E` | 掉头 | 待核 |
     * | `!` | **可变车道** | 2026-11-26 方案 A；资源名写作 text 只是转义 |
     * | `q`/`Q` | **空车道** | 2026-11-26 反编译结案；文字型，不是方向箭头 |
     *
     * 大小写必须都收：code8 的 `arrow` 打的是大写 `B`，而 `TencentLaneIconParser`
     * 的 iconKey 会 lowercase 成 `b` —— 只认其中一种会让两个通道口径分裂。
     */
    fun directionOf(c: Char): LaneReading = when (c) {
        '0' -> LaneReading(LaneDirection.STRAIGHT)
        '1' -> LaneReading(LaneDirection.LEFT)
        /*
         * 2026-11-28（P2-1）：`'2'` 是**直行 + 左转**，不是纯直行。
         * 证据：资源 `map_route_guide_ic_lane_2_a_0.xml` 画的是双箭头（直 + 左）。
         * 旧实现返回 STRAIGHT，等于把"可变左"的车道说成"只能直行"。
         */
        '2' -> LaneReading(LaneDirection.STRAIGHT_LEFT)
        // 3/4 于 2026-11-26 对调：3 = 右转、4 = 直行加右转（用户实车确认）
        '3' -> LaneReading(LaneDirection.RIGHT)
        '4' -> LaneReading(LaneDirection.STRAIGHT_RIGHT)
        '5' -> LaneReading(LaneDirection.UTURN)
        '6' -> LaneReading(LaneDirection.LEFT_RIGHT)
        '7' -> LaneReading(LaneDirection.STRAIGHT_LEFT_RIGHT)
        '8' -> LaneReading(LaneDirection.RIGHT_UTURN)
        '9' -> LaneReading(LaneDirection.STRAIGHT_LEFT_UTURN)
        'a', 'A' -> LaneReading(LaneDirection.STRAIGHT_RIGHT_UTURN)
        'b', 'B' -> LaneReading(LaneDirection.LEFT_UTURN)
        'c', 'C' -> LaneReading(LaneDirection.RIGHT_RIGHT_UTURN)
        'e', 'E' -> LaneReading(LaneDirection.RIGHT_LEFT_UTURN)
        // 'f' 比 '9' 多一条左掉头分支，40dp 芯片表达不了：标签取主形并标 rough
        'f', 'F' -> LaneReading(LaneDirection.STRAIGHT_LEFT_UTURN_EXTRA, rough = true)
        // 方案 A：直接显示"可变"，不再当"文字标记"
        '!' -> LaneReading(LaneDirection.VARIABLE_MARK)
        // 2026-11-26 反编译结案：空车道。大小写都收（code8 用 Q、code24 用 q）
        'q', 'Q' -> LaneReading(LaneDirection.EMPTY_LANE)
        else -> LaneReading(LaneDirection.UNKNOWN)
    }
}
