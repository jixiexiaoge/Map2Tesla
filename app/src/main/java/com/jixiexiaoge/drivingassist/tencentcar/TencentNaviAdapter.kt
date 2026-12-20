package com.jixiexiaoge.drivingassist.tencentcar

import com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlJson
import com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlPollInput
import com.jixiexiaoge.drivingassist.navigation.CoordinateConverter

/**
 * 腾讯 AIDL 的**标准化导航快照**（业务层唯一读到的结构）。
 *
 * 两条硬规则（对应评审里「旧数据被重新标为新鲜」那条）：
 * 1. `null` 表示未知，**不是 0**，也不代表"沿用上一次"；
 * 2. 每个数据组带**自己的**获取时刻（`guideAtMs` / `locationAtMs`）——
 *    引导 5 秒才拉一次，缓存值绝不能因为"本轮又过了一遍"而变新鲜。
 */
/** 引导的可用性：把"有时间"和"能用"分成三态 */
internal enum class GuideStatus { AVAILABLE, UNAVAILABLE, CONFLICT }

internal data class TencentNaviSnapshot(
    val routeGeneration: Long,
    /** 本拍轮询的时刻（墙钟，仅用于协议时间戳） */
    val polledAtMs: Long,
    /** 本拍轮询的单调时刻（有效期判断用它） */
    val polledMonoMs: Long,
    /** 导航状态：`null` = 本拍读取失败（**未知**），不等于"没在导航" */
    val navigating: Boolean?,
    /** 转换后的标准坐标（WGS84）：入 tracker / 7714 只能用这一对 */
    val latitude: Double? = null,
    val longitude: Double? = null,
    /** 腾讯原样坐标（GCJ-02 等，取决于 `type`）；仅用于诊断对照，**不可**直接当 WGS84 发出去 */
    val rawLatitude: Double? = null,
    val rawLongitude: Double? = null,
    /**
     * 本拍实际选作 `heading_deg` 的值。
     *
     * 默认来自 48 的 `direction`（车头朝向）；code65 只作可选源，见 [headingSource]。
     */
    val headingDeg: Double? = null,
    /** 48 `direction` 原值（归一 0..360），双轨对照用，**不因 65 有值就丢** */
    val heading48Deg: Double? = null,
    /**
     * code65 `NaviDirectionModel.naviDirection`（归一 0..360）；null = 未取到/过期/非法。
     *
     * 语义未标定：实测同窗口 48≈258°、65≈106°（差 152°），所以默认不采用。
     */
    val naviDirection65Deg: Double? = null,
    /** 本拍 heading 用的是哪一路：`aidl-48` / `aidl-65` */
    val headingSource: String = "aidl-48",
    val speedKph: Double? = null,
    /**
     * AIDL 侧 GNSS 原始定位精度（code0 / code73）。
     *
     * 与引擎 `dumpFreePos.accuracyM` 是**不同口径**，不要互换：定位质量门优先用本字段，
     * 引擎值只进 8088 旁证（实测 2.4~6.92m，本趟 >30m 零触发）。
     */
    val accuracyM: Double? = null,
    /** 上游定位时间（epoch ms），用于判断定位本身是否过期 */
    val locationSourceTimeMs: Long? = null,
    /** 引导真正取到的时刻；0 表示从未取到 */
    val guideAtMs: Long = 0L,
    val locationAtMs: Long = 0L,
    /** 单调时刻版本：有效期只认它 */
    val guideMonoMs: Long = 0L,
    val locationMonoMs: Long = 0L,
    val roadName: String? = null,
    /** Carrot 转向码（12 左 / 13 右），未标定的码为 null */
    val turnCode: Int? = null,
    /** 腾讯原始转向码（未映射）；映射结果见 [turnCode] */
    val rawTurnCode: Int? = null,
    /**
     * 本拍 `turnCode` 到底取自哪一路：`broadcast` / `aidl` / `broadcast-arrival`。
     *
     * 2026-11-25 起**广播为主、AIDL 辅助**：广播方向在 TTL 内且能映射时优先，
     * 否则回退 AIDL。诊断页必须能看到来源，否则"两边不一致"时无法判断谁生效。
     */
    val turnSource: String = "aidl",
    val turnDistanceM: Int? = null,
    val nearDirection: String? = null,
    /**
     * **紧邻的下一段**引导（AIDL 4/49 的 `closeIntersection*`，2026-11-28）。
     *
     * 只有两个路口很近时腾讯才给这组字段；它是 `guidance_next` 唯一标准化的腾讯来源
     * （之前该流完全空白，从未调用过 `tracker.update("guidance_next")`）。
     *
     * `nextTurnCode` 走的是与当前段同一张 AIDL 码表；映射不出来的码（如 61「到达」）
     * 保持 null —— 宁可下一段空着，也不要把"到达终点"画成一次转向。
     */
    val nextTurnCode: Int? = null,
    val rawNextTurnCode: Int? = null,
    val nextTurnDistanceM: Int? = null,
    val remainDistanceM: Int? = null,
    val remainTimeSec: Int? = null,
    val roadLimitKph: Int? = null,
    /**
     * code4 `roadClass` 原码（实测分布 6=1264 帧 / 0=80 / 8=56）。
     *
     * **与 Carrot `roadcate`（0=高速, 8=地方）不是同一码域**，所以只作诊断对照，
     * 不直接当 7714 的 road_category。
     */
    val roadClassRaw: Int? = null,
    val lightsText: String? = null,
    /** 引导是否来自实时推送（回调 4）；49 轮询时为 false */
    val guideFromPush: Boolean = false,
    /** 引导可用性（三态） */
    val guideStatus: GuideStatus = GuideStatus.UNAVAILABLE,
    /** 同一次**测量**的首次接收时刻（单调）；48.time 不变时不推进 */
    val locationMeasuredMonoMs: Long = 0L,
    /** 17 报上来的道路匹配 linkId；null/0 = 没有匹配证据 */
    val matchedLinkId: Long? = null,
    /**
     * 推送与轮询的引导**明显矛盾**（距离差 > 500m）。
     *
     * 实车 16:14 段出现过：推送已是新路线右转 821m，轮询仍是旧路线左转 3325m。
     * 双源均合格且矛盾时撤销引导；诊断仍保留冲突。
     */
    val guideConflict: Boolean = false,
    val source: String = "aidl",
) {
    /** 引导是否在窗口内真正取到过（缓存不算新鲜）。入参是**单调**时钟。 */
    fun guideFreshAt(monoNowMs: Long, timeoutMs: Long): Boolean =
        guideMonoMs > 0 && monoNowMs - guideMonoMs in 0..timeoutMs

    fun locationFreshAt(monoNowMs: Long, timeoutMs: Long): Boolean =
        locationMonoMs > 0 && monoNowMs - locationMonoMs in 0..timeoutMs
}

