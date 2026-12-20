package com.jixiexiaoge.drivingassist.tencentcar.logcat

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 采集任务所有权。
 *
 * 之前用 `pullScheduled: Boolean` 表示"任务是否已调度"，这是个**标志不是句柄**：
 * 重连预算耗尽时把它置 false，可原来的周期任务仍在调度器里跑；
 * 之后再 start() 又新建一条，于是一个线程里挂着两条重复任务（读次数翻倍）。
 *
 * 这里改成显式持有 [ScheduledFuture]，判断"任务是否还有效"看句柄本身
 * （未取消、未结束），创建/取消/替换全部在同一把锁里，避免
 * 「绑定回调」与「手动恢复」同时各建一条。
 *
 * 只用 JDK 并发原语，不碰 Android/Shizuku，便于单测直接驱动。
 */
internal class PullTaskOwner(
    private val pullThreadName: String,
    private val retryThreadName: String,
    private val onPull: () -> Unit,
    private val onRetry: () -> Unit,
) {
    private val lock = Any()
    private var scheduler: ScheduledExecutorService? = null
    private var pull: ScheduledFuture<*>? = null
    private var retry: ScheduledFuture<*>? = null

    /** 真实执行的轮数：验收要看"实际读取次数"，不能只看线程数。 */
    private val pullRuns = AtomicLong(0)
    private val retryRuns = AtomicLong(0)

    val pullExecutions: Long get() = pullRuns.get()
    val retryExecutions: Long get() = retryRuns.get()

    fun isPullAlive(): Boolean = synchronized(lock) { alive(pull) }

    fun isRetryAlive(): Boolean = synchronized(lock) { alive(retry) }

    /** 当前调度器是否还活着（只用于诊断输出）。 */
    fun hasExecutor(): Boolean = synchronized(lock) { scheduler?.isShutdown == false }

    /**
     * 保证只有一条读取任务。
     *
     * @return true = 本次真的新建了任务；false = 已有一条有效任务，直接复用
     */
    fun ensurePull(intervalMs: Long): Boolean = synchronized(lock) {
        if (alive(pull)) return false
        // 失效句柄（已取消/已结束）必须先清掉，否则下一轮判断会再次误判
        pull = null
        pull = executor(pullThreadName).scheduleWithFixedDelay(
            {
                pullRuns.incrementAndGet()
                // 单轮异常绝不能杀掉周期任务：否则一次 Binder 抖动就永久停采
                runCatching { onPull() }
            },
            0L,
            intervalMs,
            TimeUnit.MILLISECONDS,
        )
        true
    }

    /** @return true = 取消时任务确实还有效（已结束/已取消的不算） */
    fun cancelPull(): Boolean = synchronized(lock) {
        val f = pull ?: return false
        val wasAlive = !f.isDone && !f.isCancelled
        pull = null
        f.cancel(false)
        wasAlive
    }

    /** 授权/绑定重试任务：同一时刻也只允许一条。 */
    fun ensureRetry(intervalMs: Long): Boolean = synchronized(lock) {
        if (alive(retry)) return false
        retry = null
        retry = executor(retryThreadName).scheduleWithFixedDelay(
            {
                retryRuns.incrementAndGet()
                runCatching { onRetry() }
            },
            intervalMs,
            intervalMs,
            TimeUnit.MILLISECONDS,
        )
        true
    }

    fun cancelRetry(): Boolean = synchronized(lock) {
        val f = retry
        retry = null
        if (f == null) return false
        f.cancel(false)
        true
    }

    /**
     * 停止：取消两类任务并清掉调度器。
     *
     * **不等待线程结束**（[ScheduledExecutorService.shutdownNow] 只发中断不 join）：
     * 停止时正在执行的 Binder 读取不会立刻返回，它的结果由代次检查拒绝。
     */
    fun stopAll() = synchronized(lock) {
        pull?.cancel(false)
        retry?.cancel(false)
        pull = null
        retry = null
        scheduler?.shutdownNow()
        scheduler = null
    }

    private fun alive(f: ScheduledFuture<*>?): Boolean = f != null && !f.isCancelled && !f.isDone

    private fun executor(name: String): ScheduledExecutorService {
        scheduler?.takeIf { !it.isShutdown }?.let { return it }
        return Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, name).apply { isDaemon = true }
        }.also { scheduler = it }
    }
}

