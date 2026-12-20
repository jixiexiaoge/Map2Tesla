package com.jixiexiaoge.drivingassist.tencentcar

/**
 * 腾讯侧的**标准化只读快照**，供 7714 映射看板使用。
 *
 * 为什么需要它：映射页曾经自己再从 `hub.snapshotJson()` 里解析一遍速度、转向码、
 * 坐标和导航状态，于是出现「业务已经发出右转，看板却说所有方向都没标定」。
 * 这里把 [TencentNaviAdapter] 已经做过的单位/坐标/枚举归一，以及
 * [TencentNaviBridge.evaluate] 已经做过的准入判断，一次性暴露出来。
 *
 * 硬边界：
 * - 只读：构造它不触发轮询、不改 tracker、不发送任何东西；
 * - 每个字段组带**自己的**年龄，过期与否由看板按组判断，不再全表套一个阈值；
 * - `null` 永远是"未知"，不是 0，也不是"沿用上一次"。
 */
internal enum class NavPhase(val code: String, val label: String) {
    NAVIGATING("navigating", "导航中"),
    PLANNING("planning", "规划中"),
    CRUISING("cruising", "巡航"),
    UNKNOWN("unknown", "未知"),
    ;

    companion object {
        /** 与 [TencentNaviAdapter] 的状态码口径保持一致：1 导航、0 规划、3 巡航、其它未知。 */
        fun of(rawState: Int?): NavPhase = when (rawState) {
            1 -> NAVIGATING
            0 -> PLANNING
            3 -> CRUISING
            else -> UNKNOWN
        }
    }
}

/** 广播 2002 的候选（只读暴露，便于页面显示"广播到底有没有值"）。 */
internal data class BroadcastCandidate(
    val directionRaw: Int?,
    val directionMapped: Int?,
    val distanceM: Int?,
    val remainDistanceM: Int?,
    val remainTimeSec: Int?,
    val roadLimitKph: Int?,
    val roadName: String?,
    val nextRoadName: String?,
    val ageMs: Long,
) {
    val anyValue: Boolean
        get() = directionRaw != null || distanceM != null || remainDistanceM != null ||
            remainTimeSec != null || roadLimitKph != null || roadName != null
}

internal data class TencentMappingInput(
    val connected: Boolean,
    val connectionGeneration: Long,
    val routeGeneration: Long,
    /** **本拍**读到的原始状态码；-1/缺省 = 读取失败或未知 */
    val navStateRaw: Int?,
    /** 最后一次**已知**状态（不含 -1）；仅用于诊断"停导后还在报旧状态" */
    val lastKnownStateRaw: Int? = null,
    val navPhase: NavPhase,
    /** Bridge 的发布判定（`ok` / `degraded` / `withdrawn`）与其原因码 */
    val verdict: String,
    val verdictReason: String,
    val positionUsable: Boolean,
    val positionReason: String,
    val guidanceUsable: Boolean,
    val guidanceReason: String,
    val actionReason: String,
    // ---- 定位（原始 = 腾讯给的原样；标准 = 适配器转换后的 WGS84）----
    val latRaw: Double?,
    val lonRaw: Double?,
    val latWgs: Double?,
    val lonWgs: Double?,
    val headingDeg: Double?,
    /** 48 的车头朝向（双轨对照） */
    val heading48Deg: Double? = null,
    /** code65 的导航方向（双轨对照；语义未标定，默认不采用） */
    val naviDirection65Deg: Double? = null,
    /** 本拍 heading 实际采用哪一路：`aidl-48` / `aidl-65` */
    val headingSource: String = "aidl-48",
    /** 导航参考速度，**已是 km/h**（48 的 speed 实测就是 km/h） */
    val speedKph: Double?,
    /** 定位读取年龄（单调），-1 = 从未取到 */
    val locationAgeMs: Long,
    /** 上游定位时间的年龄（墙钟），-1 = 源没给时间 */
    val locationSourceAgeMs: Long,
    // ---- 当前引导 ----
    val guideStatus: GuideStatus,
    val guideConflict: Boolean,
    val rawTurnCode: Int?,
    /** Carrot 转向码（已按来源各自的码表映射）；null 且 raw 非空 = 该码未标定 */
    val turnCode: Int?,
    /**
     * `turnCode` 取自哪一路：`broadcast` / `aidl` / `broadcast-arrival`。
     *
     * 2026-11-25 起广播为主、AIDL 辅助，看板必须显示来源 ——
     * 否则两边码不一致时无法判断"业务到底用了谁"。
     */
    val turnSource: String = "aidl",
    val turnDistanceM: Int?,
    val currentRoadName: String?,
    val nextRoadName: String?,
    val remainDistanceM: Int?,
    val remainTimeSec: Int?,
    val roadLimitKph: Int?,
    val guideAgeMs: Long,
    val guideSource: String,
    val matchedLinkId: Long?,
    /** code4 `roadClass` 原码（与 Carrot roadcate 不同码域，仅诊断） */
    val roadClassRaw: Int? = null,
    // ---- 车道组（当前有效的那一组，过期即为 null）----
    val laneCount: Int?,
    val laneRecommended: List<Int>,
    val laneEventAgeMs: Long,
    /** 引导边界：早于它的引导属于旧路线 */
    val guideBoundaryMonoMs: Long,
    /** 本拍读取的单调时刻（不是墙钟；跨源比较只能用同源的单调值） */
    val receivedMonoMs: Long,
    /** 整包年龄 = 现在 - 本次读取（单调差）；-1 = 从未读取 */
    val pollAgeMs: Long,
    // ---- 广播备用 ----
    val broadcast: BroadcastCandidate?,
    /**
     * 未标定转向码的跨拍聚合（原码 / 次数 / 最近距离与路名）。
     *
     * 只用于"补码表"：出现次数多、离路口近的码优先标定；它不参与任何发送决策。
     */
    val unknownTurns: List<UnknownTurn> = emptyList(),
    /** 车道诊断对照（AIDL 结构 vs 日志数量/自车位置） */
    val laneDiag: LaneDiag = LaneDiag(),
    /** 电子眼 type 频次（log camera），用于标定 type→nSdiType */
    val cameraTypes: List<CameraTypeCount> = emptyList(),
) {
    data class LaneDiag(
        /** AIDL 车道组长度（事件） */
        val aidlCount: Int = 0,
        /** 日志 dumpLaneSummary.laneCount */
        val logCount: Int = 0,
        /** 日志 laneNum（1-based） */
        val logCurrent: Int = -1,
        /** 当前是否构成可见车道图 */
        val visible: Boolean = false,
        /** 日志与 AIDL 数量是否一致；null = 只有一边有 */
        val countAgrees: Boolean? = null,
    )

    data class CameraTypeCount(val type: Int, val count: Int)
    data class UnknownTurn(
        val rawCode: Int,
        val count: Int,
        val lastDistanceM: Int?,
        val lastRoadName: String?,
        val ageMs: Long,
    )
    /** 引导是否属于"有可用事实"：与业务层 guidanceUsable 同义，页面直接读，别自己再算。 */
    fun guideAvailable(): Boolean = guideStatus == GuideStatus.AVAILABLE
}