/**
 * 腾讯载荷 → [TencentNaviSnapshot]。
 *
 * 只做「解析 + 单位/坐标/枚举转换」，不做仲裁、不写全局状态。
 * 解析严格要求：枚举必须是**精确整数**（`2.9` 不是 2）；尾随垃圾整包作废。
 */
internal object TencentNaviAdapter {

    /**
     * 转向码映射：**只收有证据的码**（见 [TencentDirection]）。
     *
     * 两套码分开命名（`_BC_` 广播 / `_AIDL_` AIDL），因为它们只在 2/3/4 上重合：
     * 拿 AIDL 的 20 去查广播表会得到"靠右"，而广播里 20 根本不是靠右。
     */
    private const val TENCENT_LEFT = 2
    private const val TENCENT_RIGHT = 3

    /** 掉头（2026-11-21 16:27 江厍路实测） */
    private const val TENCENT_UTURN = 4

    // —— 广播 2002 `rg_on_direction` 独有码 ——
    private const val TENCENT_BC_KEEP_RIGHT = 5
    /** 靠右的另一种广播码（2026-11-25 实车 HUD 对照：**是向右**，不是向左） */
    private const val TENCENT_BC_KEEP_RIGHT_ALT = 11
    /**
     * **沿主路直行**（1944 日志 687 帧 + 用户 HUD 口径）。
     *
     * 2026-11-25 之前这里叫 `TENCENT_BC_KEEP_LEFT = 12` 并下发 102 靠左 —— **错误控车**。
     * 现在落 51 直行；真正的靠左是下面的 7。
     */
    private const val TENCENT_BC_ALONG_MAIN = 12
    /** 靠左行驶（用户口径确认，无逐个路口 HUD 对照） */
    private const val TENCENT_BC_KEEP_LEFT = 7
    private const val TENCENT_BC_EXIT_RIGHT = 85
    private const val TENCENT_BC_STRAIGHT = 89

