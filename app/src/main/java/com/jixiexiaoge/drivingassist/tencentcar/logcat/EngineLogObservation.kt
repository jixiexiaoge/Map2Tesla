package com.jixiexiaoge.drivingassist.tencentcar.logcat

import org.json.JSONObject

/**
 * 引擎日志 → 7714 `route.observations` 的**只读桥**。
 *
 * 2026-11-24。只暴露"看得懂但还不敢拿来控车"的字段：
 * 自车 tpId、它在引导线帧里对应的 group、以及 recommend / area_match_sz / isChanging
 * 这几个交叉验证量。所有键都带 `semantics=unverified_observation_only`，
 * 车端一眼能看出不能当控制输入。
 *
 * ## 红线（写在这里是因为最容易犯）
 *
 * | 绝不能做 | 原因 |
 * | --- | --- |
 * | `current_lane = 自车 group` | 车端 `cluster_renderer.py` 用 `current_lane - 1` 做数组索引，group=496 会越界或高亮到完全错误的车道 |
 * | `isRecommended = (group == modifyToGroup)` | 推荐 ≠ 自车位置；group 是地图车道组 ID，不是"第几条" |
 * | `isChanging → off_route` | 变道 ≠ 偏航，两者是不同事件 |
 *
 * ## 时钟
 *
 * 一律用 `System.nanoTime()/1_000_000`（与 [EngineLogStore.append] 的 `nowMonoMs` 同一时钟）。
 * 换 `currentTimeMillis()` 会让 TTL 校验在改系统时间时失效。
 */
internal object EngineLogObservation {

    /** 只认 2 秒内的帧：引导线 3~5Hz、_ROUTE 5Hz，超过 2 秒说明链路已经断了。 */
    internal const val FRESH_MS = 2_000L

    /** 观察项键名（`route.observations` 下的一级键）。 */
    internal const val KEY = "guide_line_ego"

    /** 定位诊断观察项的键名（与 [KEY] 并列进 `route.observations`） */
    internal const val KEY_DIAG = "position_diagnosis"

    /** HD 变道段观察项键名（2026-11-26） */
    internal const val KEY_SWITCH = "hd_switch_lane"

    /** 车道匹配工作态观察项键名（2026-11-28） */
    internal const val KEY_MATCH_UPDATE = "lane_match_update"

    /** `onLaneMatchResultUpdate` 帧对应的 kind 名（与解析器 `Parsed.kind` 一致） */
    private const val KIND_MATCH_UPDATE = "laneMatchUpdate"

    /**
     * `onLaneMatchResultUpdate` 的保鲜窗。
     *
     * 11/28 样本 33 行 / 约 12 分钟 ≈ 0.05Hz，明显是**触发式**打印，不是周期帧。
     * 用 [FRESH_MS]=2s 会让它常年"不可见"；30s 与 `Switch:` 同档，拿到更长的实测
     * 间隔后再按实测重定。
     */
    private const val MATCH_UPDATE_FRESH_MS = 30_000L

    /**
     * 事件型引擎帧（进出隧道、路线进度）的保鲜窗。
     *
     * 这两类都是"发生了变化才打"，不是周期帧：2 秒窗会让它们在 95% 的时间里不可见。
     * 30 秒与 `Switch:` 同档；过期后字段直接消失，比挂着一份旧值更安全。
     */
    private const val CONTEXT_EVENT_TTL_MS = 30_000L

    /** `Switch:` 帧对应的 kind 名（与解析器 `Parsed.kind` 一致） */
    private const val KIND_SWITCH = "hdSwitchLane"

    /**
     * `Switch:` 的保鲜窗。
     *
     * 与 [FRESH_MS]=2s 不同：`Switch:` 是**事件驱动**（`l()` 在 HD 数据更新时才跑），
     * 更新周期未实测。先用 30s；拿到真实样本后按实测间隔重定，
     * 若确认"每次路线重算才一次"，就改成路线代次绑定而不是继续放大窗口。
     */
    private const val SWITCH_FRESH_MS = 30_000L

