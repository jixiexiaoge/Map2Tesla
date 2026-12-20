package com.jixiexiaoge.drivingassist.tencentcar

import com.jixiexiaoge.drivingassist.navigation.CoordinateConverter

/**
 * 腾讯车机版广播里的**目的地**（12.0.0-rc.11）。
 *
 * 为什么需要它：`1004`（回家/去公司）只是**下发**指令，腾讯执行后会在
 * `2000 / TYPE=6`（ROUTE_GUIDE_BEGIN）或 `2000 / TYPE=22`（SIMULATE_NAVI_START）
 * 里把目的地回吐一次。以前 App 只认 TYPE、把这两个子类型当「导航边界」清空，
 * 结果腾讯模式下 `goalPosX/Y`、`szGoalName` 一直是空的 —— 6 号格（目的地）
 * 只能提示「还没有可用的目的地」，而高德模式因为有 `endPOI*` 广播是好的。
 *
 * 坐标系：腾讯地图（国内）用的是 GCJ-02，而 `CarrotManFields` 里存的、
 * 7000 目的地接口要的都是 WGS-84（高德那条链也是 `gcj02ToWgs84` 之后再存）。
 * 这里保持同一口径转换一次，[gcjLat]/[gcjLon] 只留给日志核对，不参与下发。
 */
internal data class TencentDestination(
    /** 广播里的目的地名称，可能为空串（腾讯不给名字时由上层兜个占位） */
    val name: String,
    /** WGS-84 纬度：与 `CarrotManFields.goalPosY` 同口径 */
    val wgsLat: Double,
    /** WGS-84 经度：与 `CarrotManFields.goalPosX` 同口径 */
    val wgsLon: Double,
    /** 广播原值（GCJ-02），只用于日志核对 */
    val gcjLat: Double,
    val gcjLon: Double,
)

/**
 * `2000` 子类型与目的地字段的解析规则。
 *
 * 只认 `6 / 22` 两个「导航开始」子类型；其余子类型即使带了 `Dest*` 也不采信
 * （`2 / 7 / 23 / 26` 是结束事件，带目的地反而是脏数据）。
 */
internal object TencentDestinations {
    /** ROUTE_GUIDE_BEGIN：导航开始，带目的地经纬度 */
    const val ROUTE_BEGIN = 6

    /** SIMULATE_NAVI_START：模拟导航开始，同样带目的地经纬度 */
    const val SIMULATE_BEGIN = 22

    /** 导航结束类子类型：目的地必须跟着撤销，不能留到下一次导航 */
    val END_SUBTYPES = setOf(2, 7, 23, 26)

    /** 只有这两个子类型才解析目的地 */
    val DESTINATION_SUBTYPES = setOf(ROUTE_BEGIN, SIMULATE_BEGIN)

    /**
     * 从广播 extras 里取目的地；缺任何一个必需字段就返回 null（不拿 0 兜底）。
     *
     * `DestName` 允许为空：有些目的地（家/公司）腾讯只给坐标。
     */
    @Suppress("ReturnCount")
    fun parse(extra: (String) -> Any?): TencentDestination? {
        val lat = number(extra("DestLAT")) ?: return null
        val lon = number(extra("DestLNG")) ?: return null
        if (!lat.isFinite() || !lon.isFinite()) return null
        // 全 0 是「没设置」的常见占位，不是几内亚湾
        if (lat == 0.0 && lon == 0.0) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        val (wgsLat, wgsLon) = CoordinateConverter.gcj02ToWgs84(lat, lon)
        if (!wgsLat.isFinite() || !wgsLon.isFinite()) return null
        val name = (extra("DestName") as? String)?.trim()?.take(MAX_NAME_LENGTH).orEmpty()
        return TencentDestination(name, wgsLat, wgsLon, lat, lon)
    }

    private fun number(value: Any?): Double? = when (value) {
        is Double -> value
        is Float -> value.toDouble()
        is Number -> value.toDouble()
        is String -> value.takeIf { it.length <= 24 }?.toDoubleOrNull()
        else -> null
    }

    /** 名称只做展示与日志，长度上限与其它文本字段一致 */
    private const val MAX_NAME_LENGTH = 120
}