    // —— AIDL 49 `nextIntersectionType` 独有码 ——
    private const val TENCENT_AIDL_KEEP_RIGHT = 20
    private const val TENCENT_AIDL_KEEP_RIGHT_ALT = 22
    /** 沿主路直行（与广播 12 同义） */
    private const val TENCENT_AIDL_ALONG_MAIN = 81
    /** 靠左行驶（与广播 7 同义） */
    private const val TENCENT_AIDL_KEEP_LEFT = 10
    private const val TENCENT_AIDL_EXIT_RIGHT = 66
    private const val TENCENT_AIDL_STRAIGHT = 90

    /** Carrot 转向码（取自 `AmapManeuver`：2→12 左转、3→13 右转）。 */
    private const val CARROT_TURN_LEFT = 12
    private const val CARROT_TURN_RIGHT = 13

    /** Carrot 掉头（`AmapManeuver` 8 → 14）。腾讯 4=掉头，2026-11-21 16:27 实测 1 帧（江厍路，18m） */
    private const val CARROT_TURN_UTURN = 14

    /*
     * 以下三个是 Carrot **已有实车验证**的码（复用它，不新造）：
     * `AmapBroadcastMapping` 里 51→"直行"、101→"右前方"、102→"靠左行驶"，
     * `AmapManeuverIcon` 里 5/66/101→KeepRight 早就有图标分支。
     * `AmapManeuver.kt` 明确记录过：10.0.3 曾改成 1006/1007，**实测车机表现不对**，
     * 已回退。所以这里继续用 101/102，不要"为了语义精确"再换一次。
     */
    private const val CARROT_TURN_STRAIGHT = 51
    private const val CARROT_KEEP_RIGHT = 101
    private const val CARROT_KEEP_LEFT = 102

    /**
     * 分批放量开关：每组都能单独关掉。
     *
     * 关掉只是让那几个码返回 null（等于"未标定"），不改变任何其它逻辑，
     * 所以路测时一旦发现车机 HUD 表现不对，改一个 `true`→`false` 就能定位到具体哪组。
     *
     * - [WIRE_STRAIGHT]：直行/沿主路直行会从"无动作(-1)"变成"有动作(51)"，HUD 可能常驻直行箭头
     *   —— 这是本轮 26% 帧的行为变化，也覆盖 12/81（它们以前错落 102 靠左，现在必须落 51）；
     * - [WIRE_KEEP_LEFT]：**默认 false**。7/10 的"靠左行驶"只有用户口述 + 357 帧航向，
     *   没有逐个路口的 HUD 对照；且 102 会命中 `LeftGuidancePolicy.forkLeftCodes`，
     *   用户开"抑制高速靠左引导"时会被撤销（预期行为）。要放量时改 true 即可；
     * - [WIRE_EXIT_RIGHT]：出口码证据弱（21 帧），但方向是"右"，误发风险低于靠左。
     */
    private const val WIRE_STRAIGHT = true
    private const val WIRE_KEEP_LEFT = false
    private const val WIRE_EXIT_RIGHT = true

    /**
     * heading_deg 的取值源开关。
     *
     * - `aidl-48`（默认）：48 的 `direction`，实车已长期使用；
     * - `aidl-65`：改用 code65 `naviDirection`，**必须先在 8088 上跑一轮双轨对照**，
     *   尤其转弯/掉头，确认 65 到底是"车头"还是"导航期望方向"再切。
     */
    private const val HEADING_SOURCE = "aidl-48"

    /** code65 的有效期：1Hz 异步拉取，3 秒没有新值就当过期（不能拿旧值续命）。 */
    private const val NAVI_DIRECTION_TTL_MS = 3_000L

    /** 导航中 */
    private const val STATE_NAVIGATING = 1

    /** 路线规划中（实测在进入导航前出现 9 次） */
    private const val STATE_PLANNING = 0

