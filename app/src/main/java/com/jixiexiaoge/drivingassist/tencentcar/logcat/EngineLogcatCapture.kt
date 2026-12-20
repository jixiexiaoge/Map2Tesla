package com.jixiexiaoge.drivingassist.tencentcar.logcat

import android.content.Context
import android.util.Log
import com.navipilot.amap2tesla.privileged.IPrivilegedLogcatService
import com.navipilot.amap2tesla.privileged.PrivilegedBridge
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 引擎 logcat 采集器（app 主进程）。
 *
 * 通过内置常驻特权守护进程（[PrivilegedBridge]）以 shell 权限读 logcat，
 * 定时有界拉取并把解析结果写入 [EngineLogStore]。
 *
 * 与投屏链路**完全独立**：不同 AIDL 接口，不依赖投屏是否运行，
 * 也不改动任何现有服务；任一环节失败只影响观测。
 *
 * 三块职责分开（之前混在一起，出过两类事故）：
 * - **任务所有权** [PullTaskOwner]：句柄而非布尔，保证任何路径下只有一条读取任务；
 * - **一轮的归属** [CaptureRoundState]：代次不符的结果/异常一律丢弃；
 * - **连接与重试**：本类的 start / retryTick / maybeRebind。
 */
internal class EngineLogcatCapture(private val context: Context) {
    val store = EngineLogStore()

    @Volatile private var service: IPrivilegedLogcatService? = null
    @Volatile private var bound = false

    /** 保护"代次 + 配置 + 去重队列 + 写库"三者的一致性；Binder 读取不持此锁 */
    private val stateLock = Any()
    private val rounds = CaptureRoundState(stateLock)

    @Volatile private var enabled = false
    private val running = AtomicBoolean(false)
    /** 读取/重试任务的真实句柄（不是布尔标志，见 [PullTaskOwner]）。 */
    private val tasks = PullTaskOwner(
        pullThreadName = "engine-logcat",
        retryThreadName = "engine-logcat-retry",
        onPull = { pullOnce() },
        onRetry = { retryTick() },
    )

    /** tag 白名单：只拉引擎层与定位相关，避免 400+ 行/秒刷屏。全量模式下为空串。 */
    @Volatile var tagFilter: String = DEFAULT_TAGS
    /** 每次最多拉多少行。 */
    @Volatile var maxLines: Int = WHITELIST_MAX_LINES
    /** true = 不按 tag 过滤，抓全部 logcat（等价于电脑 adb 能看到的全部内容）。 */
    @Volatile var fullMode: Boolean = false
        private set

    @Volatile private var retryAttempts = 0
    /** 掉线重连：上次尝试时刻（单调）与累计次数 */
    @Volatile private var lastRebindMonoMs = 0L
    @Volatile private var rebindAttempts = 0

    /** 探测内置守护进程是否可用且已授权。 */
    fun probe(): Probe = try {
        val status = PrivilegedBridge.probe(context)
        Probe(
            shizukuRunning = status.ready,
            authorized = status.authorized,
            uid = status.uid,
            backend = status.backend,
        )
    } catch (t: Throwable) {
        Probe(false, false, -1, t.javaClass.simpleName)
    }

    private fun bindPrivileged(p: Probe) {
        val binders = PrivilegedBridge.acquireDaemonBinders(context)
            ?: throw IllegalStateException("内置特权守护进程未响应")
        bound = true
        service = binders.logcat
        rounds.clearError()
        rebindAttempts = 0
        retryAttempts = 0
        tasks.cancelRetry()
        if (enabled) ensurePullScheduler()
        Log.i(TAG, "logcat 特权服务已连接（内置守护进程 pid=${binders.pid}）")
    }

    /**
     * 切换白名单 / 全量模式。
     * 特权层 readLogcat 在 tagFilter 为空时不加 -s，因此全量不需要改 AIDL 或特权进程。
     * 切换会清空缓冲，避免两种口径的数据混在同一份 NDJSON 里（切换前请先下载）。
     */
    fun setMode(full: Boolean) {
        if (fullMode == full) return
        // 代次 +1 与清缓冲在同一临界区：不能出现"已新代次、缓冲还没清"的中间态
        rounds.switch {
            fullMode = full
            tagFilter = if (full) "" else DEFAULT_TAGS
            maxLines = if (full) FULL_MAX_LINES else WHITELIST_MAX_LINES
            store.clear()
            Log.i(TAG, "采集模式切换: ${if (full) "全量" else "白名单"}, maxLines=$maxLines")
        }
    }