/**
 * 一轮读取的归属门。
 *
 * 规则只有一条：**本轮开始时取的 epoch 必须仍是当前 epoch**，才允许写回任何状态。
 * 成功、空结果、`ERROR:` 返回、抛异常四条路径都走同一个 [commit]，
 * 所以"旧一轮的异常"和"新一轮的错误"不会互相覆盖。
 *
 * 与调用方的缓冲区共用同一把 [lock]（传同一个对象进去），
 * 这样"切模式清空缓冲"和"旧轮写回"天然互斥，不需要第二把锁。
 */
internal class RoundGate(private val lock: Any = Any()) {
    private var epoch = 0L

    /** 使所有在途轮次失效，返回新代次。 */
    fun bump(): Long = synchronized(lock) {
        epoch += 1
        epoch
    }

    val current: Long get() = synchronized(lock) { epoch }

    /** 在锁内取本轮快照（代次 + 行数 + 过滤配置必须同一临界区）。 */
    fun <T> peek(block: (Long) -> T): T = synchronized(lock) { block(epoch) }

    /**
     * 代次递增 + 清理同一临界区完成：切模式/停止不能出现
     * "已新代次但缓冲还没清"的中间态，否则新一轮会把数据写进马上被清掉的缓冲。
     */
    fun <T> advance(block: () -> T): T = synchronized(lock) {
        epoch += 1
        block()
    }

    /** 本轮仍是当前代次才执行；返回 null 表示整轮作废。 */
    fun <T> commit(round: Long, block: () -> T): T? = synchronized(lock) {
        if (round == epoch) block() else null
    }
}

/** 一轮读取的上下文：一次取齐，后面所有判断都用它，避免中途被切模式换掉。 */
internal data class PullRound(
    val epoch: Long,
    val maxLines: Int,
    val tagFilter: String,
    val fullMode: Boolean,
)

/**
 * 一轮读取的全部可观测状态 + 归属规则。
 *
 * 从 [EngineLogcatCapture] 里抽出来的原因很实际：**这段逻辑必须在 JVM 单测里跑**。
 * 之前只有成功分支核对代次，异常分支直接写 lastError——切模式/停止后，
 * 在途旧轮抛的异常能污染新模式的状态。现在四条路径（成功 / 空 / `ERROR:` / 异常）
 * 都经 [success] / [failure]，代次不符就整轮丢弃：
 * 错误文案、成功时间、失败时间、计数、去重记忆、缓冲一个都不改。
 *
 * 不依赖 Android：过滤与落库通过 lambda 注入。
 */
internal class CaptureRoundState(private val lock: Any = Any()) {
    private val gate = RoundGate(lock)

    @Volatile var lastError = ""
        private set
    @Volatile var lastSuccessMs = 0L
        private set
    @Volatile var lastFailMs = 0L
        private set
    @Volatile var lastReadLines = 0
        private set
    @Volatile var lastNewLines = 0
        private set
    @Volatile var lastOverlapLines = 0
        private set
    @Volatile var lastReadMs = 0L
        private set
    @Volatile var lastTruncated = false
        private set
    @Volatile var anchorLost = 0L
        private set
    @Volatile var kwFiltered = 0L
        private set
    @Volatile var lastNewLineMs = 0L
        private set

    private var lastRawLine = ""
    private val recent = ArrayDeque<String>(RECENT_CAP)

    val epoch: Long get() = gate.current
    val recentSize: Int get() = synchronized(lock) { recent.size }

    /** 本轮快照：代次 + 行数 + 过滤配置同锁取得。 */
    fun begin(maxLines: Int, tagFilter: String, fullMode: Boolean): PullRound =
        synchronized(lock) { PullRound(gate.current, maxLines, tagFilter, fullMode) }

    /** 切模式/停止：代次递增与清理在同一临界区。 */
    fun <T> switch(block: () -> T): T = gate.advance(block)

    fun markError(epoch: Long, message: String) {
        gate.commit(epoch) { lastError = message }
    }

    /** 与「某一轮结果」无关的状态写入（例如重连失败），仍按当前代次过滤。 */
    fun markCurrentError(message: String) {
        gate.commit(gate.current) { lastError = message }
    }

    /** 清空错误（连接成功时用）。 */
    fun clearError() {
        gate.commit(gate.current) { lastError = "" }
    }

