package com.jixiexiaoge.drivingassist.tencentcar

/**
 * 一趟行程的**显式阶段**（12.0.0-rc.15）。
 *
 * 为什么需要它：以前只有零散的 `TYPE`、`total_distance`、`isNavigating`，
 * 于是「到达后仍在推 2002」被当成「还在导航」，面板会把巡航阶段的虚拟距离
 * （速度 0、距终点 328→163 缓慢递减）当剩余里程显示。
 *
 * 依据 2026-11-20 的两份真机日志：
 * - 导航开始只有一次 `2000/6`；到达是 `26`，随后 `7`（会重复两次）；
 * - 到达后 25 秒完全静默，然后 `20`（巡航开始）→ `21`（巡航结束）；
 * - 巡航期间 `2002` 仍以 1 Hz 推送，但 `total_distance=0`。
 */
internal enum class TencentNavPhase(val wire: String, val label: String) {
    IDLE("idle", "未开始"),
    PLANNING("planning", "路线规划"),
    MULTI_ROUTE("multi_route", "多方案选择"),
    NAVIGATING("navigating", "导航中"),
    ARRIVED("arrived", "已到达"),
    CRUISE("cruise", "巡航中"),
    ENDED("ended", "已结束"),
    ;

    /** 只有这个阶段的距离/ETA 才是"到终点"的真实值 */
    val routeActive: Boolean get() = this == NAVIGATING
}

/**
 * `2000` 子类型 → 阶段的迁移规则（纯函数，便于用日志回放做单测）。
 *
 * 三条约定：
 * 1. **事件优先**：`26/7/20/21` 一到就切阶段，不等 TTL、不看距离；
 * 2. **幂等**：重复的 `7`（到达时发两次）、重复的 `21` 不产生新迁移；
 * 3. **不猜**：未识别的子类型返回 null，阶段保持不动。
 */
internal object TencentNavPhaseMachine {
    const val ROUTE_PLAN_SUCCESS = 5
    const val MULTI_ROUTE_START = 10
    const val MULTI_ROUTE_END = 11
    const val ROUTE_BEGIN = 6
    const val SIMULATE_BEGIN = 22
    const val ARRIVE_DEST = 26
    const val ROUTE_END = 7
    const val CRUISE_START = 20
    const val CRUISE_END = 21

    /** 返回新阶段；null 表示这条事件不改变阶段（含重复事件） */
    fun next(current: TencentNavPhase, type: Int?, subtype: Int?): TencentNavPhase? {
        if (type != 2000 || subtype == null) return null
        val target = when (subtype) {
            ROUTE_PLAN_SUCCESS -> TencentNavPhase.PLANNING
            MULTI_ROUTE_START -> TencentNavPhase.MULTI_ROUTE
            MULTI_ROUTE_END -> TencentNavPhase.PLANNING
            ROUTE_BEGIN, SIMULATE_BEGIN -> TencentNavPhase.NAVIGATING
            ARRIVE_DEST -> TencentNavPhase.ARRIVED
            ROUTE_END -> TencentNavPhase.ENDED
            CRUISE_START -> TencentNavPhase.CRUISE
            CRUISE_END -> TencentNavPhase.ENDED
            else -> null
        } ?: return null
        return target.takeIf { it != current }
    }

    /**
     * 当前是否有"到终点"的路线。
     *
     * **双条件**：阶段必须是 [TencentNavPhase.NAVIGATING]，且 `total_distance != 0`。
     * 只看 `total==0` 会误判（未知/缺字段时也可能是 0），只看阶段又会漏掉
     * "到达那一秒 total 已归零"的一帧。两个条件同时成立才算"无路线"。
     */
    fun routeActive(phase: TencentNavPhase, totalDistanceM: Int?): Boolean =
        phase == TencentNavPhase.NAVIGATING && (totalDistanceM == null || totalDistanceM > 0)

    /** `rg_on_direction = 87`：终点段/内部道路的特殊值，不是常规转向码 */
    const val DIRECTION_ARRIVAL = 87
}
