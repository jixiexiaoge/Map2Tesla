package com.jixiexiaoge.drivingassist.tencentcar

/**
 * 一条腾讯广播的**解析结论**。
 *
 * 存在的理由：原来的 `parse()` 只回答「这条包解析出来了吗」，调用方无法区分
 * 「收到了一个合法的撤旧事件」和「来了一个空包/坏包」。于是空的 2003 也会让面板
 * 标成「实时广播」，坏包还能把上一帧的期限往后拖。这里把两件事拆开：
 * `receivedCount` 只统计收到，[ACCEPTED]/[RETRACTED] 才能更新有效快照。
 */
internal enum class TencentCarOutcome(val wire: String) {
    /** 有可用字段，可作为当前事实 */
    ACCEPTED("accepted"),

    /** 合法的撤旧事件（2001 show=false、2004/2005 active=false） */
    RETRACTED("retracted"),

    /** 已识别的类型，但字段不完整 */
    INCOMPLETE("incomplete"),

    /** 键冲突、数值非法，整包不可用 */
    INVALID("invalid"),

    /** 已识别但本版本没有验证过的载荷（如 2003），或未注册的类型 */
    UNSUPPORTED("unsupported"),

    /** KEY_TYPE 缺失或无法解析，连类型都不知道 */
    UNKNOWN_TYPE("unknown_type"),
    ;

    /** 只有这两种能更新有效快照 */
    val usable: Boolean get() = this == ACCEPTED || this == RETRACTED
}

internal data class TencentCarPacket(
    /** 解析出的类型；KEY_TYPE 不可解析时为 null */
    val type: Int?,
    val outcome: TencentCarOutcome,
    /** 机读原因，用于健康区与事件取证；不含任何坐标或原文 */
    val reason: String,
    /** 只有当类型被识别时才有值；不代表一定可用 */
    val frame: TencentCarBroadcast?,
)

