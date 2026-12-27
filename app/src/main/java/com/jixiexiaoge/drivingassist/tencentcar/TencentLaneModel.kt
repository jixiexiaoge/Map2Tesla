package com.jixiexiaoge.drivingassist.tencentcar

import com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlJson

/**
 * 腾讯车道的**纯解析模型**（与高德 `LaneInfo` / `LaneTurnCode` 完全隔离）。
 *
 * 腾讯把一条路口的车道压成**四个等长字符串**，第 i 个字符 = 第 i 条车道：
 *
 * ```
 * arrow     = B204   每车道方向箭头（专属码表，未核准 → 保留原字符）
 * flag      = 0aaa   是否可驶入（实测 a = 可驶入；0 = 含义待核准）
 * property  = 0000   车道属性（边缘车道可能是公交专用道；字符未核准）
 * recommend = 0110   推荐车道（1 = 推荐，0 = 非推荐）
 * ```
 *
 * ## 三条纪律
 * 1. **不截断、不补零、不重排**：四串长度不一致就整组作废（说明数据不完整或串位）；
 * 2. **未知就是未知**：`flag` 里没核准的字符不能默认放行，`property` 非 0 也不能直接叫"公交道"；
 * 3. **推荐 ≠ 自车位置**：候选车道是「推荐 ∩ 可驶入 ∩ 不受已确认限制」，不能当 `current_lane`。
 */
/**
 * 车道能否驶入（2026-11-26 定稿）。
 *
 * `flag`：`a`=可行驶、`b`=**可行驶**（已确认，与 a 同级）、`1`=特殊车道、
 * `0`=不可驶入、`d` 未定义 → UNKNOWN。
 * 判据与 `LanePreviewBuilder.availabilityOf()` 必须保持一致，否则卡片和候选池会各说一套。
 */
internal enum class LaneEnterability { ALLOWED, SPECIAL, BLOCKED, UNKNOWN }

/**
 * 车道属性限制。
 *
 * `property`：`0`=无限制、`g`=**可变车道**（按时段/信号变化）、
 * `f`=**空车道专属属性**（2026-11-26 结案，与 arrow=q 绑定）。
 *
 * `f` 不是"限制"：空车道语义由 arrow 位承载，所以它落 UNKNOWN 而不是新增枚举 ——
 * `enterableRecommended` 只认 NONE，UNKNOWN 天然让空车道进不了候选池。
 */
internal enum class LaneRestriction { NONE, VARIABLE, BUS_ONLY, OTHER, UNKNOWN }

internal data class TencentLaneItem(
    val index: Int,
    val arrowRaw: Char,
    val flagRaw: Char,
    val propertyRaw: Char,
    val recommended: Boolean,
    val enterability: LaneEnterability,
    val restriction: LaneRestriction,
    /** 腾讯资源键：`arrow` 小写、`!`→`text`，拼成 `{arrow}_{flag}_{property}`，如 `b_0_0` */
    val iconKey: String = "",
    /** 已核准的方向集合（允许多个，如直行+右转）。未核准时为空 */
    val directions: List<String> = emptyList(),
    /** 该方向组合是否已核准 */
    val semanticVerified: Boolean = false,
) {
    /**
     * **推荐展示集合**：只要 recommend=1 就展示（可以附未知标记）。
     * 它不代表能走，也不代表安全。
     */
    val recommendedForDisplay: Boolean get() = recommended

    /**
     * **推荐且可进入**：推荐位、已确认可驶入、无已确认专用道限制。
     *
     * 这一层只说明"这条车道能走且被推荐"，**还不等于可以自动变道**。
     */
    val enterableRecommended: Boolean
        get() = recommended &&
            enterability == LaneEnterability.ALLOWED &&
            restriction == LaneRestriction.NONE

    /**
     * **可供就位规划的目标**：在上一层的基线上，再要求**方向语义已核准**。
     *
     * 现在 `directions` 与 `semanticVerified` 都还是空的（箭头字符未标定），
     * 所以这个集合恒为空 —— 这是有意为之：`recommend=1 + flag=a + property=0`
     * 只能证明"能走且推荐"，不能证明"作为自动变道目标已安全"。
     */
    val candidate: Boolean
        get() = enterableRecommended && semanticVerified && directions.isNotEmpty()
}