    private fun monoNow(): Long = System.nanoTime() / 1_000_000

    /**
     * 生产入口：从全局探针取快照。探针没启动（Shizuku 未授权）时返回 null，
     * 上游 `buildObservations()` 自然少一项，行为安全。
     */
    internal fun guideLineEgo(): JSONObject? {
        val store = EngineLogProbe.instance()?.store ?: return null
        return guideLineEgo(store.latestSnapshotByKind(), monoNow(), store.currentCaptureSession())
    }

    /**
     * 纯函数版本（可单测）：给定"每类最新快照 + 当前单调毫秒"，产出观察对象。
     *
     * 三道闸缺一不可：
     * 1. 两侧都 `complete`（解析器把不一致/截断帧标了 partial）；
     * 2. 两侧都新鲜（`monoMs` 与 now 的差在 [FRESH_MS] 内，且不能是未来时间）；
     * 3. 同一 `captureSession`（采集重连后旧索引不参与比较）。
     */
    internal fun guideLineEgo(
        snaps: Map<String, EngineLogStore.KindSnapshot>,
        nowMonoMs: Long,
        session: Long = -1L,
    ): JSONObject? {
        val lm = snaps["laneMatch"] ?: return null
        val gm = snaps["guideTpidMap"] ?: return null
        if (!lm.complete || !gm.complete) return null
        /*
         * 采集重连后的 0~2 秒里，新旧两帧可能**都来自上一代**：互相相等、都在新鲜窗内，
         * 于是被当当前值发布 —— 违反 `EngineLogStore.beginCaptureSession()` 的契约。
         * `session = -1` 表示调用方不校验（兼容旧调用与单测）。
         */
        if (session >= 0 && (lm.captureSession != session || gm.captureSession != session)) return null

        val ageLm = nowMonoMs - lm.monoMs
        val ageGm = nowMonoMs - gm.monoMs
        if (ageLm !in 0..FRESH_MS || ageGm !in 0..FRESH_MS) return null
        if (lm.captureSession != gm.captureSession) return null

        val ego = lm.fields["lane_TpId"]?.takeIf { EngineLogParser.isRealTpId(it) } ?: return null

        /*
         * 路线对齐：tpId 是"地图车道"，同一 tile 在不同 route 上都可能被引用。
         * 两侧 routeId 都有值却不同 → 这一对数据属于两条路线，命中也没有意义。
         * 任一侧为空（未绑定当前路线）时放行，让 in_guide 如实为 false。
         */
        val lmRid = lm.fields["route0Rid"]?.takeIf { it.isNotBlank() }
        val gmRid = gm.fields["routeId"]?.takeIf { it.isNotBlank() }
        val routeAligned = lmRid == null || gmRid == null || lmRid == gmRid

        var group: String? = null
        if (routeAligned) {
            val n = gm.fields["mapCount"]?.toIntOrNull() ?: 0
            for (i in 0 until n.coerceAtMost(EngineLogParser.MAX_GUIDE_LANES)) {
                if (gm.fields["tp${i}Id"] == ego) {
                    group = gm.fields["tp${i}Group"]
                    break
                }
            }
        }

        val body = JSONObject().apply {
            put("ego_tp", ego)
            put("in_guide", group != null)
            group?.let { put("ego_group", it) }
            gm.fields["modifyFromGroup"]?.takeIf { it.isNotBlank() }?.let {
                put("modify_from_group", it)
            }
            gm.fields["modifyToGroup"]?.takeIf { it.isNotBlank() }?.let {
                put("modify_to_group", it)
            }
            lm.fields["recommend"]?.let { put("recommend_raw", it) }
            lm.fields["area_match_sz"]?.let { put("area_match_sz", it) }
            /*
             * `is_changing` 于 2026-11-25 从这里删除，**2026-11-28 改由独立观察项提供**。
             *
             * 当时删掉的依据是"334 帧 hdLaneMatch 一帧都没解析出 isChanging"，
             * 但根因是**正则漏了空格**（原文 `is_changing_lane: false`，正则写的是
             * `is_changing_lane:(true|false)`），以及这部分行根本不带 `HDLaneMatchResult`
             * 前缀、整行走的是 raw。现在解析器有专门的 `laneMatchUpdate` kind，
             * 走 [KEY_MATCH_UPDATE] 发布，不再挤进这里 —— 两条数据源的节拍不同，
             * 塞进同一个 `age_ms` 会让"新鲜度"说不清。
             */
            laneOffsetRatio(snaps)?.let { put("lane_offset_ratio", it) }
            put("route_aligned", routeAligned)
            /*
             * 取**更旧**的那一侧：观察项的整体新鲜度由最弱的一环决定。
             *
             * 2026-11-28 修 bug：原来是 `minOf` —— age 越大越旧，取 min 拿到的是
             * **更新**的一侧，与注释相反，会低估跨源对齐数据的实际陈旧度，
             * 让车端把"一路 2 秒、一路 1.9 秒"看成"很新"。
             */
            put("age_ms", maxOf(ageLm, ageGm))
            // 语义未核准：明确写清"只能看"，防止后来者拿去控车
            put("semantics", "unverified_observation_only")
        }
        return JSONObject().put(KEY, body)
    }