    /**
     * 唯一的读取调度入口。
     *
     * 幂等性由 [PullTaskOwner] 的句柄判断保证，而不是一个布尔标志：
     * 重复收到绑定回调、多次 start()、耗尽后恢复，都只会有**一条**有效任务。
     */
    private fun ensurePullScheduler() {
        // 已停止（重试/重连耗尽、显式 stop）时到达的绑定回调不能复活读取任务
        if (!enabled) return
        if (tasks.ensurePull(PULL_INTERVAL_MS)) {
            Log.i(TAG, "读取任务已调度（${PULL_INTERVAL_MS}ms 一次）")
        }
    }

    /** 采集器是否还能被再次启动（重试耗尽/停止后允许）。 */
    fun canRestart(): Boolean = !running.get() || !enabled

    fun start() {
        if (!running.compareAndSet(false, true)) {
            // 已经在跑：仍要确认读取任务真的存在（可能刚被耗尽/取消掉）
            if (enabled) ensurePullScheduler()
            return
        }
        enabled = true
        // 新一轮启动重置重连预算，否则"预算用尽"会永久卡死本实例
        rebindAttempts = 0
        // 采集会话推进：上一轮读到的候选不能和新一轮的候选混在一起比较（见 EngineLogStore）
        store.beginCaptureSession()
        val p = probe()
        if (!p.authorized) {
            rounds.markCurrentError("特权服务未运行：请在投屏页开启无线调试激活")
            Log.w(TAG, rounds.lastError)
            scheduleRetry()
            return
        }
        try {
            bindPrivileged(p)
        } catch (t: Throwable) {
            rounds.markCurrentError("绑定特权服务失败: ${t.message}")
            Log.e(TAG, rounds.lastError, t)
            running.set(false)
            enabled = false
            tasks.stopAll()
            return
        }
        ensurePullScheduler()
        Log.i(TAG, "引擎 logcat 采集已启动（${PULL_INTERVAL_MS}ms 一次）")
    }

    /**
     * 未授权时的有界重试：每 5 秒重试一次，最多 12 次（约 1 分钟）。
     *
     * 不开长驻轮询：授权在启动后才给是很常见的路径，但也可能是用户根本不打算授权，
     * 无限重试只会白白醒 CPU。
     */
    private fun scheduleRetry() {
        if (!enabled) return
        retryAttempts = 0
        if (tasks.ensureRetry(RETRY_INTERVAL_MS)) {
            Log.i(TAG, "授权重试已调度（${RETRY_INTERVAL_MS}ms 一次，最多 $RETRY_MAX 次）")
        }
    }

    /** 授权重试的一次心跳（由 [PullTaskOwner] 的 retry 任务驱动）。 */
    private fun retryTick() {
        if (!enabled) {
            tasks.cancelRetry()
            return
        }
        // 只有**真正绑定成功**才结束重试；仅仅"已授权"不算，
        // 否则绑定失败一次就再没有后续机会了。
        if (bound) {
            tasks.cancelRetry()
            return
        }
        if (retryAttempts >= RETRY_MAX) {
            rounds.switch {
                enabled = false
                rounds.markCurrentError("授权重试已耗尽（$RETRY_MAX 次），可稍后重新启动采集")
            }
            running.set(false)
            tasks.cancelRetry()
            // 保险：耗尽态不应残留任何读取任务
            tasks.cancelPull()
            Log.w(TAG, "授权重试耗尽，采集进入可恢复的停止态")
            return
        }
        retryAttempts += 1
        val p = probe()
        if (!p.authorized) {
            rounds.markCurrentError("特权服务未运行：请在投屏页开启无线调试激活（已重试 $retryAttempts 次）")
            return
        }
        runCatching { bindPrivileged(p) }
            .onFailure {
                rounds.markCurrentError("已授权但绑定特权服务失败: ${it.message}")
                Log.w(TAG, rounds.lastError, it)
            }
    }