/**
 * 一组车道图（一个路口/一次引导事件）。
 *
 * 带来源与时间：同一时刻可能先后收到两个路口的车道图，混在一起会给出错误候选。
 */
/**
 * 推荐位的**报告状态**：把"没收到字段"、"收到但全 0"、"有推荐"、"载荷无效"分开，
 * 避免把全 0 读成"全部车道禁行"。
 */
internal enum class LaneRecommendState { NO_FIELD, NONE, PRESENT, INVALID }

internal data class TencentLaneGroup(
    val items: List<TencentLaneItem>,
    val receivedAtMs: Long,
    val receivedMonoMs: Long,
    val routeGeneration: Long,
    val connectionGeneration: Long,
    /** 本地事件身份：没有路口 ID 时用它区分先后两组 */
    val eventKey: Long,
) {
    /** 推荐状态（四态）；全 0 是 NONE，不是"全禁行" */
    val recommendState: LaneRecommendState
        get() = when {
            items.isEmpty() -> LaneRecommendState.NO_FIELD
            items.none { it.recommended } -> LaneRecommendState.NONE
            else -> LaneRecommendState.PRESENT
        }

    /** 推荐且可进入（展示/规划前的候选池） */
    val recommendedCandidates: List<TencentLaneItem> get() = items.filter { it.enterableRecommended }

    /** 可供就位规划：方向已核准（当前恒空，等箭头标定） */
    val executableCandidates: List<TencentLaneItem> get() = items.filter { it.candidate }

    /** 给 8899 页面用；车端协议不吃这个结构。 */
    fun toJson(): String = buildString {
        val recommendedEnterable = recommendedCandidates
        append('{')
        append("\"eventKey\":").append(eventKey)
        append(",\"routeGeneration\":").append(routeGeneration)
        append(",\"connectionGeneration\":").append(connectionGeneration)
        append(",\"receivedAtMs\":").append(receivedAtMs)
        append(",\"candidates\":[")
        recommendedEnterable.forEachIndexed { i, item ->
            if (i > 0) append(',')
            append(item.index)
        }
        append("],\"recommendState\":").append(AidlJson.quote(recommendState.name))
        append(",\"executable\":[")
        executableCandidates.forEachIndexed { i, item ->
            if (i > 0) append(',')
            append(item.index)
        }
        append("],\"items\":[")
        items.forEachIndexed { i, item ->
            if (i > 0) append(',')
            append("{\"index\":").append(item.index)
            append(",\"arrow\":").append(com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlJson.quote(item.arrowRaw.toString()))
            append(",\"flag\":").append(com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlJson.quote(item.flagRaw.toString()))
            append(",\"property\":").append(com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlJson.quote(item.propertyRaw.toString()))
            append(",\"recommended\":").append(item.recommended)
            append(",\"enterability\":").append(com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlJson.quote(item.enterability.name))
            append(",\"restriction\":").append(com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlJson.quote(item.restriction.name))
            append(",\"candidate\":").append(item.candidate)
            append('}')
        }
        append("]}")
    }
}

internal object TencentLaneParser {

    /**
     * 已核准的 `flag` 字符（2026-11-26 用户实车口径定稿）。
     *
     * - `a` = 可行驶；
     * - `b` = **可行驶**（2026-11-26 实车确认，与 `a` 同级；code24 图标 236 帧）；
     * - `1` = 特殊车道（有用途但非普通行驶道）；
     * - `0` = **不可驶入**（旧代码把它当 UNKNOWN，导致"不能走的车道被画成蓝色"）；
     * - `d` = 仍未定义，保持 UNKNOWN。
     */
    private const val FLAG_ALLOWED = 'a'

    /** 与 [FLAG_ALLOWED] 同级：`b` 也可驶入（2026-11-26 实车确认）。 */
    private const val FLAG_ALLOWED_EXTRA = 'b'
    private const val FLAG_SPECIAL = '1'
    private const val FLAG_BLOCKED = '0'

    /** 推荐位：`1` = 推荐，`0` = 非推荐。 */
    private const val RECOMMEND_ON = '1'

    /** 属性位：`0` = 无已确认限制；`g` = **可变车道**；其它字符含义未核准。 */
    private const val PROPERTY_NONE = '0'
    private const val PROPERTY_VARIABLE = 'g'

    /** 空车道专属属性（2026-11-26 结案，与 `arrow=q` 绑定）；**不进 restriction 判定**。 */
    private const val PROPERTY_EMPTY = 'f'