    /**
     * 巡航（实测：状态 3 与 `mode=3`、广播 `TYPE=20` 同现，出现在行程末尾 93 次）。
     * **它不是路线导航**，也不是"到达"：巡航可以继续有道路观测，但不能沿用旧路线引导。
     */
    private const val STATE_CRUISING = 3

    @Suppress("LongMethod")
    fun toSnapshot(
        input: AidlPollInput,
        routeGeneration: Long,
        guideBoundaryMonoMs: Long = 0L,
        guideTtlMs: Long = 5_000L,
    ): TencentNaviSnapshot {
        /*
         * 引导选源：**先分别解析，再按"有效 + 更新"仲裁**。
         *
         * 不能只比时间戳：推送可能更晚但内容无效（空/坏包），那时它会压住仍然有效的轮询值。
         */
        val pushGuide = AidlJson.parse(input.pushedGuideJson) as? Map<*, *>
        val pollGuide = AidlJson.parse(input.guideJson) as? Map<*, *>
        /*
         * 资格优先于时间：能解析成 Map 不代表是"引导"。
         * 空 Map / 只有无关字段的坏包，即使更新也不能压住仍有效的另一路。
         */
        // 资格 = 字段合格 + 观测时间在窗口内 + 不早于当前路线边界。
        // 过期推送没有否决权，边界前的旧观测也不该参与冲突判定。
        fun eligibleAt(map: Map<*, *>?, observedMono: Long): Boolean =
            guideEligible(map) &&
                observedMono > 0 &&
                input.monoMs - observedMono in 0..guideTtlMs &&
                observedMono >= guideBoundaryMonoMs

        val pushEligible = eligibleAt(pushGuide, input.pushedGuideMonoMs)
        val pollEligible = eligibleAt(pollGuide, input.guideMonoMs)
        val usePush = when {
            pushEligible && pollEligible -> input.pushedGuideMonoMs >= input.guideMonoMs
            pushEligible -> true
            pollEligible -> false
            else -> false // 两路都不合格：按"没有引导"处理，不拿坏包冒充新动作
        }
        val guideAtMs = if (usePush) input.pushedGuideAtMs else input.guideAtMs
        val guideMonoMs = if (usePush) input.pushedGuideMonoMs else input.guideMonoMs
        /*
         * 资格必须落到**输出**上：两路都不合格时 guide 就是 null，
         * 不能让"没资格"只影响选源、然后照样从无资格的包里解析出限速/距离。
         */
        /*
         * 冲突判定不只看距离：动作不同、距离差过大，都说明**两份数据不属于同一条路线**。
         * 这时候谁"更新"没有意义（旧路线缓存可以被反复重读），只能撤销无法确认的字段。
         */
        val guideConflict = pushEligible && pollEligible && run {
            val pd = pushGuide?.strictInt("nextIntersectionRemainDistance")
            val qd = pollGuide?.strictInt("nextIntersectionRemainDistance")
            val distanceConflict = pd != null && qd != null && kotlin.math.abs(pd - qd) > 500
            val pt = pushGuide?.strictInt("nextIntersectionType")
            val qt = pollGuide?.strictInt("nextIntersectionType")
            /*
             * 只有**双方都已标定**的动作码不同，才算真的路线冲突。
             *
             * 实测接近终点时：推送(code4)=2/3，轮询(49)=60/61/62（方格旗到达细分）。
             * 旧逻辑 `pt != qt` 会把这种正常差异判成冲突 → guide=null →
             * 连距离/限速/路名一起被撤掉。未标定的码语义是"到达/细分"，不是左右转，
             * 不能拿它否定一个已标定的动作。
             */
            val turnConflict = pt != null && qt != null && pt != qt &&
                mapAidlTurnCode(pt) != null && mapAidlTurnCode(qt) != null
            distanceConflict || turnConflict
        }
        val guide = when {
            guideConflict -> null // 无法确认归属 → 本拍不出引导，保留诊断
            usePush -> pushGuide
            pollEligible -> pollGuide
            else -> null
        }
        val guideStatus = when {
            guideConflict -> GuideStatus.CONFLICT
            guide != null -> GuideStatus.AVAILABLE
            else -> GuideStatus.UNAVAILABLE
        }
        val location = AidlJson.parse(input.locationJson) as? Map<*, *>

        /*
         * 导航状态**只认显式值**。
         * 以前写成「state 为空但有引导就推定为导航中」——而那个引导可能来自缓存，
         * 于是"状态读取失败 + 旧引导"会被判成正在导航，进而把旧引导发给车端。
         * 现在 state 读不到就是 null（未知），由业务层决定怎么保守处理。
         */
        val navigating: Boolean? = when (input.state) {
            STATE_NAVIGATING -> true
            // 实测一次行程的状态序列：-1 → 0 → 1 ... → -1 → 3
            STATE_PLANNING, STATE_CRUISING -> false
            // -1 与读取失败都表示"不知道"，交给业务层保守处理，不能当成"没在导航"
            else -> null
        }

        val lat = location?.strictDouble("lat")
        val lon = location?.strictDouble("lon")
        val wgs = if (lat != null && lon != null && valid(lat, lon)) {
            when (location.strictInt("type")) {
                /*
                 * 0 = 未标注（真机实测就是 0，2026-11-21 19:41 /api.location.type=0）。
                 * 12.7.1 对所有帧按 GCJ 转换且与地图吻合，所以 0 按 GCJ 处理。
                 * 只把**明确标注**的 2 当 WGS 直通；其它未知值仍然拒绝，不猜。
                 */
                0, 1 -> CoordinateConverter.gcj02ToWgs84(lat, lon)
                2 -> lat to lon
                else -> null
            }
        } else {
            null
        }

        // 49（AIDL）与 2002（广播）**不是同一张码表**：实测 AIDL 的 60/62 在广播里被压成 87，
        // 也有广播出现、AIDL 没有的码。两边各留原码、各用各的翻译函数，未知码不猜左右转。
        /*
         * heading 双轨：48 的 direction（车头）与 code65 naviDirection（导航侧方向）。
         * 默认用 48；65 只在 TTL 内且在 0..360 才可用，缺失时绝不返回 null 让车端丢航向。
         */
        val heading48 = location?.strictDouble("direction")?.normalizeHeading()
        val naviDirection65 = (AidlJson.parse(input.naviDirectionJson) as? Map<*, *>)
            ?.strictDouble("naviDirection")
            ?.takeIf { it.isFinite() && it in 0.0..360.0 }
            ?.normalizeHeading()
            ?.takeIf {
                input.naviDirectionMonoMs > 0 &&
                    input.monoMs - input.naviDirectionMonoMs in 0..NAVI_DIRECTION_TTL_MS
            }

        val rawTurn = guide?.strictInt("nextIntersectionType")
        val turnCode = mapAidlTurnCode(rawTurn)
        /*
         * 紧邻下一段（`closeIntersection*`）。
         *
         * 长度只认 > 0：实测该字段缺失时给 0，而 0 米不是"就在眼前"，
         * 是"这一帧没有下一段"。
         */
        val rawCloseTurn = guide?.strictInt("closeIntersectionType")
        val closeDist = guide?.strictInt("closeIntersectionLength")?.takeIf { it > 0 }

        return TencentNaviSnapshot(
            routeGeneration = routeGeneration,
            polledAtMs = input.receivedAtMs,
            polledMonoMs = input.monoMs,
            navigating = navigating,
            latitude = wgs?.first,
            longitude = wgs?.second,
            rawLatitude = lat?.takeIf { lon != null && valid(it, lon) },
            rawLongitude = lon?.takeIf { lat != null && valid(lat, it) },
            heading48Deg = heading48,
            naviDirection65Deg = naviDirection65,
            headingDeg = if (HEADING_SOURCE == "aidl-65") naviDirection65 ?: heading48 else heading48,
            headingSource = if (HEADING_SOURCE == "aidl-65" && naviDirection65 != null) "aidl-65" else "aidl-48",
            /*
             * 48 的 speed **实测就是 km/h**（原始 61.344 与广播 63 km/h 对得上）。
             * 之前这里乘了 3.6，同一帧会变成 220.8 km/h —— 直接下发错误车速。
             * 单位归一放在这一层：下游（VehicleData / NaviPositionSample）一律 km/h，
             * 只有 7000 载荷的 `gps_speed` 需要 m/s，那一步在 Bridge.toFields() 里 ÷3.6。
             */
            speedKph = location?.strictDouble("speed")?.takeIf { it.isFinite() && it in 0.0..300.0 },
            accuracyM = location?.strictDouble("accuracy")?.takeIf { it > 0.0 },
            locationSourceTimeMs = location?.strictLong("time")?.takeIf { it > 0 },
            guideAtMs = guideAtMs,
            locationAtMs = input.locationAtMs,
            guideMonoMs = guideMonoMs,
            locationMonoMs = input.locationMonoMs,
            guideFromPush = usePush,
            guideConflict = guideConflict,
            guideStatus = guideStatus,
            locationMeasuredMonoMs = input.locationMeasuredMonoMs,
            roadName = guide?.strictString("roadName")?.takeIf { it.isNotBlank() },
            turnCode = turnCode,
            rawTurnCode = rawTurn,
            turnDistanceM = guide?.strictInt("nextIntersectionRemainDistance")?.takeIf { it >= 0 },
            nextTurnCode = mapAidlTurnCode(rawCloseTurn).takeIf { closeDist != null },
            rawNextTurnCode = rawCloseTurn,
            nextTurnDistanceM = closeDist,
            nearDirection = guide?.strictString("nextIntersectionRoadName")?.takeIf { it.isNotBlank() }
                ?: guide?.strictString("newRoadName")?.takeIf { it.isNotBlank() },
            // 到达时腾讯会给 0：这是**合法终点值**，不能当缺失，否则会留下上一份 route source
            remainDistanceM = guide?.strictInt("totalRemainDistance")?.takeIf { it >= 0 },
            remainTimeSec = guide?.strictInt("remainSeconds")?.takeIf { it >= 0 },
            roadLimitKph = guide?.strictInt("limitSpeedKmph")?.takeIf { it in 1..249 },
            roadClassRaw = guide?.strictInt("roadClass")?.takeIf { it >= 0 },
        )
    }