    /**
     * 车道内横向比例（0..1，0 = 左边界、1 = 右边界）。
     *
     * 1944 实证：`lane_ratio` **3498/3498 帧恒 -1000**（哨兵值），完全不可用；
     * 有效字段是 `ratio`（0.00~1.00，p50=0.25、p90=0.83、mean=0.38）。
     *
     * 哨兵/越界一律当 null —— 把 -1000 当"靠左"会让偏移显示一直贴着左边界。
     */
    internal fun laneOffsetRatio(snaps: Map<String, EngineLogStore.KindSnapshot>): Float? {
        val s = snaps["laneMatch"] ?: return null
        if (!s.complete) return null
        val r = s.fields["ratio"]?.toFloatOrNull() ?: return null
        return r.takeIf { it.isFinite() && it in 0f..1f }
    }

    /**
     * 定位诊断观察项：**吸附偏移米数**（`originPosition` → `routeMatchPosition`）。
     *
     * 1944 实证：偏移 p50 3.22m / p90 10.52m / max 16.43m；>10m 占 84/731 帧（11.5%），
     * 且集中在 `remain=0` 的路口瞬时 —— 也就是说"自车车道突然跳一格"的时刻，
     * 常常就是定位正在被吸附。这个数字能把"数据跳变"和"定位跳变"分开。
     *
     * 只进 `route.observations`：不进 `vehicle.*`、不进控车、不进 7714。
     */
    /**
     * HD 变道段观察项（2026-11-26）。
     *
     * ## 只发布"能确定归属"的东西
     * - 帧里**恰好 1 条** switchInfo → 无歧义，发布 `dir` / `dist_m` / `event_type`；
     * - **多条** → 只发布会条数与事件统计，**不发布单个 `dir`**
     *   （哪条是自车车道尚未核准，发布一个 `dir` 等于在猜）。
     *
     * `ego_ref_equals` 只是**证据位**：`laneRef` 是地图车道 ID，与 `lane_TpId`
     * 是否同一命名空间未核准，所以它不作为任何判据。
     */
    internal fun switchLane(): JSONObject? {
        val store = EngineLogProbe.instance()?.store ?: return null
        return switchLane(store.latestSnapshotByKind(), store.currentCaptureSession(), monoNow())
    }