    /**
     * 掉线重连：由 1 秒一次的 pullOnce 顺带触发，限频不限总次数（上限 [REBIND_MAX] 次）。
     *
     * 不新开线程、不加锁：只有一个调度线程会走到这里。
     * [epoch] 是本轮读取的代次——重连的结论只对当前代次有效。
     */
    private fun maybeRebind(epoch: Long) {
        if (epoch != rounds.epoch) return
        if (rebindAttempts >= REBIND_MAX) {
            /*
             * 预算用尽仍没连上：必须进入**明确且可恢复**的停止态。
             * 关键不是把标志置 false，而是把读取任务的句柄真正取消并清空——
             * 否则原周期任务还在跑，恢复后再 start() 就变成两条任务同时读。
             */
            if (!bound && enabled) {
                rounds.switch {
                    enabled = false
                    rounds.markCurrentError("特权服务重连 $REBIND_MAX 次仍失败，采集已停止（可重新启动采集恢复）")
                }
                running.set(false)
                tasks.cancelPull()
                tasks.cancelRetry()
                Log.w(TAG, "重连预算耗尽，采集进入可恢复的停止态")
            }
            return
        }
        val now = System.nanoTime() / 1_000_000
        if (now - lastRebindMonoMs < REBIND_INTERVAL_MS) return
        lastRebindMonoMs = now
        rebindAttempts += 1
        val p = probe()
        if (!p.authorized) {
            rounds.markError(epoch, "特权服务未运行：请在投屏页开启无线调试激活")
            return
        }
        runCatching { bindPrivileged(p) }
            .onSuccess {
                rounds.markError(epoch, "特权服务断开，正在重连（第 $rebindAttempts 次）")
            }
            .onFailure {
                rounds.markError(epoch, "重连失败: ${it.message}")
                Log.w(TAG, "重连失败", it)
            }
    }

    fun stop() {
        // 代次先失效：在途的旧一轮即便此刻返回，写回也会被 commit 拒绝
        rounds.switch {
            enabled = false
            running.set(false)
        }
        // 取消在锁外：shutdownNow 会中断工作线程，不该持状态锁做这类操作
        tasks.stopAll()
        service = null
        bound = false
        Log.i(TAG, "引擎 logcat 采集已停止")
    }

    private fun pullOnce() {
        if (!enabled) return
        val svc = service
        if (svc == null) {
            // 特权进程被系统/用户杀掉后此处会一直是 null：必须主动重连，
            // 否则页面看着"已启用"却永远不再增长（实测 bound=false、count 冻结）。
            maybeRebind(rounds.epoch)
            return
        }
        // 本轮快照：代次 + 行数 + 过滤配置**同锁**取，避免"旧 epoch + 新 maxLines"撕裂组合
        val round = rounds.begin(maxLines, tagFilter, fullMode)
        val startedMono = System.nanoTime() / 1_000_000
        try {
            // Binder 读取必须在锁外
            var text = svc.readLogcat(round.maxLines, round.tagFilter)
            val elapsed = System.nanoTime() / 1_000_000 - startedMono
            if (text.startsWith("ERROR:")) {
                fail(round, text)
                return
            }
            // 特权层用标记行表示"本轮被截断"：不能当成完整一轮，否则会误判为连续
            val truncated = text.contains(TRUNCATED_MARK)
            if (truncated) text = text.substringBefore(TRUNCATED_MARK)
            val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
            val applied = rounds.success(
                round = round,
                lines = lines,
                truncated = truncated,
                elapsedMs = elapsed,
                keep = { EngineLogFilter.keep(it) },
                sink = { kept -> store.append(kept.map { EngineLogFilter.redact(it) }, parse = true) },
            )
            if (!applied) Log.d(TAG, "丢弃旧代次读取结果（round=${round.epoch}）")
        } catch (t: Throwable) {
            // 关键修复：旧一轮的异常同样要过代次门，不能直接覆盖新模式的 lastError
            fail(round, "readLogcat 异常: ${t.message}", t)
        }
    }

