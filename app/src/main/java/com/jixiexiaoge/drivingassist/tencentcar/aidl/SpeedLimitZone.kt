package com.jixiexiaoge.drivingassist.tencentcar.aidl

/**
 * `SpeedLimitZoneInfoModel`（push8）解析 —— **区间测速观察值**。
 *
 * 这个 model 只有 4 个字段（`SpeedLimitZoneInfoModel.java:8-11` + 真机 192 帧验证）：
 * `averageSpeedKmph / averageSpeedStatus / remainLength / speedLimit`。
 *
 * 必须明确的边界：
 * - **没有** `sectionId` / `blockType`。所以绝不能写 `nSdiSection` / `nSdiBlockType`；
 *   之前那份建议里的示例代码就是照字段名猜的，照抄会产出永不匹配的 ID。
 * - `averageSpeedStatus` 实测恒为 0（192/192），取值域未核准 → 只保留原码，不做语义映射。
 * - 车端 SDI 是否接受"区间限速"语义未核准 → 本轮只进 `observations`（观察区），
 *   **不进控车主链**，也不发独立 SDI 流。
 */
internal object SpeedLimitZone {

    /** 一次区间测速观测。字段可空：任一缺失只是少一路观察，不代表整帧无效。 */
    data class Obs(
        /** 该路段限速（km/h）；实测 80 */
        val speedLimitKph: Int?,
        /** 本区间平均车速（km/h）；实测 51~54，随行驶变化 */
        val averageSpeedKph: Int?,
        /** 距区间终点剩余（m）；实测 1640 递减到 0 */
        val remainLengthM: Int?,
        /** 区间状态原码；**语义未核准**（实测恒 0） */
        val averageStatus: Int?,
    ) {
        val hasAny: Boolean
            get() = speedLimitKph != null || averageSpeedKph != null || remainLengthM != null
    }

    /**
     * 解析一帧。整帧里没有任何可用值就返回 null（不要产出一个全空对象去污染观察区）。
     *
     * 范围校验是保守的：限速 1..250、平均车速 0..250、剩余长度 0..200000。
     * 超范围一律当"没有这个值"，而不是夹紧 —— 夹紧会把脏值变成看似合理的数。
     */
    fun of(json: String): Obs? {
        if (json.isBlank()) return null
        val obj = AidlJson.parse(json) as? Map<*, *> ?: return null
        val limit = (obj["speedLimit"] as? Number)?.toInt()?.takeIf { it in 1..250 }
        val avg = (obj["averageSpeedKmph"] as? Number)?.toInt()?.takeIf { it in 0..250 }
        val remain = (obj["remainLength"] as? Number)?.toInt()?.takeIf { it in 0..200_000 }
        val status = (obj["averageSpeedStatus"] as? Number)?.toInt()?.takeIf { it in 0..99 }
        val obs = Obs(limit, avg, remain, status)
        return obs.takeIf { it.hasAny }
    }
}

/**
 * Hub 侧的区间测速帧：原文 + **原始接收时刻** + 连接代次。
 *
 * 为什么要连时刻一起给：Bridge 消费它的时刻可能是几十毫秒甚至几百毫秒后
 * （轮询节奏），若用"消费时刻"当接收时刻，重算边界附近的旧帧会被误判成新路线的
 * "新鲜观察"。归属必须按原始时刻算。
 */
internal data class ZoneFrame(
    val json: String,
    val seq: Long,
    /** Hub 收到该帧的单调时刻 */
    val receivedMonoMs: Long,
    /** Hub 的连接代次（重连前的帧不属于当前连接） */
    val generation: Long,
)
