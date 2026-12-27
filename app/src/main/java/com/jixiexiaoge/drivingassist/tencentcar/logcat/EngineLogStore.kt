package com.jixiexiaoge.drivingassist.tencentcar.logcat

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 一条引擎日志记录：原文 + 可选结构化字段 + 身份/时间凭证。 */
internal data class EngineLogEntry(
    val seq: Long,
    val wallMs: Long,
    val raw: String,
    val parsed: EngineLogParser.Parsed?,
    /** 入库的单调时刻：判断"本地年龄"只认它，墙钟可能被改 */
    val monoMs: Long = -1,
    /** 捕获会话：采集启动/重连/清空时推进；跨会话的 seq 不可比 */
    val captureSession: Long = 0,
    /** 结构化完整性：false = 单行被截断或解析标记 partial */
    val complete: Boolean = true,
)

/**
 * 引擎 logcat 环形缓冲（8877 数据源），口径对齐 TencentAidlLog：
 * 条数 + 字符双上限、只读、NDJSON 导出、按 tag/kind 过滤下载。
 * 只在本机内存，进程重启即清。
 */
internal class EngineLogStore(private val capacity: Int = CAPACITY) {
    private val lock = Any()
    private val buffer = ArrayDeque<EngineLogEntry>(capacity.coerceAtMost(512))
    private var nextSeq = 1L
    private var evicted = 0L
    private var approxChars = 0L
    private var lastAtMs = 0L
    private var matchedCount = 0L

    /**
     * 捕获会话号。
     *
     * 采集启动、重连、清空都会推进它 —— 只比较 `seq` 是不够的：
     * 进程重启后序号从 1 重来，旧候选会和新候选撞号。
     */
    private var captureSession = 0L

    /**
     * 增量维护的"每类最新一条"索引。
     *
     * 7714 映射页 1Hz 刷新，不能每次都扫 6 万行；追加时顺手更新，清空时一起清。
     * 最新一条永远是最后被淘汰的，所以 trim 不需要回填。
     */
    private val latestIndex = HashMap<String, KindSnapshot>()

    /**
     * 电子眼 type 的增量直方图（标定 type→7714 nSdiType 用）。
     *
     * 只统计**缓冲里出现过的**帧（清空即归零），不做全表扫描：
     * 8088 会 1Hz 读它，扫描 6 万行是不可接受的。
     */
    private val cameraTypeCounts = HashMap<Int, Int>()