    /**
     * 成功 / 空结果统一落库。
     *
     * @param keep 正文关键字过滤（被滤掉的行仍进去重记忆）
     * @param sink 真正入库（脱敏后写缓冲）
     * @return false = 本轮已过期，整轮丢弃（一个字段都没写）
     */
    fun success(
        round: PullRound,
        lines: List<String>,
        truncated: Boolean,
        elapsedMs: Long,
        keep: (String) -> Boolean,
        sink: (List<String>) -> Unit,
    ): Boolean {
        val applied = gate.commit(round.epoch) {
            lastReadLines = lines.size
            lastTruncated = truncated
            lastReadMs = elapsedMs
            // 读到空也是"本轮读取成功"：源端安静不该被当成采集失败
            lastSuccessMs = System.currentTimeMillis()
            lastError = ""
            if (lines.isEmpty()) return@commit true

            // 全量模式下 -t 取的是缓冲末尾固定行数，两次拉取之间会有重叠；
            // 按原始行去重后再入库，避免 "beginning of main" 与静止态重复行灌满缓冲。
            val anchor = OverlapDedupe.trimAnchor(lines, lastRawLine, truncated)
            if (anchor.anchorLost) {
                // 锚点丢失：可能是日志爆发把上一行挤出窗口、缓冲被清、或源进程重启。
                // 无法证明连续，只能计数并如实标记，再退回文本去重。
                anchorLost += 1
            }
            val seen = if (recent.isEmpty()) emptySet() else recent.toHashSet()
            val fresh = OverlapDedupe.dropSeen(anchor.tail, seen)
            lastOverlapLines = anchor.overlap
            lastNewLines = fresh.size
            lastRawLine = lines.lastOrNull() ?: ""
            if (fresh.isEmpty()) return@commit true

            /*
             * 关键字过滤只影响"入库"，不影响去重窗口：被滤掉的行也要进 recent，
             * 否则下一轮它会被当成新行，白算一次过滤。
             */
            val kept = if (round.fullMode) fresh else fresh.filter { keep(it) }
            kwFiltered += (fresh.size - kept.size).toLong()
            val cap = OverlapDedupe.capacityFor(round.maxLines)
            for (line in fresh) {
                recent.addLast(line)
                while (recent.size > cap) recent.removeFirst()
            }
            if (kept.isEmpty()) return@commit true
            sink(kept)
            lastNewLineMs = System.currentTimeMillis()
            true
        }
        return applied == true
    }

    /**
     * 失败路径：只写错误与失败时刻，**绝不改**成功时间/去重记忆/缓冲。
     *
     * @return false = 本轮已过期，错误被丢弃（旧异常不能污染新模式）
     */
    fun failure(round: PullRound, message: String): Boolean {
        val applied = gate.commit(round.epoch) {
            lastError = message
            lastFailMs = System.currentTimeMillis()
            true
        }
        return applied == true
    }

    companion object {
        /** 与 EngineLogcatCapture.RECENT_CAP 同步 */
        const val RECENT_CAP = 400
    }
}


/**
 * 跨轮重叠去重（纯函数，便于单测）。
 *
 * `logcat -d -t N` 每次取缓冲末尾固定行数，两次拉取必然重叠；
 * 用"上一轮最后一行"做锚点切掉重叠段，锚点找不到时如实计数并退回文本去重。
 */
internal object OverlapDedupe {

    data class Anchor(val overlap: Int, val anchorLost: Boolean, val tail: List<String>)

    /**
     * @param truncated 本轮被截断时**不能**用锚点：截断后的列表已经不是完整窗口，
     * 锚点位置不能证明"其后全是新行"（以前这里会误删真实新行）。
     */
    fun trimAnchor(lines: List<String>, lastRawLine: String, truncated: Boolean): Anchor {
        if (truncated || lastRawLine.isEmpty()) return Anchor(0, false, lines)
        val idx = lines.lastIndexOf(lastRawLine)
        return if (idx >= 0) Anchor(idx + 1, false, lines.drop(idx + 1))
        else Anchor(0, true, lines)
    }

    /** 文本级兜底去重：同一行原文（含时间戳）再次出现就是重复读取。 */
    fun dropSeen(lines: List<String>, seen: Set<String>): List<String> =
        if (lines.isEmpty() || seen.isEmpty()) lines else lines.filterNot { it in seen }

    /**
     * 去重记忆容量必须覆盖**实际读取窗口**：窗口 1200 行而记忆只有 400 行时，
     * 重叠部分的老行退出记忆集后会被当成新行重复入库。取窗口 3 倍并保持有界。
     */
    fun capacityFor(maxLines: Int): Int = maxOf(600, maxLines * 3)
}
