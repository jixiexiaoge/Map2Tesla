package com.jixiexiaoge.drivingassist.tencentcar.aidl

/**
 * 偏航状态机（纯逻辑，可单测）。
 *
 * 关键约束（2026-11-24 复核后修正）：
 *
 * 1. **ERROR / INVALID 不得推进"明确状态"的时间与序号**。
 *    旧实现只要收到 YawEventModel 就 `yawSeq++ / yawAtMs=now`，但 `yawActive` 保持旧值 ——
 *    Bridge 看到"新序号 + 旧值"，会把几分钟前的偏航当成刚发生的重新写一遍，
 *    等于用一次识别失败给偏航续命。这里改成：非明确事件只进诊断槽。
 *
 * 2. **状态与时间同源**。`active` / `atMs` / `seq` 只在明确事件上一起推进，
 *    所以"有状态"必然意味着"这个状态有可信的发生时刻"。
 *
 * 3. 诊断槽单独记最后一次错误事件（页面/8088 要看"是不是一直在识别失败"），
 *    但它不参与任何控制语义。
 */
internal class YawTracker {

    private var active: Boolean? = null
    private var eventType: Int = 0
    private var atMs: Long = 0
    private var monoMs: Long = 0
    private var seq: Long = 0
    private var generation: Long = 0

    /** 最近一次 ERROR/INVALID（诊断用） */
    private var errorType: Int = 0
    private var errorAtMs: Long = 0

    /**
     * 吃一个事件。
     *
     * @return 明确事件（START/END）返回最新观测；ERROR/INVALID 返回 null（状态没变）。
     */
    @Synchronized
    fun onEvent(verdict: YawSignal.Verdict, wallMs: Long, monoMs: Long, generation: Long): YawObservation? {
        val decided = verdict.active
        if (decided == null) {
            // 识别失败：只更新诊断槽，**不动** 明确状态的 seq/时间
            errorType = verdict.eventType
            errorAtMs = wallMs
            return null
        }
        seq += 1
        active = decided
        eventType = verdict.eventType
        atMs = wallMs
        this.monoMs = monoMs
        this.generation = generation
        return observation()
    }

    @Synchronized
    fun observation(): YawObservation? =
        if (seq <= 0) null
        else YawObservation(
            active = active,
            eventType = eventType,
            seq = seq,
            receivedWallMs = atMs,
            receivedMonoMs = monoMs,
            generation = generation,
        )

    /** 最后一次识别失败的类型与时刻（wall）；0 = 没发生过。 */
    @Synchronized
    fun lastError(): Pair<Int, Long> = errorType to errorAtMs

    @Synchronized
    fun reset() {
        active = null
        eventType = 0
        atMs = 0
        monoMs = 0
        seq = 0
        generation = 0
        errorType = 0
        errorAtMs = 0
    }
}