    fun append(
        rawLines: List<String>,
        parse: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        nowMonoMs: Long = System.nanoTime() / 1_000_000,
    ) {
        synchronized(lock) {
            for (line in rawLines) {
                if (line.isBlank() || line.startsWith("ERROR:")) continue
                // 解析用原文，**入库**走单行上限：一行几万字符的配置 JSON 不该吃掉缓冲
                val parsed = if (parse) EngineLogParser.parse(line) else null
                val stored = EngineLogFilter.capForStore(line)
                /*
                 * 完整性：单行被裁 或 解析器标了 partial（括号不配对/截断）。
                 *
                 * 2026-11-25 修 bug：判据从"stored 与原文等长"改成"原文是否超过上限"。
                 * 旧判据存在一个**长度碰撞**：`capForStore` 的截断后缀是 `…[截断 N 字符]`，
                 * 长度正好 `9 + N 的位数`。当原文长度 L = 4011 时，cut = 11、后缀 11 字符，
                 * `stored = 4000 + 11 = 4011 = L` —— 被裁断的行反而判成"完整"。
                 * （本趟 1944 日志的截断行都是 4012，未触发，但这是数学上唯一碰撞点。）
                 */
                val truncated = line.length > EngineLogFilter.MAX_STORED_LINE_CHARS
                // 未解析行的完整性只由"是否被裁"决定；已解析行的完整性子下面按合并后字段重算
                var complete = !truncated
                if (parsed != null) {
                    matchedCount++
                    if (parsed.kind == "camera") {
                        parsed.fields["type"]?.toIntOrNull()?.let { cameraTypeCounts[it] = (cameraTypeCounts[it] ?: 0) + 1 }
                    }
                    val sourceTime = EngineLogParser.logTimeOf(line)
                    val prev = latestIndex[parsed.kind]
                    /*
                     * `hdLaneMatchResult.lanes:` 是**一车一行**（2026-11-28）。
                     *
                     * 11/28 样本里 391 行对应 93 帧 `dumpLaneSummary`（≈4.2 行/帧）。
                     * 按行覆盖会让 `latestIndex` 永远只剩最后一行里的那 1 条车道
                     * （`laneObjectCount=1`），"这一帧有几条车道"这个信息直接丢失。
                     * 同一 `sourceTime` 的行属于同一帧 → 合并；换时间戳即新帧，重新开始。
                     */
                    val fields = if (parsed.kind == KIND_LANE_OBJECTS && !truncated) {
                        mergeLaneObjects(prev, parsed.fields, sourceTime)
                    } else {
                        parsed.fields
                    }
                    // 完整性按**合并后**的字段判：任一分行被截断，整帧就不完整
                    complete = !truncated && fields["partial"] != "1"
                    /*
                     * 同一源时间戳出现**不同摘要**时，不能"最后一条获胜"。
                     *
                     * 本批 105 条 remainInfo 里有 31 组同刻多份（4887/763、4824/729、4615/837），
                     * 只有第一份与同期 AIDL 一致。它们更像是"尚未绑定当前路线的多份摘要"，
                     * 所以这里保留原样 + 标记歧义，由上层决定"只观察"。
                     *
                     * 逐行合并的 kind（车道对象）不参与歧义标记：同一帧的多行本来就是
                     * 互补的，标成 ambiguous 会让上游整帧不敢用。
                     */
                    val isMergedKind = parsed.kind == KIND_LANE_OBJECTS
                    val alternatives = when {
                        prev == null -> emptyList()
                        isMergedKind -> prev.alternatives
                        prev.sourceTime == null || sourceTime == null || prev.sourceTime != sourceTime -> emptyList()
                        samePayload(prev.fields, fields) -> prev.alternatives
                        else -> (prev.alternatives + prev.fields)
                            .distinctBy { it.toString() }
                            .takeLast(MAX_ALTERNATIVES)
                    }
                    val snap = KindSnapshot(
                        fields = fields,
                        seq = nextSeq,
                        wallMs = nowMs,
                        sourceTime = sourceTime,
                        monoMs = nowMonoMs,
                        captureSession = captureSession,
                        complete = complete,
                        alternatives = alternatives,
                    )
                    latestIndex[parsed.kind] = snap

                    /*
                     * 灯态 sd/hd 分开索引（2026-11-28）。
                     *
                     * `BroadcastTrafficLightInfoUpdate` 同一时刻成对输出
                     * `is_hd=0`（sd，气泡里带真实 `bubble0LinkIndex`）与
                     * `is_hd=1`（hd，`bubble0LinkIndex=-1`）。
                     * 按行覆盖时，后到的 hd 会把 sd 的有效 linkIndex 冲成 -1，
                     * 于是"这盏灯属于哪个路口"就丢了。两个变体各自留最新一帧，
                     * 原 `trafficLight` 键保持不变（旧页面与既有单测都读它）。
                     *
                     * 注意 `linkIndex`（无 bubble 前缀）只在"有灯的气泡"存在时才写，
                     * 空泡帧本来就没有它 —— 判 link 归属请看 `bubble0LinkIndex`。
                     */
                    if (parsed.kind == KIND_TRAFFIC_LIGHT) {
                        when (fields["variant"]) {
                            VARIANT_SD -> latestIndex["trafficLightSd"] = snap
                            VARIANT_HD -> latestIndex["trafficLightHd"] = snap
                        }
                    }

                    /*
                     * 引导线专用派生索引。
                     *
                     * `/api` 每类只给**最新一帧**，而 SetGuideLineData 的最新帧常常没有
                     * `type=2`（变更段只出现在部分帧）；不派生的话，页面和车道卡会永远
                     * 看不到"从哪条车道变到哪条"。
                     *
                     * 必须校验 consistent + complete：坏帧/截断帧不能覆盖上一次好拓扑。
                     */
                    if (parsed.kind == "guideLine" &&
                        parsed.fields["hasModify"] == "1" &&
                        parsed.fields["consistent"] == "1" &&
                        snap.complete
                    ) {
                        latestIndex["guideLineModify"] = snap
                    }

                    /*
                     * tpId → group 映射表（2026-11-24）。
                     *
                     * 实证：`SetGuideLineData.lane_id`、`_ROUTE.lane_TpId`、
                     * `HDLaneMatchResult.HDLocLane.laneTpId` 三者是同一个 `{tileId}:{tpId}`
                     * 命名空间，±2s 对齐时 181/181 命中。这是把「自车在哪条地图车道」
                     * 变成「自车属于哪个车道组」的**唯一现成桥梁**。
                     *
                     * 只收 complete 帧：解析器对 `errorMsg≠success`、条数不符、截断
                     * 都已标 `partial=1`，store 据此判 complete=false —— 也就是"不一致的帧
                     * 天然进不来"，坏帧不会覆盖上一次好表。
                     *
                     * 用 snap.copy(fields=…) 而不是新建 KindSnapshot：seq/monoMs/
                     * captureSession/complete 必须与源帧一致，否则消费方无法判新鲜。
                     */
                    if (parsed.kind == "guideLine" && snap.complete) {
                        val pairs = (0 until EngineLogParser.MAX_GUIDE_LANES).mapNotNull { i ->
                            val id = parsed.fields["lane${i}Id"]
                                ?.takeIf { EngineLogParser.isRealTpId(it) }
                            val grp = parsed.fields["lane${i}Group"]?.takeIf { it.isNotBlank() }
                            if (id != null && grp != null) id to grp else null
                        }
                        if (pairs.isNotEmpty()) {
                            val m = LinkedHashMap<String, String>()
                            pairs.forEachIndexed { idx, (id, grp) ->
                                m["tp${idx}Id"] = id
                                m["tp${idx}Group"] = grp
                            }
                            m["routeId"] = parsed.fields["routeId"].orEmpty()
                            m["mapCount"] = pairs.size.toString()
                            // 变道段的 group 一并带出，供 group 级"从哪到哪"判断
                            parsed.fields["modifyFromGroup"]?.takeIf { it.isNotBlank() }
                                ?.let { m["modifyFromGroup"] = it }
                            parsed.fields["modifyToGroup"]?.takeIf { it.isNotBlank() }
                                ?.let { m["modifyToGroup"] = it }
                            latestIndex["guideTpidMap"] = snap.copy(fields = m)
                        }
                    }
                }
                approxChars += stored.length + 64
                buffer.addLast(EngineLogEntry(nextSeq++, nowMs, stored, parsed, nowMonoMs, captureSession, complete))
                lastAtMs = nowMs
            }
            trimLocked()
        }
    }