    /**
     * 一条引导载荷是否**够资格**当引导：至少有一个已核准的语义字段。
     *
     * 判据只用"这个字段存在且类型合法"，不判断业务合理性（那是业务层的事）。
     */
    private fun guideEligible(map: Map<*, *>?): Boolean {
        if (map == null) return false
        return map.strictInt("nextIntersectionRemainDistance") != null ||
            map.strictInt("totalRemainDistance") != null ||
            map.strictInt("remainSeconds") != null ||
            map.strictString("roadName")?.isNotBlank() == true ||
            map.strictInt("nextIntersectionType") != null ||
            /*
             * 紧邻下一段（2026-11-28）：只有 `closeIntersection*` 的帧也是真引导。
             * 不加这一条，这种帧会被判成"没有语义字段"整包丢掉 ——
             * 而它恰恰是 `guidance_next` 的唯一来源。
             */
            map.strictInt("closeIntersectionType") != null ||
            map.strictInt("closeIntersectionLength") != null
    }

    /**
     * AIDL 49 `nextIntersectionType` → Carrot 转向码。
     *
     * 2026-11-25 按 1726 帧真车日志补齐（广播为主、这里是**辅助**路）：
     * 90=直行(452)、20/22=靠右(318+212)、66=靠右出口(21)、81=靠左(476)。
     *
     * 60/61/62 = 方格旗「到达终点」（16:30 日志 60×19、61×8 实证），不是左右转；
     * 61 还会同时出现在 closeIntersectionType 里。语义是"到达"，不是转向，
     * 所以保持 null；是否映射成到达提示由业务层按状态决定。
     *
     * 8（匝道汇入）只有 5 帧、方向取决于匝道形状，**故意不接**。
     */
    fun mapAidlTurnCode(raw: Int?): Int? = when (raw) {
        TENCENT_LEFT -> CARROT_TURN_LEFT
        TENCENT_RIGHT -> CARROT_TURN_RIGHT
        TENCENT_UTURN -> CARROT_TURN_UTURN

        TENCENT_AIDL_STRAIGHT -> if (WIRE_STRAIGHT) CARROT_TURN_STRAIGHT else null
        TENCENT_AIDL_KEEP_RIGHT, TENCENT_AIDL_KEEP_RIGHT_ALT -> CARROT_KEEP_RIGHT
        // 81 = 沿主路直行。**绝不能落 102 靠左**（那是 2026-11-25 之前错误控车的根因）
        TENCENT_AIDL_ALONG_MAIN -> if (WIRE_STRAIGHT) CARROT_TURN_STRAIGHT else null
        TENCENT_AIDL_EXIT_RIGHT -> if (WIRE_EXIT_RIGHT) CARROT_KEEP_RIGHT else null
        TENCENT_AIDL_KEEP_LEFT -> if (WIRE_KEEP_LEFT) CARROT_KEEP_LEFT else null

        else -> null
    }