    /** 失败路径：只写错误与失败时刻，绝不改成功时间/去重记忆/缓冲。 */
    private fun fail(round: PullRound, message: String, cause: Throwable? = null) {
        if (!rounds.failure(round, message)) {
            Log.d(TAG, "丢弃旧代次错误（round=${round.epoch}）：$message")
            return
        }
        if (cause != null) Log.w(TAG, message, cause) else Log.w(TAG, message)
    }

    fun status(): Status {
        val p = probe()
        val s = store.status(System.currentTimeMillis())
        val now = System.currentTimeMillis()
        return Status(
            shizukuRunning = p.shizukuRunning,
            authorized = p.authorized,
            uid = p.uid,
            bound = bound,
            enabled = enabled,
            error = rounds.lastError,
            tagFilter = tagFilter,
            maxLines = maxLines,
            fullMode = fullMode,
            count = s.count,
            capacity = s.capacity,
            evicted = s.evicted,
            matched = s.matched,
            approxChars = s.approxChars,
            maxChars = s.maxChars,
            lastAgeMs = s.lastAgeMs,
            lastSuccessAgeMs = if (rounds.lastSuccessMs == 0L) -1 else now - rounds.lastSuccessMs,
            lastReadLines = rounds.lastReadLines,
            lastNewLines = rounds.lastNewLines,
            lastOverlapLines = rounds.lastOverlapLines,
            lastReadMs = rounds.lastReadMs,
            lastTruncated = rounds.lastTruncated,
            anchorLost = rounds.anchorLost,
            kwFiltered = rounds.kwFiltered,
            lastNewLineAgeMs = if (rounds.lastNewLineMs == 0L) -1 else now - rounds.lastNewLineMs,
            lastFailAgeMs = if (rounds.lastFailMs == 0L) -1 else now - rounds.lastFailMs,
            pullTaskAlive = tasks.isPullAlive(),
            pullExecutions = tasks.pullExecutions,
            retryExecutions = tasks.retryExecutions,
            oldestWallMs = s.oldestWallMs,
            newestWallMs = s.newestWallMs,
        )
    }

    data class Probe(
        val shizukuRunning: Boolean,
        val authorized: Boolean,
        val uid: Int,
        val error: String? = null,
        val backend: PrivilegedBridge.Backend = PrivilegedBridge.Backend.NONE,
    )
    data class Status(
        val shizukuRunning: Boolean, val authorized: Boolean, val uid: Int,
        val bound: Boolean, val enabled: Boolean, val error: String,
        val tagFilter: String, val maxLines: Int, val fullMode: Boolean,
        val count: Int, val capacity: Int, val evicted: Long, val matched: Long,
        val approxChars: Long, val maxChars: Long, val lastAgeMs: Long, val lastSuccessAgeMs: Long,
        val lastReadLines: Int = 0, val lastNewLines: Int = 0, val lastOverlapLines: Int = 0,
        val lastReadMs: Long = 0, val lastTruncated: Boolean = false, val anchorLost: Long = 0,
        val kwFiltered: Long = 0, val lastNewLineAgeMs: Long = -1,
        /** 最近一次失败距今；-1 = 从未失败 */
        val lastFailAgeMs: Long = -1,
        /** 读取任务句柄是否仍有效（不是"有没有线程"） */
        val pullTaskAlive: Boolean = false,
        /** 实际执行过的读取轮数：用来验证任务没有叠加 */
        val pullExecutions: Long = 0,
        val retryExecutions: Long = 0,
        /**
         * 缓冲实际覆盖的时间窗（墙钟）。
         *
         * 1125B 实测 6 万行只装 13 分钟（AIDL/广播覆盖 23~24 分钟）——
         * 没有这个值，前段"没有引擎数据"会被误判成解析失败。
         */
        val oldestWallMs: Long = 0L,
        val newestWallMs: Long = 0L,
    ) {
        val coverageMs: Long
            get() = if (oldestWallMs > 0 && newestWallMs >= oldestWallMs) newestWallMs - oldestWallMs else 0L
    }

