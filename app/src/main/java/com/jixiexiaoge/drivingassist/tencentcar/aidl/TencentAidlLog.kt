package com.jixiexiaoge.drivingassist.tencentcar.aidl

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 一条 AIDL 录制记录。 */
internal data class AidlLogEntry(
    val seq: Long,
    val wallMs: Long,
    val elapsedMs: Long,
    /** `poll` = 主动轮询的整包快照；`push` = 腾讯推过来的 73/74 */
    val kind: String,
    /** push 的事件码（73/74）；poll 固定 0 */
    val code: Int,
    /** 已经是 JSON 文本（poll 是合成对象，push 是腾讯原文） */
    val payload: String,
    /**
     * 附注：回调的**类型名或参数**。
     *
     * `updateNaviInfo(8)` 的类型在**第一个参数**（`OverSpeedInfoModel`、`ApproachCameraModel`…
     * 共 10 种）；部分载荷自身也带 `protocolID`，但**不是全部**（OverSpeed 就不带）。
     * 所以类型必须单独记，不能指望从 JSON 里读。
     */
    val meta: String = "",
    /** 异步结果元数据（仅 pull）；requestId=0 表示普通条目 */
    val requestId: Long = 0,
    val generation: Long = 0,
    val routeEpoch: Long = 0,
    val latencyMs: Long = 0,
    val errorCode: Int = 0,
    val message: String = "",
)

/**
 * AIDL 录制：常开的环形缓冲，只在本机内存。
 *
 * 只是数据源换成 AIDL —— 这样两份日志可以按时间轴直接对起来看：
 *
 * ```
 * 广播：{"seq":6,"t":...,"src":"tencent","keyType":2000,...}
 * AIDL：{"seq":6,"t":...,"kind":"push","code":74,"payload":{...}}
 * ```
 *
 * 容量按「轮询 1 Hz + 拉取约 1.4 Hz + 推送约 2 Hz」估算：
 * 30000 条 ≈ 2 小时以上，足够覆盖一次完整行程（含休息）。
 */
internal class TencentAidlLog(private val capacity: Int = CAPACITY) {

    private val lock = Any()
    private val buffer = ArrayDeque<AidlLogEntry>(capacity.coerceAtMost(512))
    private var nextSeq = 1L
    private var evicted = 0L
    private var pollCount = 0L
    private var pushCount = 0L
    private var pullCount = 0L
    private var lastAtMs = 0L
    /** 当前缓冲里 payload 的总字符数（近似字节），用于按内存上限淘汰 */
    private var approxChars = 0L

    fun recordPoll(payload: String, wallMs: Long, elapsedMs: Long) {
        append("poll", 0, payload, wallMs, elapsedMs)
    }

    fun recordPush(code: Int, payload: String, wallMs: Long, elapsedMs: Long, meta: String = "") {
        append("push", code, payload, wallMs, elapsedMs, meta)
    }

    /** 异步拉取结果（24/61/91/56/37）：与推送分开记，下载时能单独筛。 */
    /**
     * 生命周期/会话记录（低频）。
     *
     * 90.9 秒空档那类问题，只有结果记录是定不了因的 —— 至少要能看出
     * "当时连接断过没有、App 切后台没有、这一段是哪次录制"。这里只记事件名与关键字段，
     * 不含坐标/目的地等私人数据。
     */
    fun recordLife(event: String, detail: String = "") {
        append(
            kind = "life",
            code = 0,
            payload = if (detail.isBlank()) "{}" else detail,
            wallMs = System.currentTimeMillis(),
            elapsedMs = 0,
            meta = event,
        )
    }

    fun recordPull(code: Int, payload: String, wallMs: Long, elapsedMs: Long) {
        append("pull", code, payload, wallMs, elapsedMs)
    }

    /**
     * 记录一次异步拉取的**结果元数据**（不重新包 payload）。
     *
     * 以前成功/空/失败都压成 `recordPull(json|null)`，日志里"取到空"和"没取到"长得一样，
     * 事后无法解释"这次没返回，页面为什么有值"。
     */
    fun recordPullResult(
        code: Int,
        outcome: String,
        requestId: Long,
        generation: Long,
        routeEpoch: Long,
        latencyMs: Long,
        payload: String?,
        errorCode: Int,
        message: String,
    ) {
        append(
            kind = "pull",
            code = code,
            payload = payload ?: "null",
            wallMs = System.currentTimeMillis(),
            elapsedMs = 0,
            meta = outcome,
            requestId = requestId,
            generation = generation,
            routeEpoch = routeEpoch,
            latencyMs = latencyMs,
            errorCode = errorCode,
            message = message,
        )
    }

    /**
     * 缓冲淘汰：**条数与内存双上限**。
     *
     * 20 万条按平均 400 字符 ≈ 80MB，手机端不能只看条数。
     * 所以同时限制 [MAX_CHARS]；超了就从头淘汰，并计入 evicted（页面能看到"被挤掉多少"）。
     */
    private fun trimLocked() {
        while (buffer.size > capacity || (approxChars > MAX_CHARS && buffer.size > 1)) {
            val removed = buffer.removeFirstOrNull() ?: break
            approxChars -= removed.payload.length
            evicted++
        }
    }