    /**
     * 推进捕获会话（采集启动/重连/清空时调用）。
     *
     * 索引不在这里清：历史候选保留为"历史"没问题，但它们的 `captureSession` 不再等于
     * 当前会话，上层据此拒绝它们取得业务资格。
     */
    fun beginCaptureSession(): Long = synchronized(lock) {
        captureSession += 1
        captureSession
    }

    fun currentCaptureSession(): Long = synchronized(lock) { captureSession }

    /**
     * 电子眼 type 频次（**当前缓冲内**）；用于 8088 上标定 type 码表。
     *
     * 2026-11-25 修 bug：原来的实现淘汰时不递减，容量 6000 帧跑满后直方图会变成
     * "自上次清空以来的累计"，与本 KDoc 的"当前缓冲内"冲突，标定码表会被早期路段主导。
     * 现在 `trimLocked()` 淘汰时同步扣减。
     */
    fun cameraTypeHistogram(): Map<Int, Int> = synchronized(lock) { HashMap(cameraTypeCounts) }

    /** 结构等价：忽略解析器附带的完整性元键，只看业务字段。 */
    private fun samePayload(a: Map<String, String>, b: Map<String, String>): Boolean {
        val keys = (a.keys + b.keys) - setOf("partial", "truncated")
        return keys.all { a[it] == b[it] }
    }

