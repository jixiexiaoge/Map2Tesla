package com.jixiexiaoge.drivingassist.tencentcar

import com.jixiexiaoge.drivingassist.tencentcar.aidl.AidlJson

/**
 * code24 / code5 的 `drawableName` 数组 → 与 `LineInfoModel` 同构的车道组。
 *
 * ## 为什么需要它
 *
 * code8（`LineInfoModel` 四串）是**事件驱动**的：1125B 那趟 22 分钟只推了 **23 帧**，
 * 所以车道卡只能亮几秒。而同一份数据腾讯自己每秒都在拉：
 *
 * - pull code24：1409 帧 / 3891 个图标（1Hz，覆盖到最后一秒）
 * - push code5：48 帧，同一个数组
 *
 * 图标名格式 `map_route_guide_ic_lane_{X}_{Y}_{Z}`，X/Y/Z 逐车道对应 code8 的
 * arrow / flag / property。±1.5s 对齐 39 帧实测：arrow 33/39、flag 36/39、property 39/39
 * 完全一致，不一致的全是路口切换的 1.2s 时间错位或大小写 `q`/`Q`，不是字段语义不同。
 * 它**已经**被 `AidlAsyncRequests.LANE_LINE=24` 拉回来存在 `extras["lane"]`，本类只负责解析。
 *
 * ## 四条纪律
 *
 * 1. **只做展示**：产出的组只能进车道卡，绝不进 `laneObs()` / `7714 lane_current`；
 * 2. **`recommended` 恒 false** —— 图标名里没有推荐位，填 true 等于伪造推荐；
 * 3. arrow 字符原样透传给 `LanePreviewBuilder.directionOf()`：0=直行、1=左转、2=直行、
 *    3=直行+右转、4=右转、5=掉头、b/B=左转+掉头、!=文字；图标首位 `6`/`q` 仍未标定，保持"待核"；
 * 4. 长度上限与 [TencentLaneParser] 一致（12），任一元素格式不对就**整组作废**，
 *    不能"跳过坏的那条"——那会让车道序号整体错位一位；
 * 5. **全 `flag='z'` 的组直接作废**（2026-11-27）：`z` 是巡航占位图，不是车道语义，
 *    详见 `parse` 里的注释。
 */
internal object TencentLaneIconParser {

    /**
     * 严格匹配整个资源名：`map_route_guide_ic_lane_1_0_0`。
     *
     * 用 `$` 结尾而不是 contains：资源名后面若挂了别的后缀，说明格式变了，
     * 静默截取会让三个字符错位。
     *
     * arrow 位**允许多字符**（2026-11-26 修）：`text` 是 4 个字符，
     * 旧正则 `(.)_(.)_(.)` 会让 `text_1_g`（实测 105 帧）整组作废、车道图掉回 held。
     * flag / property 仍固定单字符。
     */
    private val ICON = Regex("""map_route_guide_ic_lane_([^_]+)_(.)_(.)$""")

    /** 与 [TencentLaneParser.MAX_LANES] 对齐。 */
    private const val MAX_LANES = 12

    fun parse(
        json: String?,
        receivedAtMs: Long,
        receivedMonoMs: Long,
        routeGeneration: Long,
        connectionGeneration: Long,
        eventKey: Long,
    ): TencentLaneGroup? {
        if (json.isNullOrBlank()) return null
        val root = AidlJson.parse(json) as? List<*> ?: return null
        if (root.isEmpty() || root.size > MAX_LANES) return null

        val items = ArrayList<TencentLaneItem>(root.size)
        for ((i, any) in root.withIndex()) {
            val map = any as? Map<*, *> ?: return null
            val name = map["drawableName"] as? String ?: return null
            val m = ICON.find(name) ?: return null
            /*
             * arrow 位归一化（2026-11-26）：资源名 `text` = code8 的 `!`（可变车道）；
             * `q` 是单字符，原样保留 = 空车道（2026-11-26 反编译结案）。
             * 其余多字符（如 `BQ`）仍是非法，整组作废 —— 不能猜。
             */
            val arrowRaw = m.groupValues[1]
            val arrow = when (arrowRaw) {
                "text" -> '!'
                else -> arrowRaw.singleOrNull() ?: return null
            }
            val flag = m.groupValues[2].firstOrNull() ?: return null
            val prop = m.groupValues[3].firstOrNull() ?: return null
            items += TencentLaneItem(
                // 对外 1-based，与 code8 的 index 口径保持一致
                index = i + 1,
                arrowRaw = arrow,
                flagRaw = flag,
                propertyRaw = prop,
                recommended = false,
                /*
                 * 判据必须与 TencentLaneParser 完全一致：
                 * flag a=可行驶 / 1=特殊 / 0=不可驶入；property 0=无限制 / g=可变。
                 * 两个通道对同一字符给出不同结论，会让"同一个路口换个来源就变色"。
                 */
                enterability = when (flag) {
                    // b 与 a 同级（2026-11-26 实车确认）
                    'a', 'b' -> LaneEnterability.ALLOWED
                    '1' -> LaneEnterability.SPECIAL
                    '0' -> LaneEnterability.BLOCKED
                    else -> LaneEnterability.UNKNOWN
                },
                restriction = when {
                    // prop='g' 或 arrow='!' 都是可变（2026-11-26 实车确认）
                    prop == 'g' || arrow == '!' -> LaneRestriction.VARIABLE
                    prop == '0' -> LaneRestriction.NONE
                    else -> LaneRestriction.UNKNOWN
                },
                // iconKey 仍还原成资源名形态（`!` → text），下游按资源键查图标
                iconKey = "${if (arrow == '!') "text" else arrow.lowercaseChar()}_${flag}_${prop}",
            )
        }
        /*
         * 全 z 组一律作废（2026-11-27，20:39 日志 1399 帧 / 3170 个 z token 实锤）。
         *
         * `z` 是腾讯的**巡航占位图**：没有路口引导时它自己画一排默认车道条撑住 UI，
         * 而 `LineInfoModel`（code8）从不出 'z'。把它当真实车道组消费有两个后果：
         * 1. 巡航段卡片出现一排"待核灰块"，读起来像"有车道信息但看不懂"；
         * 2. 污染 `laneGroupForDisplay` 的 held 缓存 —— 路口临近时可能短暂显示这组占位。
         *
         * **混合组保留**（部分 z、部分非 z）：那更像渐进渲染帧，整组扔掉会让卡片闪断，
         * 比多一条待核车道更糟。
         */
        if (items.all { it.flagRaw == 'z' }) return null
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