    private fun append(
        kind: String,
        code: Int,
        payload: String,
        wallMs: Long,
        elapsedMs: Long,
        meta: String = "",
        requestId: Long = 0,
        generation: Long = 0,
        routeEpoch: Long = 0,
        latencyMs: Long = 0,
        errorCode: Int = 0,
        message: String = "",
    ) {
        synchronized(lock) {
            approxChars += payload.length
            buffer.addLast(
                AidlLogEntry(
                    seq = nextSeq++,
                    wallMs = wallMs,
                    elapsedMs = elapsedMs,
                    kind = kind,
                    code = code,
                    payload = payload,
                    meta = meta,
                    requestId = requestId,
                    generation = generation,
                    routeEpoch = routeEpoch,
                    latencyMs = latencyMs,
                    errorCode = errorCode,
                    message = message,
                ),
            )
            when (kind) {
                "push" -> pushCount++
                "pull" -> pullCount++
                "life" -> Unit // 生命周期不参与轮询计数
                else -> pollCount++
            }
            lastAtMs = wallMs
            // 先入队再淘汰：容量=5 时应稳定在 5 条，而不是 6
            trimLocked()
        }
    }

    fun snapshot(
        kind: String? = null,
        code: Int? = null,
        limit: Int = capacity,
        /** 只要 wallMs >= sinceMs 的条目；0 = 不过滤 */
        sinceMs: Long = 0L,
    ): List<AidlLogEntry> =
        synchronized(lock) {
            val filtered = buffer.asSequence()
                .filter { kind == null || it.kind == kind }
                .filter { code == null || it.code == code }
                .filter { sinceMs <= 0L || it.wallMs >= sinceMs }
                .toList()
            if (limit >= filtered.size) filtered else filtered.takeLast(limit)
        }

    fun status(nowMs: Long): Status = synchronized(lock) {
        Status(
            count = buffer.size,
            approxChars = approxChars,
            maxChars = MAX_CHARS,
            capacity = capacity,
            evicted = evicted,
            poll = pollCount,
            pull = pullCount,
            push = pushCount,
            lastAgeMs = if (lastAtMs == 0L) -1 else (nowMs - lastAtMs).coerceAtLeast(0),
        )
    }

    fun clear() = synchronized(lock) {
        buffer.clear()
        evicted = 0
        pollCount = 0
        pullCount = 0
        pushCount = 0
        lastAtMs = 0
        nextSeq = 1
    }

    fun toNdjson(rows: List<AidlLogEntry>): String = buildString {
        for (row in rows) {
            append(line(row))
            append('\n')
        }
    }

    fun toJsonArray(rows: List<AidlLogEntry>): String = buildString {
        append('[')
        rows.forEachIndexed { index, row ->
            if (index > 0) append(',')
            append(line(row))
        }
        append(']')
    }

    /**
     * 一行 = 一条记录。
     *
     * `payload` 内嵌成**紧凑 JSON**（不转义成字符串），这样 `jq '.payload.lightInfo[0].remainTime'`
     * 能直接取到值。注意两个坑：
     * 1. 腾讯推的 74 是**带换行的美化 JSON**，直接内嵌会把一条记录拆成几百行、
     *    整个 NDJSON 直接报废 —— 所以必须重新序列化成单行；
     * 2. 解析失败才退回字符串，保证行数永远等于记录数。
     */
    private fun line(entry: AidlLogEntry): String = buildString {
        append("{\"seq\":").append(entry.seq)
        append(",\"t\":").append(entry.wallMs)
        append(",\"time\":").append(AidlJson.quote(timeText(entry.wallMs)))
        append(",\"elapsedMs\":").append(entry.elapsedMs)
        append(",\"kind\":").append(AidlJson.quote(entry.kind))
        append(",\"code\":").append(entry.code)
        if (entry.meta.isNotEmpty()) {
            append(",\"meta\":").append(AidlJson.quote(entry.meta))
        }
        if (entry.requestId > 0) {
            // 结果元数据：把"这次到底成功/空/失败/超时/被拒"写进日志本身
            append(",\"outcome\":").append(AidlJson.quote(entry.meta))
            append(",\"requestId\":").append(entry.requestId)
            append(",\"connectionGeneration\":").append(entry.generation)
            append(",\"routeEpoch\":").append(entry.routeEpoch)
            append(",\"latencyMs\":").append(entry.latencyMs)
            append(",\"errorCode\":").append(entry.errorCode)
            if (entry.message.isNotEmpty()) {
                append(",\"message\":").append(AidlJson.quote(entry.message))
            }
        }
        append(",\"payload\":")
        val parsed = AidlJson.parse(entry.payload)
        append(if (parsed != null) AidlJson.write(parsed) else AidlJson.quote(entry.payload))
        append('}')
    }

    internal data class Status(
        val count: Int,
        val capacity: Int,
        val evicted: Long,
        /** payload 近似字符数（≈字节）与上限，用它判断内存风险 */
        val approxChars: Long = 0,
        val maxChars: Long = 0,
        val poll: Long,
        val pull: Long,
        val push: Long,
        val lastAgeMs: Long,
    )

    private companion object {
        /**
         * 条数上限：20 万。
         *
         * 实测 13 分钟 7448 行（≈9.6 行/秒）；20 万条约 **5.7 小时**，足够覆盖一整天多段行程。
         * 真正的约束是内存 —— 见 [MAX_CHARS]。
         */
        const val CAPACITY = 200_000

        /** 内存硬上限：约 48M 字符（≈48MB），到顶就从头淘汰 */
        const val MAX_CHARS = 48_000_000L
        private val TIME_FORMAT = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

        fun timeText(wallMs: Long): String = synchronized(TIME_FORMAT) { TIME_FORMAT.format(Date(wallMs)) }
    }
}