    /**
     * 把同一帧的多行车道对象合并成一份（2026-11-28）。
     *
     * 输入约束：`incoming` 是**一行**的字段（`lane0Id/Conf/Type` … `laneObjectCount`），
     * `prev` 是同 kind 的上一份快照。判据只有"`sourceTime` 是否相同"：
     * 相同 = 同一帧的另一行，接到已有车道后面；不同 = 新帧，直接用本行。
     *
     * 为什么不用 `seq`：同一帧的多行是**连续追加**的，但中间可能夹进别的 kind
     * （日志是多线程交错写的），按 seq 连续性判断会漏合并。
     *
     * 上限 [MAX_LANE_OBJECTS]：宁可截断并标 `laneObjectsTruncated`，也不让一份快照
     * 无限增长（`latestIndex` 是常驻内存的）。
     */
    private fun mergeLaneObjects(
        prev: KindSnapshot?,
        incoming: Map<String, String>,
        sourceTime: String?,
    ): Map<String, String> {
        val prevCount = prev?.fields?.get("laneObjectCount")?.toIntOrNull() ?: 0
        val sameFrame = prev != null && sourceTime != null && prev.sourceTime == sourceTime
        if (!sameFrame || prevCount <= 0) {
            // 新帧：补一个"本帧几行"，方便页面区分"1 行 3 车道"和"3 行合并"
            return LinkedHashMap(incoming).apply { put("laneFrameLines", "1") }
        }
        if (prevCount >= MAX_LANE_OBJECTS) return prev.fields

        val merged = LinkedHashMap(prev.fields)
        val add = incoming["laneObjectCount"]?.toIntOrNull() ?: 0
        for (i in 0 until add) {
            val slot = prevCount + i
            if (slot >= MAX_LANE_OBJECTS) {
                merged["laneObjectsTruncated"] = "1"
                break
            }
            incoming["lane${i}Id"]?.let { merged["lane${slot}Id"] = it }
            incoming["lane${i}Conf"]?.let { merged["lane${slot}Conf"] = it }
            incoming["lane${i}Type"]?.let { merged["lane${slot}Type"] = it }
        }
        merged["laneObjectCount"] =
            (prevCount + add).coerceAtMost(MAX_LANE_OBJECTS).toString()
        merged["laneFrameLines"] =
            ((prev.fields["laneFrameLines"]?.toIntOrNull() ?: 1) + 1).toString()
        // 声明数与解析数都按累加算：任一行截断，整帧仍是 partial
        val idSum = (prev.fields["laneIdCount"]?.toIntOrNull() ?: 0) +
            (incoming["laneIdCount"]?.toIntOrNull() ?: 0)
        merged["laneIdCount"] = idSum.toString()
        if (prev.fields["partial"] == "1" || incoming["partial"] == "1") merged["partial"] = "1"
        return merged
    }

    private fun trimLocked() {
        while (buffer.size > capacity || (approxChars > MAX_CHARS && buffer.size > 1)) {
            val removed = buffer.removeFirstOrNull() ?: break
            approxChars -= removed.raw.length + 64
            // 淘汰同步扣减：让 cameraTypeHistogram() 真的是"当前缓冲内"
            removed.parsed?.takeIf { it.kind == "camera" }
                ?.fields?.get("type")?.toIntOrNull()
                ?.let { type ->
                    val n = cameraTypeCounts[type] ?: 0
                    if (n <= 1) cameraTypeCounts.remove(type) else cameraTypeCounts[type] = n - 1
                }
            evicted++
        }
    }

    fun snapshot(tag: String? = null, kind: String? = null, limit: Int = capacity, sinceMs: Long = 0L): List<EngineLogEntry> =
        synchronized(lock) {
            val filtered = buffer.asSequence()
                .filter { tag == null || it.parsed?.tag == tag || it.raw.contains(tag) }
                .filter { kind == null || it.parsed?.kind == kind }
                .filter { sinceMs <= 0L || it.wallMs >= sinceMs }
                .toList()
            if (limit >= filtered.size) filtered else filtered.takeLast(limit)
        }