    /** arrow 位 `!` = **可变车道**（2026-11-26 用户实车确认；资源名写作 `text`）。 */
    private const val ARROW_VARIABLE = '!'

    /** arrow 位 `q`/`Q` = **空车道**（2026-11-26 反编译结案，不是坏帧）。 */
    private const val ARROW_EMPTY_LANE = 'q'

    /**
     * 四串字符白名单（2026-11-26 结案版）。
     *
     * 只挡"协议里不可能出现的字符"（控制字符 / 中文 / 符号），**未登记 ≠ 非法**：
     * `q`/`Q`（空车道）、`!`（可变）都是真码。
     *
     * 1126 实测 `BQ004` 与同刻 code24 的五车道图标 100% 逐位对齐 ——
     * 把 Q 当非法字符会让整组作废、车道卡丢帧（这就是上一版的误杀）。
     */
    private val ARROW_CHARS: Set<Char> =
        (('0'..'9') + ('a'..'f') + ('A'..'F') +
            listOf(ARROW_VARIABLE, ARROW_EMPTY_LANE, ARROW_EMPTY_LANE.uppercaseChar())).toSet()
    private val FLAG_CHARS: Set<Char> = (('0'..'9') + ('a'..'f') + ('A'..'F')).toSet()
    private val PROPERTY_CHARS: Set<Char> = (('0'..'9') + ('a'..'g') + ('A'..'G')).toSet()

    /**
     * 展示/解析的长度上限。
     *
     * 文档里 9/10 来自不同显示路径；当前版本按已确认路径取 12，只作**防御性**上限，
     * 不宣称"协议永远最多 N 条"。超限整组作废并留诊断。
     */
    private const val MAX_LANES = 12

    fun parse(
        json: String?,
        receivedAtMs: Long,
        receivedMonoMs: Long,
        routeGeneration: Long,
        connectionGeneration: Long,
        eventKey: Long,
    ): TencentLaneGroup? {
        val root = AidlJson.parse(json) as? Map<*, *> ?: return null
        val arrow = root["arrow"] as? String ?: return null
        val flag = root["flag"] as? String ?: return null
        val property = root["property"] as? String ?: return null
        val recommend = root["recommend"] as? String ?: return null
        return parseStrings(
            arrow, flag, property, recommend,
            receivedAtMs, receivedMonoMs, routeGeneration, connectionGeneration, eventKey,
        )
    }

    /**
     * 广播 2001 的入口（2026-11-27，B1）。
     *
     * 广播只有 `rg_on_lane_lines_arrow/flag/property` 三串 —— **没有推荐位**
     * （recommend 只在 code8 的 `LineInfoModel` 里）。这里用全 0 推荐补齐后
     * 走**同一条**校验，而不是另写一套解析：两个通道对同一字符给出不同结论，
     * 会让"同一个路口换个来源就变色"。
     *
     * 为什么需要这一级：20:01~20:22 实测广播一直在出 arrow，而 code8 零帧 ——
     * 没有这一级，那段路的车道卡只能靠 held 或干脆空白。
     */
    fun parseBroadcast(
        arrow: String,
        flag: String,
        property: String,
        receivedAtMs: Long,
        receivedMonoMs: Long,
        routeGeneration: Long,
        connectionGeneration: Long,
        eventKey: Long,
    ): TencentLaneGroup? = parseStrings(
        arrow, flag, property, "0".repeat(arrow.length),
        receivedAtMs, receivedMonoMs, routeGeneration, connectionGeneration, eventKey,
    )

