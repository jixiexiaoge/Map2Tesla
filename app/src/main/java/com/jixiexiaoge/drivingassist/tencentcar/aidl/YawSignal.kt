package com.jixiexiaoge.drivingassist.tencentcar.aidl

/**
 * `YawEventModel`（push8 通道）的**偏航判定**。
 *
 * 为什么要单独一个纯对象：
 *
 * 1. `NaviSourceTracker.updateOffRoute()` 早已存在，但**全项目零调用** ——
 *    7714 的 `navigation_status.off_route` 因此永远是 null，车端一直在追赶旧路线。
 * 2. 语义必须按反编译常量走，不能按字段名猜：
 *    `TYPE_ERROR=1 / TYPE_START=2 / TYPE_END=3 / TYPE_INVALID=-1`（`YawEventModel.java:8-12`）。
 *
 * 真机证据（2026-11-23 17:57，`aidl-*.ndjson`）：
 * 12 帧 = 6 组 `2 → 3`，每组间隔约 1 秒；**每个 type=2 之后 465~726ms 必有一次
 * `RouteEventModel(isRouteSucc=true, resultCode=0)`**。这证明 type=2 确实是"偏航开始"
 * （它会触发重算），而不是某种姿态/弯道事件。
 *
 * 因此这里只做判定，不碰状态：
 * - `2` → 明确 `true`（偏航中）
 * - `3` → 明确 `false`（偏航结束）
 * - `1` / `-1` / 未知 → `null`：**不改状态**。把"识别失败"当成"已回路线"会把旧路线重新激活。
 */
internal object YawSignal {

    /** 识别失败：不改状态，只留原文 */
    const val TYPE_ERROR = 1

    /** 偏航开始（实测每次后面都紧跟一次成功重算） */
    const val TYPE_START = 2

    /** 偏航结束 */
    const val TYPE_END = 3

    /** 无效 */
    const val TYPE_INVALID = -1

    data class Verdict(
        /** 原始 eventType（原码保留，未知值也不丢） */
        val eventType: Int,
        /**
         * 归一后的状态：`true` 偏航中 / `false` 已结束 / `null` 本事件不足以判断。
         *
         * `null` 时调用方**必须**保持上一次真实状态，不能当成 false。
         */
        val active: Boolean?,
    ) {
        val decisive: Boolean get() = active != null
    }

    fun of(json: String): Verdict? {
        if (json.isBlank()) return null
        val obj = AidlJson.parse(json) as? Map<*, *> ?: return null
        // 严格取整：`"2"` 字符串不算（该 model 实测就是 JSON number）
        val eventType = (obj["eventType"] as? Number)?.toInt() ?: return null
        val active = when (eventType) {
            TYPE_START -> true
            TYPE_END -> false
            else -> null
        }
        return Verdict(eventType, active)
    }
}

/**
 * 一次偏航观测（Hub 产出，Bridge 消费）。
 *
 * 带 `seq` 是为了"同一事件不重复写入"：反复给 tracker 写同一个值会不断刷新接收时刻，
 * 等于用"还在读缓存"给偏航状态续期。
 */
internal data class YawObservation(
    /** `null` = 只收到过 ERROR/INVALID，从未拿到明确状态 */
    val active: Boolean?,
    val eventType: Int,
    /** 单调递增的事件序号（每个 YawEventModel 帧 +1） */
    val seq: Long,
    val receivedWallMs: Long,
    /** 接收的单调时刻：与路线边界比较只能用同源单调值 */
    val receivedMonoMs: Long,
    /** 收到该事件的连接代次（重连前的偏航不能用于新连接） */
    val generation: Long,
)