    /** 每个 kind 的最新结构化字段，供 8877 页面"重要导航数据"区展示。 */
    fun latestByKind(): Map<String, Map<String, String>> = synchronized(lock) {
        val result = LinkedHashMap<String, Map<String, String>>()
        for (entry in buffer.asSequence().filter { it.parsed != null }) {
            result[entry.parsed!!.kind] = entry.parsed.fields
        }
        result
    }

    /**
     * 同一条记录的字段 + 身份 + 时间，**一次扫描**返回。
     *
     * 分开调 latestByKind() 与 latestMetaByKind() 会有竞态：两次扫描之间若发生追加/清空，
     * 就会出现"旧字段配新记录的年龄"。这个快照保证三者来自同一条 entry。
     */
    data class KindSnapshot(
        val fields: Map<String, String>,
        val seq: Long,
        val wallMs: Long,
        val sourceTime: String?,
        /** 入库单调时刻；-1 = 未知（历史回放，不能当"刚发生"） */
        val monoMs: Long = -1,
        /** 写入时的捕获会话 */
        val captureSession: Long = 0,
        /** 结构化完整性 */
        val complete: Boolean = true,
        /**
         * 同一源时间戳下的**其它版本**（非空 = 该 kind 此刻有多份不同摘要）。
         *
         * 上层必须把它当"未绑定当前路线的多份候选"，不能挑一条当当前事实，
         * 也不能因为它和 AIDL 不同就判成冲突。
         */
        val alternatives: List<Map<String, String>> = emptyList(),
    ) {
        val ambiguous: Boolean get() = alternatives.isNotEmpty()
    }

    /**
     * 每类最新一条（增量索引）。
     *
     * **语义提醒**：索引项可能比环形缓冲里的记录活得更久（缓冲淘汰不回溯索引），
     * 所以调用方必须自己按 [KindSnapshot.monoMs] 判过期，不能因为"索引里有"就当新鲜。
     * [clear] 与 [beginCaptureSession] 会分别处理清空与会话推进。
     */
    fun latestSnapshotByKind(): Map<String, KindSnapshot> = synchronized(lock) {
        // 走增量索引：7714 映射页 1Hz 刷新，扫 6 万行是浪费
        LinkedHashMap(latestIndex)
    }

    /** 每类数据的时间与新鲜度：只给字段不给时间，页面就无法判断"这是不是当前值"。 */
    data class KindMeta(val seq: Long, val wallMs: Long, val sourceTime: String?, val ageMs: Long)

    fun latestMetaByKind(nowMs: Long, freshMs: Long = 10_000L): Map<String, KindMeta> =
        synchronized(lock) {
            val map = LinkedHashMap<String, KindMeta>()
            for (e in buffer.asSequence().filter { it.parsed != null }) {
                map[e.parsed!!.kind] = KindMeta(
                    seq = e.seq,
                    wallMs = e.wallMs,
                    sourceTime = EngineLogParser.logTimeOf(e.raw),
                    ageMs = (nowMs - e.wallMs).coerceAtLeast(0),
                )
            }
            map
        }

    fun status(nowMs: Long): Status = synchronized(lock) {
        Status(
            count = buffer.size,
            capacity = capacity,
            evicted = evicted,
            approxChars = approxChars,
            maxChars = MAX_CHARS,
            matched = matchedCount,
            lastAgeMs = if (lastAtMs == 0L) -1 else (nowMs - lastAtMs).coerceAtLeast(0),
            // 首尾各取一条：覆盖窗口是"缓冲里还剩的最老/最新"，不是"这次采集从何时开始"
            oldestWallMs = buffer.firstOrNull()?.wallMs ?: 0L,
            newestWallMs = buffer.lastOrNull()?.wallMs ?: 0L,
        )
    }