    internal companion object {
        private const val TAG = "EngineLogcatCapture"
        /**
         * 轮询间隔。
         *
         * 实测全量模式 2 秒一轮只拿到 0.47 Hz 的 panguPos（应 1 Hz）——窗口被 1200 行上限挤掉一半。
         * **不能**靠把 maxLines 提到 2000 解决：2000×452B ≈ 450k 字符，会撞
         * `MAX_RETURN_CHARS=400_000` 触发截断，尾部反而丢得更多。
         * 改成 1 秒一轮：回传量不变，重叠 2.8 倍，丢帧消失。
         */
        const val PULL_INTERVAL_MS = 1_000L
        /** 未授权重试间隔与次数上限（约 1 分钟） */
        const val RETRY_INTERVAL_MS = 5_000L
        const val RETRY_MAX = 12
        /** 与 PrivilegedLogcatService.TRUNCATED_MARK 一致 */
        const val TRUNCATED_MARK = "___CP_TRUNCATED___"
        /** 掉线重连间隔与上限（1s 巡检里限频，避免疯狂 bind） */
        const val REBIND_INTERVAL_MS = 10_000L
        const val REBIND_MAX = 120
        /** 白名单模式每次拉取行数（只 17 个引擎 tag，够用）。 */
        const val WHITELIST_MAX_LINES = 700
        /**
         * 全量模式行数。导航态实测约 418 行/秒，2 秒一轮 ≈ 836 行，
         * 取 1200 留重叠余量；shell 侧 MAX_LINES 上限需 >= 此值。
         */
        const val FULL_MAX_LINES = 1_200
        /**
         * 引擎层 + 定位相关 tag（空格分隔，shell logcat -s 语法）。
         *
         * 2026-11-23 追加 6 个**云控观测** tag（17 → 23）：`logcat -s` 是精确匹配，
         * `Route` 与白名单里已有的 `_ROUTE` 是两个不同 tag，不能用 `_ROUTE` 代劳。
         * 实测代价（`boot2_car.txt` 冷启动 59k 行）：RouteCalculateModel 4 行 / Route 175 行 /
         * BaseConfig 51 行 / ConfigManager 69 行 / TemplateJsonConfig 23 行 / DataFetchConfig 140 行，
         * 最长单行 3.5KB；缓冲上限 24MB 字符，占比不到 3%，可接受。
         */
        const val DEFAULT_TAGS = "_NaviDataCollector _ROUTE PanguNaviScene _LightCountDown " +
            "NaviDiagnosisManager LaneLineLevelGuideHelper _laneGradual _GuideAreaDataMgr " +
            "ADSignalManager RequestResponseUtil NaviDataCollector " +
            "Pangu MapBiz_NAV NaviGuideFragment PanGuHttpImpl_pangu " +
            "NaviSceneEventHandler _RouteDataProcessorManager " +
            /*
             * HD 变道段（`Switch:`）唯一日志出口 —— 2026-11-26。
             *
             * `logcat -s` 是**精确 tag 匹配**（同文件里 `Route` ≠ `_ROUTE` 已经踩过一次），
             * 不加就永远 0 行，与腾讯日志级别开没开无关。
             *
             * 该 tag 只在 HD 数据更新时打（version info / LaneGroup / Switch / curRouteId），
             * 不是 Pangu 那种 78 行/秒的周期帧，成本可接受。
             * 输出还要腾讯侧日志级别 ≥ DEBUG（见 ACTION_OPEN_VERBOSE_LOG_LEVEL）。
             */
            "HdNaviDataManager " +
            /*
             * 两个"开关自身"的 tag —— 2026-11-27。
             *
             * 用来回答"按钮点了到底送到没有"，否则只能靠猜：
             * - `LogcatHelperBroadcastReceiver` 收到补助广播后**第一行就是 TLog.e**
             *   （`onReceive, componentName : all-log`），E 级不受日志级别影响，
             *   所以它出现 = 广播确实送达并执行了；不出现 = receiver 没注册/被拦。
             * - `DebugBroadcastReceiver` 的 onReceive 是 TLog.d，只有级别已开才看得到，
             *   它出现等于"主开关已经生效过"的直接证据。
             *
             * 两者都只在发广播时打，不是周期帧，采集成本可忽略。
             */
            "LogcatHelperBroadcastReceiver DebugBroadcastReceiver " +
            // ↓ 云控开关快照（RouteCalculateModel/Route 给 enableLinkInfo，BaseConfig 给 useTaa）
            "RouteCalculateModel Route BaseConfig ConfigManager TemplateJsonConfig DataFetchConfig"
    }
}