    internal fun switchLane(
        snaps: Map<String, EngineLogStore.KindSnapshot>,
        session: Long,
        nowMonoMs: Long,
    ): JSONObject? {
        val sw = snaps[KIND_SWITCH] ?: return null
        if (!sw.complete || sw.monoMs <= 0) return null
        if (session >= 0 && sw.captureSession != session) return null
        if (nowMonoMs - sw.monoMs !in 0..SWITCH_FRESH_MS) return null

        val count = sw.fields["switchCount"]?.toIntOrNull() ?: return null
        val body = JSONObject().apply {
            put("item_count", count)
            put("empty_frame", sw.fields["emptyFrame"] == "1")
            sw.fields["rampCount"]?.let { put("ramp_count", it) }
            sw.fields["forbidCount"]?.let { put("forbid_count", it) }
            sw.fields["dirSet"]?.takeIf { it.isNotBlank() }?.let { put("dir_set", it) }
            if (count == 1) {
                sw.fields["sw0Dir"]?.let { put("dir", it) }
                sw.fields["sw0Dist"]?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { put("dist_m", it) }
                sw.fields["sw0Event"]?.let { put("event_type", it) }
                sw.fields["sw0GeoWay"]?.let { put("geo_way", it) }
                sw.fields["sw0Lane"]?.takeIf { it.isNotBlank() }?.let { put("lane_ref", it) }
                // 仅作证据：与自车 tpId 是否字符串相等（命名空间未核准，不作判据）
                val ego = snaps["laneMatch"]?.fields?.get("lane_TpId")
                put("ego_ref_equals", ego != null && ego == sw.fields["sw0Lane"])
            }
            put("age_ms", nowMonoMs - sw.monoMs)
            put("semantics", "unverified_observation_only")
        }
        return JSONObject().put(KEY_SWITCH, body)
    }

    /**
     * 车道匹配工作态观察项（`LaneLineLevelGuideHelper: onLaneMatchResultUpdate`，2026-11-28）。
     *
     * 11/28 样本里这类行有 33 条，全部落在 `raw`：它们**不带** `HDLaneMatchResult` 前缀，
     * 所以旧的 `parseHdLaneMatch` 分支从来没匹配过；而 `EngineLogObservation` 在
     * 2026-11-25 还据此把 `is_changing` 删了（误判成"引擎不打这个字段"）。
     *
     * ## 红线不变
     *
     * `is_changing_lane=true` **绝不等于**偏航，也**绝不**能拿去做变道/撤引导的判据。
     * 它是"引擎自己认为正在变道"，而 `off_route` 是"车不在路线上"——两件事。
     * 这里只发布，语义标 `unverified_observation_only`。
     */
    internal fun laneMatchUpdate(): JSONObject? {
        val store = EngineLogProbe.instance()?.store ?: return null
        return laneMatchUpdate(store.latestSnapshotByKind(), store.currentCaptureSession(), monoNow())
    }

    internal fun laneMatchUpdate(
        snaps: Map<String, EngineLogStore.KindSnapshot>,
        session: Long,
        nowMonoMs: Long,
    ): JSONObject? {
        val snap = snaps[KIND_MATCH_UPDATE] ?: return null
        if (!snap.complete || snap.monoMs <= 0) return null
        if (session >= 0 && snap.captureSession != session) return null
        if (nowMonoMs - snap.monoMs !in 0..MATCH_UPDATE_FRESH_MS) return null

        val body = JSONObject().apply {
            snap.fields["matchMode"]?.let { put("match_mode", it) }
            snap.fields["matchStatus"]?.let { put("match_status", it) }
            snap.fields["isChangingLane"]?.let { put("is_changing_lane", it == "true") }
            put("age_ms", nowMonoMs - snap.monoMs)
            put("semantics", "unverified_observation_only")
        }
        if (body.length() <= 2) return null // 只有 age/semantics = 什么都没解析到
        return JSONObject().put(KEY_MATCH_UPDATE, body)
    }

    /** 引擎上下文观察项键名（隧道/室内 + 纵向加速度 + 路线进度，2026-11-28）。 */
    internal const val KEY_CONTEXT = "engine_context"