    fun clear() = synchronized(lock) {
        buffer.clear(); evicted = 0; approxChars = 0; matchedCount = 0; lastAtMs = 0; nextSeq = 1
        latestIndex.clear()
        cameraTypeCounts.clear()
        // 清空也是一次会话边界：清空前读到的候选不能再与新会话的候选混在一起比较
        captureSession += 1
    }

    fun toNdjson(rows: List<EngineLogEntry>): String = buildString {
        for (row in rows) {
            append("{\"seq\":").append(row.seq)
            append(",\"t\":").append(row.wallMs)
            append(",\"time\":").append(quote(stamp(row.wallMs)))
            val p = row.parsed
            if (p != null) {
                append(",\"kind\":").append(quote(p.kind))
                append(",\"tag\":").append(quote(p.tag))
                append(",\"fields\":{")
                p.fields.entries.forEachIndexed { i, e ->
                    if (i > 0) append(',')
                    append(quote(e.key)).append(':').append(quote(e.value))
                }
                append('}')
            } else {
                append(",\"kind\":").append(quote("raw"))
                // 未解析行也要能按 tag 检索：以前 3 万行 raw 只能 raw.contains 硬找
                EngineLogParser.tagOf(row.raw)?.let { append(",\"tag\":").append(quote(it)) }
            }
            EngineLogParser.logTimeOf(row.raw)?.let {
                append(",\"logTime\":").append(quote(it))
            }
            append(",\"raw\":").append(quote(row.raw))
            append("}\n")
        }
    }

    private fun quote(s: String): String {
        val b = StringBuilder("\"")
        for (c in s) when (c) {
            '"' -> b.append("\\\"")
            '\\' -> b.append("\\\\")
            '\n' -> b.append("\\n")
            '\r' -> b.append("\\r")
            '\t' -> b.append("\\t")
            else -> if (c < ' ') b.append("\\u%04x".format(c.code)) else b.append(c)
        }
        return b.append('"').toString()
    }

    data class Status(
        val count: Int, val capacity: Int, val evicted: Long,
        val approxChars: Long, val maxChars: Long, val matched: Long, val lastAgeMs: Long,
        /**
         * 缓冲实际覆盖的时间窗（墙钟）。
         *
         * 1125B 实测：6 万行只装了 13 分钟，而 AIDL/广播覆盖 23~24 分钟。
         * 没有这个值，前段"没有引擎数据"会被误判成解析失败。
         */
        val oldestWallMs: Long = 0L,
        val newestWallMs: Long = 0L,
    ) {
        /** 覆盖时长（ms）；0 = 缓冲为空 */
        val coverageMs: Long
            get() = if (oldestWallMs > 0 && newestWallMs >= oldestWallMs) newestWallMs - oldestWallMs else 0L
    }

    internal companion object {
        const val CAPACITY = 60_000
        const val MAX_CHARS = 24_000_000L

        /** 逐行合并的 kind（一车一行）。 */
        private const val KIND_LANE_OBJECTS = "dumpLaneObjects"

        /** 灯态 kind 与它的两个变体标记（与 `EngineLogParser` 的 `variant` 字段同值）。 */
        private const val KIND_TRAFFIC_LIGHT = "trafficLight"
        private const val VARIANT_SD = "sd"
        private const val VARIANT_HD = "hd"

        /**
         * 合并后最多保留多少条车道对象。
         *
         * 实测路口放大场景 `laneCount` 可到 28，但**车道对象**（带 laneID/置信度/类型）
         * 一帧只有 3~8 条；16 是"够用两倍"的上限，超过就标 `laneObjectsTruncated`。
         */
        private const val MAX_LANE_OBJECTS = 16

        /** 同刻多份时保留的其它版本上限（本批实测最多 3 份）。 */
        private const val MAX_ALTERNATIVES = 3

        /**
         * 时间格式化必须是**线程安全**的：导出由多个 HTTP 线程并发触发，
         * 旧的静态 SimpleDateFormat 会互相踩（时间错乱或抛异常）。
         * DateTimeFormatter 是不可变对象，天然安全。
         */
        private val TIME_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")

        fun stamp(ms: Long): String =
            Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(TIME_FORMAT)
    }
}