    /**
     * 广播 2002 `rg_on_direction` → Carrot 转向码。
     *
     * 与 [mapAidlTurnCode] **分表但同义**：同一个物理动作两边必须落到同一个 Carrot 码
     * （89/90 都 → 51，5/11/20/22 都 → 101，**12/81 都 → 51（沿主路直行）**）。
     *
     * 2026-11-25 修正注释：这里原来写"12/81 都 → 102"。12/81 确实是"沿主路直行"，
     * 但下发的是 51 直行，**不是** 102 靠左 —— 102 只在 7/10（真靠左）时才落。
     * 按旧注释"修回去"会重演 11-25 之前那个错误控车的事故。
     *
     * 实测广播把 AIDL 的 60/62 统一发成 87，所以 87 在这里是 null（到达，不是转向）。
     */
    fun mapBroadcastTurnCode(raw: Int?): Int? = when (raw) {
        TENCENT_LEFT -> CARROT_TURN_LEFT
        TENCENT_RIGHT -> CARROT_TURN_RIGHT
        /*
         * 4 在本函数（**方向码空间**）是"掉头"，且只在 AIDL 侧有证据、广播侧零观测。
         *
         * 不要与 2001/车道 arrow 的 `4` 混淆：那个是"直行加右转"（2026-11-26 用户定稿，
         * 与方向码 4 无关）。两个码空间同值不同义，混用会把直行加右转当成掉头。
         * 这里故意不接：真出现 4 就退回 AIDL 那一侧，不做跨码表推测。
         */
        TENCENT_BC_STRAIGHT -> if (WIRE_STRAIGHT) CARROT_TURN_STRAIGHT else null
        TENCENT_BC_KEEP_RIGHT, TENCENT_BC_KEEP_RIGHT_ALT -> CARROT_KEEP_RIGHT
        // 12 = 沿主路直行（不是靠左）；与 AIDL 81 同义，必须落到同一个 Carrot 码
        TENCENT_BC_ALONG_MAIN -> if (WIRE_STRAIGHT) CARROT_TURN_STRAIGHT else null
        TENCENT_BC_EXIT_RIGHT -> if (WIRE_EXIT_RIGHT) CARROT_KEEP_RIGHT else null
        TENCENT_BC_KEEP_LEFT -> if (WIRE_KEEP_LEFT) CARROT_KEEP_LEFT else null

        else -> null
    }