    /**
     * 引擎上下文观察项：三路**互相独立**的只读事实。
     *
     * 为什么合成一个键而不是三个：这三条都是"解释现象"的旁证（定位为什么降级、
     * 速度为什么冻住、还剩多少路），单独成键会让 `route.observations` 越来越长；
     * 每块各自带 `age_ms`，消费方按块判新鲜。
     *
     * - `indoor`（`HandleIndoorLocation`）：地库/长隧道里 GNSS 失锁的直接证据；
     * - `accel`（`track_service.cc:457`）：融合定位的纵向加速度，可交叉验证
     *   48 定位速度是否"冻结"（last == cur 连续多帧）；
     * - `route_progress`（`updateRouteConditionPos`）：UI 层的总里程/已行驶里程，
     *   与 AIDL 的"下一段"距离是两个口径。
     *
     * 全部只进 `route.observations`，不进 `vehicle.*`、不进控车。
     */
    internal fun engineContext(): JSONObject? {
        val store = EngineLogProbe.instance()?.store ?: return null
        return engineContext(store.latestSnapshotByKind(), store.currentCaptureSession(), monoNow())
    }

    internal fun engineContext(
        snaps: Map<String, EngineLogStore.KindSnapshot>,
        session: Long,
        nowMonoMs: Long,
    ): JSONObject? {
        val body = JSONObject()
        fun fresh(kind: String, ttlMs: Long): EngineLogStore.KindSnapshot? =
            snaps[kind]?.takeIf {
                it.complete && it.captureSession == session && it.monoMs > 0 &&
                    nowMonoMs - it.monoMs in 0..ttlMs
            }

        /*
         * 室内/地库：`is_indoor` 是判据，**不是** building_id —— 室外时 id 本来就是空串。
         * 30 秒窗：进出隧道是低频事件，2 秒窗会让它几乎永远不可见。
         */
        fresh("indoorState", CONTEXT_EVENT_TTL_MS)?.let { snap ->
            JSONObject().apply {
                snap.fields["isIndoor"]?.let { put("is_indoor", it == "1") }
                snap.fields["isMapfreeIndoor"]?.let { put("is_mapfree_indoor", it == "1") }
                snap.fields["buildingId"]?.takeIf { it.isNotBlank() }?.let { put("building_id", it) }
                snap.fields["floorName"]?.takeIf { it.isNotBlank() }?.let { put("floor", it) }
                put("age_ms", nowMonoMs - snap.monoMs)
            }.let { if (it.length() > 1) body.put("indoor", it) }
        }

        // 纵向加速度：周期帧（~1Hz），5 秒窗
        fresh("trackAccel", FRESH_MS * 2)?.let { snap ->
            JSONObject().apply {
                snap.fields["curSpeedMps"]?.toDoubleOrNull()?.takeIf { it.isFinite() }
                    ?.let { put("cur_speed_mps", it) }
                snap.fields["lastSpeedMps"]?.toDoubleOrNull()?.takeIf { it.isFinite() }
                    ?.let { put("last_speed_mps", it) }
                snap.fields["lastAccMps2"]?.toDoubleOrNull()?.takeIf { it.isFinite() }
                    ?.let { put("last_acc_mps2", it) }
                snap.fields["accSpeedCnt"]?.toIntOrNull()?.let { put("acc_count", it) }
                /*
                 * 速度冻结：last == cur。连续多帧相等时 48 的定位速度大概率没在更新，
                 * 这个布尔让下游不必自己比较两个浮点。
                 */
                val cur = snap.fields["curSpeedMps"]?.toDoubleOrNull()
                val last = snap.fields["lastSpeedMps"]?.toDoubleOrNull()
                if (cur != null && last != null) put("speed_frozen", cur == last)
                put("age_ms", nowMonoMs - snap.monoMs)
            }.let { if (it.length() > 1) body.put("accel", it) }
        }

        // 路线进度：事件帧（每段/每次 tick 打一条），30 秒窗
        fresh("routeConditionPos", CONTEXT_EVENT_TTL_MS)?.let { snap ->
            JSONObject().apply {
                snap.fields["totalDistanceM"]?.toIntOrNull()?.takeIf { it > 0 }
                    ?.let { put("total_m", it) }
                snap.fields["passedDistanceM"]?.toIntOrNull()?.takeIf { it >= 0 }
                    ?.let { put("passed_m", it) }
                snap.fields["remainDistanceM"]?.toIntOrNull()?.takeIf { it >= 0 }
                    ?.let { put("remain_m", it) }
                put("age_ms", nowMonoMs - snap.monoMs)
            }.let { if (it.length() > 1) body.put("route_progress", it) }
        }

        if (body.length() == 0) return null
        body.put("semantics", "unverified_observation_only")
        return JSONObject().put(KEY_CONTEXT, body)
    }