internal data class TencentCarBroadcast(
    val type: Int,
    val observations: Map<String, String>,
    val outcome: TencentCarOutcome = TencentCarOutcome.ACCEPTED,
    /**
     * `2000 / TYPE=6|22` 携带的目的地（已换算 WGS-84）。
     *
     * 刻意**不放进 [observations]**：面板会把 observations 原样铺成指标，
     * 坐标一旦进去就等于把精确位置发到局域网页面上。这里单独存，展示只给名称。
     */
    val destination: TencentDestination? = null,
) {
    val laneDisplayStatus: LaneDisplayStatus?
        get() = if (type != 2001) null else when {
            outcome == TencentCarOutcome.RETRACTED -> LaneDisplayStatus.HIDDEN
            "lane_display_count" in observations -> LaneDisplayStatus.RAW_GROUP
            else -> LaneDisplayStatus.INCOMPLETE
        }

    enum class LaneDisplayStatus { HIDDEN, RAW_GROUP, INCOMPLETE }

    companion object {
        const val ACTION = "WECARNAVIAUTO_STANDARD_BROADCAST_SEND"
        const val LEGACY_ACTION = "com.tencent.wecarnavi.sdk.standard.broadcast.send"

        /** 兼容入口：只关心「有没有可展示的帧」时用它；需要区分结论请用 [classify]。 */
        fun parse(action: String?, extra: (String) -> Any?): TencentCarBroadcast? =
            classify(action, extra).frame

        @Suppress("CyclomaticComplexMethod", "LongMethod", "ReturnCount")
        fun classify(action: String?, extra: (String) -> Any?): TencentCarPacket {
            if (action != ACTION && action != LEGACY_ACTION) {
                return TencentCarPacket(null, TencentCarOutcome.UNKNOWN_TYPE, "action_mismatch", null)
            }
            val primary = extra("KEY_TYPE")
            val legacy = extra("KEY_TPYE")
            val type = integer(primary ?: legacy)
                ?: return TencentCarPacket(null, TencentCarOutcome.UNKNOWN_TYPE, "key_type_missing", null)
            if (primary != null && legacy != null && integer(legacy) != type) {
                return TencentCarPacket(type, TencentCarOutcome.INVALID, "key_type_conflict", null)
            }
            if (type !in KNOWN_TYPES) {
                return TencentCarPacket(type, TencentCarOutcome.UNSUPPORTED, "unregistered_type", null)
            }
            val data = linkedMapOf<String, String>()
            fun add(key: String, value: Any?) {
                if (value != null) data[key] = value.toString()
            }
            fun measures(vararg keys: String) = keys.forEach { key ->
                val value = extra(key) as? Number
                add(key, value?.takeIf { it.toDouble().isFinite() && it.toDouble() >= 0 })
            }
            fun texts(vararg keys: String) = keys.forEach { key ->
                add(key, (extra(key) as? String)?.takeIf { it.isNotBlank() && it.length <= 160 })
            }
            fun result(
                outcome: TencentCarOutcome,
                reason: String,
                destination: TencentDestination? = null,
            ) = TencentCarPacket(
                type, outcome, reason, TencentCarBroadcast(type, data, outcome, destination),
            )
            when (type) {
                2000 -> {
                    val subtype = integer(extra("TYPE"))
                        ?: return result(TencentCarOutcome.INCOMPLETE, "subtype_missing")
                    add("TYPE", subtype)
                    // TYPE=5（ROUTE_PLAN_SUCCESS）带 TAG：形如「大众常走;备选二;备选三;」，
                    // 是**路线备选名**。实测 2026-11-20 路测确认，可判断"是否在挑备选路线"。
                    if (subtype == 5) texts("TAG")
                    if (subtype == 12) {
                        // 实测 268 组同秒比对：这两个字段与 2002 的 dist_to_dest/time_to_dest
                        // **Δ=0ms 完全一致**，单位是秒（不是分钟）。保留是为了原始日志可核对，
                        // 下游判读只用 2002（见 TencentCarDiagnostics 的 route facts）。
                        measures("RemainDistance", "RemainTime")
                        if ("RemainDistance" !in data && "RemainTime" !in data) {
                            return result(TencentCarOutcome.INCOMPLETE, "guidance_fields_missing")
                        }
                    }
                    // 6/22 是「导航开始」，腾讯在这两帧里回吐目的地经纬度与名称。
                    // 只有它们解析；2/7/23/26 是结束事件，带 Dest* 也不采信。
                    if (subtype in TencentDestinations.DESTINATION_SUBTYPES) {
                        val destination = TencentDestinations.parse(extra)
                            ?: return result(TencentCarOutcome.ACCEPTED, "destination_missing")
                        return result(TencentCarOutcome.ACCEPTED, "accepted", destination)
                    }
                    return result(TencentCarOutcome.ACCEPTED, "accepted")
                }
                2001 -> {
                    val show = extra("rg_on_lane_line_show") as? Boolean
                        ?: return result(TencentCarOutcome.INCOMPLETE, "show_flag_missing")
                    add("rg_on_lane_line_show", show)
                    if (!show) return result(TencentCarOutcome.RETRACTED, "lane_hidden")
                    val keys = listOf("arrow", "flag", "property").map { "rg_on_lane_lines_$it" }
                    val codes = keys.map { extra(it) as? String }
                    val count = codes.first()?.length
                    if (count == null || count !in 1..32 || codes.any { it == null || it.length != count }) {
                        return result(TencentCarOutcome.INCOMPLETE, "lane_group_malformed")
                    }
                    keys.zip(codes).forEach { (key, value) -> add(key, value) }
                    add("lane_display_count", count)
                    return result(TencentCarOutcome.ACCEPTED, "accepted")
                }
                2002 -> {
                    add("rg_on_direction", integer(extra("rg_on_direction")))
                    /*
                     * 刻意**不解析** `rg_on_start_distance`：实测 270/270 帧恒等于
                     * `rg_on_distance`（腾讯把同一个值写了两遍），留着只会让面板多一行噪声。
                     */
                    measures(
                        "rg_on_distance", "rg_on_dist_to_dest", "rg_on_time_to_dest",
                        "rg_on_total_distance", "rg_on_total_time", "rg_on_current_road_limit",
                        "rg_on_current_speed", "rg_on_remain_traffic_light", "rg_on_remain_high_way_service",
                    )
                    texts("rg_on_current_road_name", "rg_on_next_road_name")
                    add("rg_on_over_speed", extra("rg_on_over_speed") as? Boolean)
                    if (data.isEmpty()) return result(TencentCarOutcome.INCOMPLETE, "payload_empty")
                    return result(TencentCarOutcome.ACCEPTED, "accepted")
                }
                2003 -> return result(TencentCarOutcome.UNSUPPORTED, "no_verified_payload")
                2004 -> {
                    val active = extra("rg_on_speed_zone_camera") as? Boolean
                        ?: return result(TencentCarOutcome.INCOMPLETE, "active_flag_missing")
                    add("rg_on_speed_zone_camera", active)
                    if (!active) return result(TencentCarOutcome.RETRACTED, "speed_zone_exit")
                    measures(
                        "rg_on_speed_zone_camera_speed", "rg_on_speed_zone_camera_avg_speed",
                        "rg_on_speed_zone_camera_remain_dist",
                    )
                    if (data.size <= 1) return result(TencentCarOutcome.INCOMPLETE, "zone_measures_missing")
                    return result(TencentCarOutcome.ACCEPTED, "accepted")
                }
                2005 -> {
                    val active = extra("rg_on_high_way") as? Boolean
                        ?: return result(TencentCarOutcome.INCOMPLETE, "active_flag_missing")
                    add("rg_on_high_way", active)
                    if (!active) return result(TencentCarOutcome.RETRACTED, "high_way_exit")
                    texts("rg_on_high_way_next_name", "rg_on_high_way_next_next_name")
                    measures(
                        "rg_on_high_way_next_dist", "rg_on_high_way_next_type",
                        "rg_on_high_way_next_next_dist", "rg_on_high_way_next_next_type",
                    )
                    if (data.size <= 1) return result(TencentCarOutcome.INCOMPLETE, "high_way_fields_missing")
                    return result(TencentCarOutcome.ACCEPTED, "accepted")
                }
                else -> return TencentCarPacket(type, TencentCarOutcome.UNSUPPORTED, "unregistered_type", null)
            }
        }

        /** 本版本已识别的类型；其余码只统计，不解析 */
        val KNOWN_TYPES = setOf(2000, 2001, 2002, 2003, 2004, 2005)

        private fun integer(value: Any?): Int? = when (value) {
            is Int -> value
            is String -> value.takeIf { it.length <= 11 }?.toIntOrNull()
            else -> null
        }
    }
}