    private fun valid(lat: Double, lon: Double): Boolean =
        lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

    private fun Double.normalizeHeading(): Double {
        val value = this % 360.0
        return if (value < 0) value + 360.0 else value
    }

    /**
     * 严格整数：`2.9` / `"2"` / `true` 一律返回 null。
     * 腾讯的枚举字段如果被截断成 `2.9 → 2`，就会把「某个未知动作」翻译成「左转」，
     * 这是会直接下发到车端的错误。
     */
    private fun Map<*, *>.strictInt(key: String): Int? {
        val value = this[key] as? Number ?: return null
        val asDouble = value.toDouble()
        if (!asDouble.isFinite()) return null
        if (asDouble % 1.0 != 0.0) return null
        if (asDouble < Int.MIN_VALUE.toDouble() || asDouble > Int.MAX_VALUE.toDouble()) return null
        return asDouble.toInt()
    }

    private fun Map<*, *>.strictLong(key: String): Long? {
        val value = this[key] as? Number ?: return null
        val asDouble = value.toDouble()
        if (!asDouble.isFinite() || asDouble % 1.0 != 0.0) return null
        return asDouble.toLong()
    }

    private fun Map<*, *>.strictDouble(key: String): Double? =
        (this[key] as? Number)?.toDouble()?.takeIf { it.isFinite() }

    private fun Map<*, *>.strictString(key: String): String? = this[key] as? String
}