    internal fun positionDiagnosis(): JSONObject? {
        val store = EngineLogProbe.instance()?.store ?: return null
        return positionDiagnosis(store.latestSnapshotByKind(), monoNow(), store.currentCaptureSession())
    }

    internal fun positionDiagnosis(
        snaps: Map<String, EngineLogStore.KindSnapshot>,
        nowMonoMs: Long,
        session: Long = -1L,
    ): JSONObject? {
        val snap = snaps["diagnosis"] ?: return null
        if (!snap.complete || snap.monoMs <= 0) return null
        // 跨采集会话的旧帧不能当当前值（-1 = 调用方不校验）
        if (session >= 0 && snap.captureSession != session) return null
        if (nowMonoMs - snap.monoMs !in 0..FRESH_MS) return null

        /*
         * 二次防御（2026-11-26）：解析层已把坏帧标 partial，但这里再挡一层 ——
         * 旧快照、绕过解析的路径、以及"解析器将来放宽"都可能把 (0,0) 送到这里。
         * 一旦漏过，会算出约 1288 万米的吸附偏移写进 7714 observations。
         */
        val routeLng = snap.fields["routeLng"]?.toDoubleOrNull() ?: return null
        val routeLat = snap.fields["routeLat"]?.toDoubleOrNull() ?: return null
        if (kotlin.math.abs(routeLng) <= MIN_VALID_COORD || kotlin.math.abs(routeLat) <= MIN_VALID_COORD) {
            return null
        }
        if (snap.fields["roadName"].isNullOrBlank()) return null

        val offset = snapOffsetM(snap.fields) ?: return null
        val body = JSONObject().apply {
            put("snap_offset_m", String.format(java.util.Locale.US, "%.2f", offset))
            put("snap_large", offset > 10f)
            snap.fields["roadName"]?.takeIf { it.isNotBlank() }?.let { put("road_name", it) }
            snap.fields["nextIntersectionRemainDistanceM"]?.let { put("next_int_remain_m", it) }
            snap.fields["laneMatchResult"]?.let { put("lane_match_result", it) }
            // 2026-11-26：隧道/入口提示类（1126 日志出现 4）；语义未反编译确认，只留证
            snap.fields["showHintType"]?.let { put("show_hint_type", it) }
            put("age_ms", nowMonoMs - snap.monoMs)
            put("semantics", "unverified_observation_only")
        }
        return JSONObject().put(KEY_DIAG, body)
    }

    /**
     * `origin`（GNSS 原始）→ `route`（吸附到路线）的米距。
     *
     * 用等距投影就够：两点只差几米到几十米，纬度 31° 附近经度的 cos 因子必须带上，
     * 否则东西向会高估约 15%。
     */
    private fun snapOffsetM(f: Map<String, String>): Float? {
        val ol = f["originLng"]?.toDoubleOrNull() ?: return null
        val oa = f["originLat"]?.toDoubleOrNull() ?: return null
        val rl = f["routeLng"]?.toDoubleOrNull() ?: return null
        val ra = f["routeLat"]?.toDoubleOrNull() ?: return null
        val dx = (rl - ol) * 111_320.0 * Math.cos(Math.toRadians((oa + ra) / 2.0))
        val dy = (ra - oa) * 110_574.0
        // 超过 1km 的"吸附偏移"不是偏移，是坏帧（正常 p90 只有 10.5m）
        return kotlin.math.hypot(dx, dy).toFloat().takeIf { it.isFinite() && it <= MAX_SNAP_OFFSET_M }
    }

    /** 坐标绝对值下限：`(0,0)` 是脱导哨兵 */
    private const val MIN_VALID_COORD = 1.0

    /** 吸附偏移上限：与 `EngineLogParser` 的 partial 判据同口径 */
    private const val MAX_SNAP_OFFSET_M = 1000f
}