    private fun parseStrings(
        arrow: String,
        flag: String,
        property: String,
        recommend: String,
        receivedAtMs: Long,
        receivedMonoMs: Long,
        routeGeneration: Long,
        connectionGeneration: Long,
        eventKey: Long,
    ): TencentLaneGroup? {
        val size = arrow.length
        // 四串必须严格等长：任何不一致都意味着数据不完整，整组作废
        if (size == 0 || flag.length != size || property.length != size || recommend.length != size) {
            return null
        }
        if (size > MAX_LANES) return null
        // recommend 只允许 0/1；其它字符以前被静默当成 false，等于伪造"非推荐"
        if (recommend.any { it != '0' && it != RECOMMEND_ON }) return null
        /*
         * 三串白名单（2026-11-26）：坏帧**整组作废**，不能"跳过坏位" ——
         * 跳过会让车道序号整体错位一位，比丢掉整帧更糟。
         */
        if (arrow.any { it !in ARROW_CHARS }) return null
        if (flag.any { it !in FLAG_CHARS }) return null
        if (property.any { it !in PROPERTY_CHARS }) return null
        /*
         * 推荐位：**逐车道独立采信**，不带 flag 交叉否决（2026-11-26 修订）。
         *
         * 反编译证实 `LaneLineView.java` 是逐车道独立读 `recommend.charAt(i)`，没有 flag 条件。
         * BQ004 帧 rec=`01110`，第 2 车道 flag=`1` + prop=`f`（空车道）仍带推荐位，
         * 业务上是"空车道被推荐"，合法 —— 交叉否决会吞掉这个真实绿底。
         *
         * 安全性由下游三层保证，不靠这里否决：
         *   1) 展示：`flag='0'` 的 UNAVAILABLE 在配色里排最前，带 rec 也不画绿；
         *   2) `enterableRecommended` 要求 ALLOWED + 无限制 → 空车道(SPECIAL)/未知属性进不去；
         *   3) `candidate` 还要求 semanticVerified（当前恒 false）→ 永不进 7714 控车。
         */
        fun recommendAt(i: Int): Boolean = recommend[i] == RECOMMEND_ON
        // '!' 在腾讯资源名里写作 text（绘制规则），保留原字符的同时给出资源键
        fun iconOf(arrowChar: Char, flagChar: Char, propertyChar: Char): String {
            val head = if (arrowChar == ARROW_VARIABLE) "text" else arrowChar.lowercaseChar().toString()
            return "${head}_${flagChar}_${propertyChar}"
        }

        val items = ArrayList<TencentLaneItem>(size)
        for (i in 0 until size) {
            val flagChar = flag[i]
            items += TencentLaneItem(
                index = i + 1, // 对外用 1-based，和车端 lane 序号一致
                arrowRaw = arrow[i],
                flagRaw = flagChar,
                propertyRaw = property[i],
                recommended = recommendAt(i),
                enterability = when (flagChar) {
                    // b 与 a 同级：2026-11-26 实车确认可驶入
                    FLAG_ALLOWED, FLAG_ALLOWED_EXTRA -> LaneEnterability.ALLOWED
                    FLAG_SPECIAL -> LaneEnterability.SPECIAL
                    FLAG_BLOCKED -> LaneEnterability.BLOCKED
                    else -> LaneEnterability.UNKNOWN
                },
                restriction = when {
                    // arrow='!' 与 property='g' 都表示可变（2026-11-26 实车确认）
                    property[i] == PROPERTY_VARIABLE || arrow[i] == ARROW_VARIABLE ->
                        LaneRestriction.VARIABLE
                    property[i] == PROPERTY_NONE -> LaneRestriction.NONE
                    /*
                     * `f` = 空车道专属属性：它是"空"这件事的标记，不是通行限制。
                     * 保持 UNKNOWN（而不是新增 EMPTY 枚举）：`enterableRecommended` 只认 NONE，
                     * 让空车道自然进不了候选池，同时不污染其它 flag 的判定。
                     */
                    property[i] == PROPERTY_EMPTY -> LaneRestriction.UNKNOWN
                    // 不把未核准字符直接叫"公交专用道"
                    else -> LaneRestriction.UNKNOWN
                },
                iconKey = iconOf(arrow[i], flagChar, property[i]),
            )
        }
        /*
         * 这里**不需要**额外的"全 z 作废"检查（2026-11-27 核实）：
         * `FLAG_CHARS` 白名单只收 0-9/a-f/A-F，`z` 根本进不来 → 含 z 的组
         * 早在上面就被整组作废了。code8 实测也从不出现 z（3170 个 z token 全来自 code24）。
         *
         * 广播 2001 走同一个 [parseStrings]，所以 B1 接上广播回退后也不会把巡航占位图
         * 当车道。**只有 [TencentLaneIconParser] 需要显式的全 z 过滤** —— 那边没有字符白名单。
         */
        return TencentLaneGroup(
            items = items,
            receivedAtMs = receivedAtMs,
            receivedMonoMs = receivedMonoMs,
            routeGeneration = routeGeneration,
            connectionGeneration = connectionGeneration,
            eventKey = eventKey,
        )
    }
}
