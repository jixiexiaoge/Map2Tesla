package com.jixiexiaoge.drivingassist.tencentcar

/**
 * 偏航事件「要不要喂给 tracker」的判定（纯逻辑，可单测）。
 *
 * 抽出来的原因：这段判定 2026-11-24 被发现连着三个真 bug，
 * 而它们都只在"重连 / 重算 / 轮询时序"这些组合下出现，靠人眼看不出来：
 *
 * 1. **代次比错对象**：事件带的是 Hub 的连接代次，却拿去和 Bridge 自己的启动代次比。
 *    两个是独立计数器 —— AIDL 一重连，Hub 递增而 Bridge 不变，此后所有偏航被静默丢弃。
 *    现在要求 `eventGeneration == hubGeneration`。
 * 2. **重连后序号撞车**：Hub 重连后 seq 从 1 重来，Bridge 的 `lastSeq` 还停在旧值，
 *    新事件会被当成"重复"丢掉。所以连接代次一变，`lastSeq` 必须先归零。
 * 3. **开始事件被重算边界吃掉**：实测顺序是"偏航开始 → 664ms 后重算成功 → 164ms 后轮询"，
 *    轮询时边界已推进，按边界判就把开始事件当旧路线丢掉，off_route 永远发不出去。
 *    所以**事件驱动**的投递不做边界判断（它按定义就是当前路线的事件）；
 *    只有**补投**（轮询读到历史状态）才判边界。
 */
internal object YawFeed {

    enum class Verdict {
        /** 写入 tracker */
        FEED,

        /** 同一事件重复投递 */
        DUPLICATE,

        /** 不是当前连接的事件（上一个 AIDL 会话遗留） */
        FOREIGN_GENERATION,

        /** 不是导航态：写进去只会多一条要清的账 */
        NOT_NAVIGATING,

        /** 补投的历史事件早于当前路线边界 → 属于旧路线 */
        BEFORE_BOUNDARY,

        /** ERROR/INVALID：没有明确状态，不该走到这里 */
        NOT_DECISIVE,
    }

    fun decide(
        eventSeq: Long,
        lastSeq: Long,
        eventGeneration: Long,
        lastEventGeneration: Long,
        hubGeneration: Long,
        active: Boolean?,
        navigating: Boolean,
        fromCallback: Boolean,
        eventMonoMs: Long,
        routeBoundaryMonoMs: Long,
    ): Verdict {
        // 代次先判：别的连接的序号和当前连接不可比
        if (eventGeneration != hubGeneration) return Verdict.FOREIGN_GENERATION
        // 换过连接（或从未见过）→ 序号空间重置，不能拿旧 lastSeq 判重
        val effectiveLast = if (eventGeneration == lastEventGeneration) lastSeq else 0L
        if (eventSeq <= effectiveLast) return Verdict.DUPLICATE
        if (active == null) return Verdict.NOT_DECISIVE
        if (!navigating) return Verdict.NOT_NAVIGATING
        // 只有补投才判边界：即时回调是"正在发生"，判边界会把真实事件丢掉
        if (!fromCallback && eventMonoMs < routeBoundaryMonoMs) return Verdict.BEFORE_BOUNDARY
        return Verdict.FEED
    }
}
