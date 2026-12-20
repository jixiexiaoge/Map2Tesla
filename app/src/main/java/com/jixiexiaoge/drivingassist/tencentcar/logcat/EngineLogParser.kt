package com.jixiexiaoge.drivingassist.tencentcar.logcat

import kotlin.math.roundToInt

/**
 * 引擎层 logcat 解析器（纯函数，无 Android 依赖，便于单测）。
 *
 * 只解析"AIDL 通道拿不到、logcat 独有"的重要导航字段，字段来源全部来自
 * 2026-11-22 OPPO 真机实测样本 `OPPO日志开关生效实测_20261122_1719.logcat.txt`：
 *
 * - `_NaviDataCollector` / `navi_data_collector.cc` → 摄像头 + 距离 dis（AIDL cameraInfoList 无距离）
 * - `_ROUTE` / `route_data_processor_manager.cc` → lane_mode/lane/index（车道级匹配态）
 * - `PanguNaviScene` / `traffic_light_manager.cc` → is_hd + 灯态（SD/HD 双份）
 * - `_LightCountDown` → is_hd 成对推送 + 倒计时
 * - `NaviDiagnosisManager` → DiagnosisInfo 诊断快照
 *
 * 原则：解析失败返回 null，不臆造值；只透传日志里真实出现的原始码，
 * 语义（如 lane_mode=-16 是什么）不做未经核准的映射。
 */
internal object EngineLogParser {

    /** 一条被识别的引擎数据（结构化 + 原文），用于 8877 页面与 NDJSON。 */
    data class Parsed(
        val kind: String,
        val tag: String,
        val time: String,
        val fields: Map<String, String>,
        val raw: String,
    )

    /** 解析一行 logcat（threadtime 格式：`MM-DD HH:mm:ss.SSS pid tid L Tag: msg`）。 */
    fun parse(line: String): Parsed? {
        if (line.isBlank() || line.startsWith("---------")) return null
        val (time, tag, msg) = splitThreadtime(line) ?: return null
        return when {
            /*
             * 引导线拓扑（2026-11-24）：logcat 独占，AIDL 没有等价出口。
             *
             * 必须排在 _NaviDataCollector 的其它分支**之前**：同 tag 下按正文关键字区分，
             * 将来若正文里同时出现 CameraBubbleData 字样，也不会被摄像头解析器吃掉。
             */
            tag == "_NaviDataCollector" && msg.contains("SetGuideLineData") ->
                parseGuideLine(time, tag, msg)

            msg.contains("CameraBubbleData", ignoreCase = true) ||
                (tag == "_NaviDataCollector" && msg.contains("AddCameraData")) ->
                parseCamera(time, tag, msg)

            msg.contains("lane_mode:") && (tag == "_ROUTE" || msg.contains("UpdateHighFreqLocInfo")) ->
                parseLaneMatch(time, tag, msg)

            msg.contains("traffic light info:", ignoreCase = true) ||
                (tag == "PanguNaviScene" && msg.contains("BroadcastTrafficLightInfo")) ->
                parseTrafficLight(time, tag, msg)

            tag == "_LightCountDown" || (msg.contains("light_count_down") && msg.contains("is_hd:")) ->
                parseLightCountDown(time, tag, msg)

            tag == "NaviDiagnosisManager" || msg.contains("DiagnosisInfo:") ->
                parseDiagnosis(time, tag, msg)

            // ---- 2026-11-22 扩容：以下 6 个 tag 都是 AIDL 没有出口的 ----
            /*
             * track_service 的四类行**共用同一个函数名**（OnMatchPosUpdate），
             * 以前按函数名一刀切 → :286/:310/:318 也被当成定位帧，
             * 实测 20 秒 80 行里 60 行是误报。这里按字段特征分流。
             */
            tag == "Pangu" && msg.contains("track_service.cc") ->
                parseTrackService(time, tag, msg)

            tag == "Pangu" && msg.contains("scene_resource.cc") && msg.contains("UpdateRemainInfo") ->
                parseRemainInfo(time, tag, msg)

            tag == "Pangu" && msg.contains("UpdateTrafficLightCountdown") ->
                parseLightControl(time, tag, msg)

            tag == "MapBiz_NAV" && msg.contains("OnHDNaviDataUpdateInner") ->
                parseHdNavi(time, tag, msg)

            tag == "MapBiz_NAV" && msg.contains("UpdateGuidanceSegmentInfoCom") ->
                parseMatchSnapshot(time, tag, msg)

            tag == "MapBiz_NAV" && msg.contains("UpdateLocationAndFrameRate") ->
                parseFrameRate(time, tag, msg)

            tag == "PanguNaviScene" && msg.contains("support_lane_match_mode") ->
                parseLaneCapability(time, tag, msg)

            tag == "PanguNaviScene" && msg.contains("guide_area_info") ->
                parseGuideArea(time, tag, msg)

            tag == "PanguNaviScene" && msg.contains("OnCameraEnlarge") ->
                parseCameraEnlarge(time, tag, msg)

            /*
             * ---- 2026-11-28：两条以前整行走 raw 的 PanguNaviScene 行 ----
             *
             * 都放在通用分支（`freedPos:{` / `matchPos:{`）**之前**：
             * 一旦正文里同时出现那些标记，when 是先命中先赢，排在后面就永远拿不到。
             */
            tag == "PanguNaviScene" && msg.contains("OnUpdateDistanceToTarget") ->
                parseTargetDistance(time, tag, msg)

            tag == "PanguNaviScene" && msg.contains("HandleIndoorLocation") ->
                parseIndoorState(time, tag, msg)

            tag == "LaneLineLevelGuideHelper" && msg.contains("HDLaneMatchResult") ->
                parseHdLaneMatch(time, tag, msg)

            /*
             * ---- 2026-11-28：`onLaneMatchResultUpdate` 摘要行 ----
             *
             * 必须排在 `HDLaneMatchResult` 之后：带对象 dump 的那条信息更全，优先它。
             * 这条行的真实形状是 `mLaneMatchMode: 2 ,mLaneMatchStatus: true ,
             * is_changing_lane: false` —— **冒号后有空格**，旧正则 `is_changing_lane:(true|false)`
             * 因此从未命中，EngineLogObservation 还据此误删了 is_changing 字段。
             */
            tag == "LaneLineLevelGuideHelper" && msg.contains("onLaneMatchResultUpdate") ->
                parseLaneMatchUpdate(time, tag, msg)

            /*
             * ---- 2026-11-24 引导区中心匹配（跨路口防串数据的判据）----
             *
             * 必须排在下面的 `freedPos:{` / `matchPos:{` 分支之前：同一行正文里
             * 同时带 `freedPos:{...}`，否则会被 parseDumpPos 当成定位帧吃掉，
             * `matchIdx / guideAreaId` 永远进不来（Kotlin when 命中即止）。
             */
            tag == "PanguNaviScene" && msg.contains("DumpGuideAreaCenterMatchResult") ->
                parseGuideAreaCenter(time, tag, msg)

            // ---- 2026-11-23 行驶态：DumpLaneMatchResult 四行组 + 灯态原始源 ----
            tag == "PanguNaviScene" && msg.contains("hdLaneMatchResult.lanes:") ->
                parseDumpLaneObjects(time, tag, msg)

            tag == "PanguNaviScene" && msg.contains("freedPos:{") ->
                parseDumpPos(time, tag, msg, "dumpFreePos", "freedPos")

            tag == "PanguNaviScene" && msg.contains("matchPos:{") ->
                parseDumpPos(time, tag, msg, "dumpMatchPos", "matchPos")

            tag == "PanguNaviScene" && msg.contains("laneCount:") && msg.contains("workMode:") ->
                parseDumpLaneSummary(time, tag, msg)

            tag == "PanguNaviScene" && msg.contains("OnLocationUpdate") && msg.contains("timestamp_ms:") ->
                parseLightMgrSpeed(time, tag, msg)

            tag == "PanguNaviScene" && msg.contains("light_status:") && msg.contains("confidence_level:") ->
                parseLightRaw(time, tag, msg)

            tag == "PanguNaviScene" && msg.contains("callback_type:") && msg.contains("light_list_size:") ->
                parseLightUpdate(time, tag, msg)

            tag == "Pangu" && msg.contains("hd_status_str:") ->
                parseHdResourceStatus(time, tag, msg)

            tag == "_NaviDataCollector" && msg.contains("AddHDTrafficBubbleData") ->
                parseHdTrafficBubble(time, tag, msg)

            tag == "MapBiz_NAV" && msg.contains("UpdateNaviGuidanceSegmentInfo") && msg.contains("road_match:") ->
                parseRoadMatchQuality(time, tag, msg)

            /*
             * ---- 2026-11-24 引导段摘要 ----
             *
             * 与上面分支互斥（`road_match:`），与 `UpdateGuidanceSegmentInfoCom`
             * 也不是同一行：后者是 map_biz_instance_impl.cc:1600 的完整 MatchLocationInfo，
             * 这里是 :1383 的引导段摘要，字段集完全不同。放在 road_match 之后，
             * 保证"带 road_match 的帧仍归匹配质量卡"这条既有行为不变。
             */
            tag == "MapBiz_NAV" && msg.contains("UpdateNaviGuidanceSegmentInfo") &&
                !msg.contains("road_match:") ->
                parseGuidanceSegment(time, tag, msg)

            tag == "NaviGuideFragment" && msg.contains("updateRouteConditionPos") ->
                parseRouteConditionPos(time, tag, msg)

            tag == "NaviGuideFragment" && msg.contains("showGuideInfoView") ->
                parseGuideInfo(time, tag, msg)

            /*
             * ---- 2026-11-23 云控开关快照 ----
             *
             * 这一组只回答"为什么某条数据拿不到"，**不产出任何导航数据**。
             * 顺序有讲究：`channel_config` 的 HTTP 行必须排在下面的
             * `tag == "PanGuHttpImpl_pangu" -> parseLightHttp` 之前，否则会被它无条件吃掉
             * （那个分支没有正文条件，灯服务与云控两类日志原本混在 lightHttp 里）。
             */
            tag == "RouteCalculateModel" && msg.contains("enableLinkInfo") ->
                parseLinkSwitch(time, tag, msg, "enableLinkInfo")

            tag == "Route" && msg.contains("IsEnableLinkInfo") ->
                parseLinkSwitch(time, tag, msg, "IsEnableLinkInfo")

            tag == "BaseConfig" && msg.contains("useTaa") ->
                parseTaaSwitch(time, tag, msg)

            tag == "Pangu" && msg.contains("cloud_config_manager.cc") && msg.contains("originSign:") ->
                parseCloudSign(time, tag, msg)

            tag == "Pangu" && msg.contains("cloud_config_manager.cc") && msg.contains("req_url =") ->
                parseCloudReq(time, tag, msg)

            tag == "Pangu" && msg.contains("pangu_api.cc") && msg.contains("configKey =") ->
                parseCloudKey(time, tag, msg)

            tag == "PanGuHttpImpl_pangu" && msg.contains("channel_config") ->
                parseCloudHttp(time, tag, msg)

            tag == "PanGuHttpImpl_pangu" ->
                parseLightHttp(time, tag, msg)

            tag == "_RouteDataProcessorManager" && msg.contains("hd_turn_arrow_data_mgr") ->
                parseHdTurnArrow(time, tag, msg)

            /*
             * ---- HD 变道段（`HdNaviDataManager`，2026-11-26）----
             *
             * 同一 tag 下还有 `LaneGroup:` / `version info` / `dispatchHdNaviData` 等十余种行，
             * 必须按正文前缀区分：`EngineLogStore.latestIndex` 是**按 kind 覆盖**的，
             * 不区分会让后到的杂行把 `Switch:` 字段冲掉。
             */
            tag == "HdNaviDataManager" && msg.contains("Switch:") ->
                parseSwitchLane(time, tag, msg)

            /*
             * `l()` 是否真的跑过的最硬证据。只回答"级别开了没、数据到了没"，不产出导航字段。
             */
            tag == "HdNaviDataManager" && msg.contains("ugsGuideExtRes size is") ->
                parseUgsSize(time, tag, msg)

            /*
             * `curRouteId: <main>, curReqUgsRouteId: <ugs>`：`Switch:` 行本身不带 routeId，
             * 偏航/重算后无法判"这帧属于哪条路线"。单独成 kind，由 8088 并排显示；
             * **不在解析层做拼接**（解析器是无状态 object，缓存上一条会污染单测）。
             */
            tag == "HdNaviDataManager" && msg.contains("curRouteId:") ->
                parseHdRouteId(time, tag, msg)

            /*
             * ---- `r()` 门禁链（2026-11-27）----
             *
             * `r()` 是 `Switch:` 能否产出的**唯一闸门**，它有 5 条独立 TLog.d，
             * 每条对应一种"没有数据"的成因。以前只能人扒日志猜，现在直接读数。
             *
             * `isNeedUpdateRoute` 是第一判据（它自带 dist，是最后一道门的输入）；
             * 其余三条是"直接短路"，用 `endsWith` 是因为腾讯打的就是完整裸串。
             * 若将来 TLog 加了前缀导致 `endsWith` 不中，改成 `contains` 即可。
             */
            tag == "HdNaviDataManager" && msg.contains("isNeedUpdateRoute") ->
                parseHdGateDist(time, tag, msg)

            tag == "HdNaviDataManager" && msg.trimEnd().endsWith("ugs is null!") ->
                parseHdGateFlag(time, tag, msg, "NO_UGS")

            tag == "HdNaviDataManager" && msg.trimEnd().endsWith("end index invalid!") ->
                parseHdGateFlag(time, tag, msg, "COOR_IDX_INVALID")

            tag == "HdNaviDataManager" && msg.trimEnd().endsWith("shapePoints invalid") ->
                parseHdGateFlag(time, tag, msg, "SHAPE_POINTS_INVALID")

            /*
             * `LaneGroup:<ref>,<ref>,…`：**整条路线**的车道组序列（vMapIntervals 逐点），
             * 与 `Switch:` 是同一次 `l()` 的相邻两行（LaneGroup 先、Switch 后）。
             * 只存长度与首末若干条 —— 整串可达数百个 ref，全存会挤爆单行上限。
             */
            tag == "HdNaviDataManager" && msg.contains("LaneGroup:") ->
                parseLaneGroup(time, tag, msg)

            /*
             * ---- 开关自身（2026-11-27）----
             *
             * 只回答"按钮点下去，广播到底送到没有"，不产出任何导航字段。
             * 为什么靠这两行：
             * - `LogcatHelperBroadcastReceiver` 收到补助广播后第一行就是 **TLog.e**，
             *   E 级不受日志级别影响 → 它出现 = 广播确实送达并执行了；
             * - `DebugBroadcastReceiver` 的 onReceive 是 TLog.d，级别开了才出现 →
             *   它出现 = 主开关生效过。
             * 两者都不出现，就说明卡在"没送到"，而不是"级别没开"。
             */
            tag == "LogcatHelperBroadcastReceiver" && msg.contains("onReceive, componentName") ->
                parseLogSwitch(time, tag, msg, "logcat")

            tag == "DebugBroadcastReceiver" && msg.contains("onReceive, action:") ->
                parseLogSwitch(time, tag, msg, "debug")

            else -> null
        }
    }

    /** 取日志行自身的时间前缀（`MM-DD HH:mm:ss.SSS`）；入库时间不是日志时间。 */
    fun logTimeOf(line: String): String? = splitThreadtime(line)?.first

    /** 取 tag（采集端做正文过滤时复用，避免再写一份正则）。 */
    fun tagOf(line: String): String? = splitThreadtime(line)?.second

    /** 拆 threadtime 前缀，返回 (时间, tag, 消息)。 */
    internal fun splitThreadtime(line: String): Triple<String, String, String>? {
        // 形如：11-22 17:19:39.643  27660 29127 E _NaviDataCollector: [xxx]...
        val m = THREADTIME.find(line) ?: return null
        val time = "${m.groupValues[1]} ${m.groupValues[2]}"
        val tag = m.groupValues[3].trim()
        val msg = m.groupValues[4].trimStart()
        return Triple(time, tag, msg)
    }

    private fun parseCamera(time: String, tag: String, msg: String): Parsed? {
        // sample: key:camera_0,st:1,type:3,:snap_text:多人被拍,dis:72.952700,is_large:1,is_speed_test:0,prio:300
        val fields = LinkedHashMap<String, String>()
        // 电子眼位置/覆盖方向只在 logcat 里有，AIDL 完全没有；空名称归一成"无"，避免页面空白
        fields["snapText"] = grab(msg, "snap_text:", ",", "snapText")?.takeIf { it.isNotBlank() } ?: "无"
        grab(msg, "dis:", ",", "disM")?.let { fields["disM"] = it }
        grab(msg, "type:", ",", "type")?.let { fields["type"] = it }
        grab(msg, "prio:", ",", "prio")?.let { fields["prio"] = it }
        grab(msg, "is_speed_test:", ",", "isSpeedTest")?.let { fields["isSpeedTest"] = it }
        grab(msg, "key:", ",", "key")?.let { fields["key"] = it }
        CAM_SIZE.find(msg)?.let { fields["camerasSize"] = it.groupValues[1] }
        CAM_POINTS.find(msg)?.let {
            fields["pointsCount"] = it.groupValues[1]
            fields["point1"] = it.groupValues[2] + "," + it.groupValues[3]
        }
        CAM_LINEVEC.find(msg)?.let {
            // 原文是两个三维点 (x1,y1,z1, x2,y2,z2)：终点必须取第 5/6 个分量，
            // 旧实现只读前四个，拼出的是 (x1,y1)→(z1,x2)，完全是错的线。
            fields["lineVecStart"] = it.groupValues[1] + "," + it.groupValues[2]
            // 两个三维点：(x1,y1,z1, x2,y2,z2) → 终点取第 4/5 个分量（z 被丢弃）
            fields["lineVecEnd"] = it.groupValues[4] + "," + it.groupValues[5]
            fields["lineVec1"] = fields["lineVecStart"] + "→" + fields["lineVecEnd"]
            fields["lineVecRaw6"] = it.groupValues.drop(1).take(6).joinToString(",")
        }
        if (fields.isEmpty()) return null
        return Parsed("camera", tag, time, fields, msg)
    }

    private fun parseLaneMatch(time: String, tag: String, msg: String): Parsed? {
        /*
         * `_ROUTE` 是车道级唯一可用源（5 Hz / 42 字段）。以前只取 9 个状态码，
         * 把"哪条是主路线 / 哪个引导区 / 什么摄像头模板"全丢了。
         * 这里补齐全局字段 + 逐 k 段（最多 3 条候选路线）+ 尾部 guard/recommend。
         */
        val fields = LinkedHashMap<String, String>()
        /*
         * `lane_ratio` 实测 **3498/3498 帧恒 -1000**（哨兵值），保留解析只为排障对照；
         * **车道内偏移请用 `ratio`**（0..1，p50=0.25），消费点在 `EngineLogObservation.laneOffsetRatio()`。
         */
        for (key in listOf(
            "lane_mode", "lane_k", "lane_vec", "index", "laneCntConf", "laneNumConf",
            "ratio", "display_type", "slop", "lane_ratio", "free_pos_lane_num",
        )) {
            grab(msg, "$key:", ",", key)?.let { fields[key] = it }
        }
        /*
         * `area_match_sz` 后面紧跟 `;k:0,...`，用逗号截止会吃进 `;k:0`。
         * 只改这一个字段的规则（不动通用 grab）：截到分号，且区分 缺失/空/非法/合法 0。
         */
        AREA_MATCH_SZ.find(msg)?.let { m ->
            val raw = m.groupValues[1].trim()
            fields["areaMatchSzRaw"] = raw
            when {
                raw.isEmpty() -> fields["areaMatchSzState"] = "empty"
                raw.toIntOrNull() != null -> fields["area_match_sz"] = raw
                else -> fields["areaMatchSzState"] = "invalid"
            }
        }
        grab(msg, "lane:", ",", "lane")?.let { fields["lane"] = it }
        grab(msg, "lane_TpId:", ",", "lane_TpId")?.let { fields["lane_TpId"] = it }
        grab(msg, "frequency:", ",", "frequency")?.let { fields["frequency"] = it }
        // 匹配航向 vs 自由航向：差得多说明没吸附到车道
        grab(msg, "laneMatchedPos_course:", ",", "mc")?.let { fields["matchedCourse"] = it }
        grab(msg, "freedPos_course:", ",", "fc")?.let { fields["freeCourse"] = it }

        // 逐路线段：k:0 ..., k:1 ..., k:2 ...（用 k: 位置切段，避免正则跨段误匹配）
        val segments = splitRouteSegments(msg)
        fields["routeCount"] = segments.size.toString()
        segments.take(3).forEachIndexed { i, seg ->
            grab(seg, "rid:", ",", "rid")?.let { fields["route${i}Rid"] = it }
            grab(seg, "main:", ",", "main")?.let { fields["route${i}Main"] = it }
            grab(seg, "mode:", ",", "mode")?.let { fields["route${i}Mode"] = it }
            grab(seg, "area:", ",", "area")?.let { fields["route${i}Area"] = it }
            grab(seg, "mat_idx:", ",", "mi")?.let { fields["route${i}MatIdx"] = it }
            grab(seg, "laneMatchedPos_course:", ",", "mc")
                ?.let { fields["route${i}Course"] = it }
        }

        GRAB_OBSTACLE.find(msg)?.let { fields["obstacleSize"] = it.groupValues[1] }
        GRAB_GUARD_STYLE.find(msg)?.let { fields["guardStyle"] = it.groupValues[1] }
        GRAB_GUARD_CAMERA.find(msg)?.let { fields["guardCameraType"] = it.groupValues[1] }
        GRAB_RECOMMEND.find(msg)?.let { fields["recommend"] = it.groupValues[1] }
        /*
         * `recommend:2{routeId:…,areaId:…,index:…,lng,lat,alt,time:…},{…}`
         *
         * 冒号前的 2 是**候选对象个数**，不是车道序号；后面跟 candidates。
         * 只取第一个候选的 routeId 作"这条候选属于哪条路线"的旁证，坐标不进任何几何。
         */
        RECOMMEND_ROUTE.find(msg)?.let { fields["recommendRouteId0"] = it.groupValues[1] }

        if (fields.isEmpty()) return null
        return Parsed("laneMatch", tag, time, fields, msg)
    }

    /** 把 `_ROUTE` 一行按 `k:` 切成逐路线段（每段到下一个 `k:` 或 `obstacle-sz` 为止）。 */
    private fun splitRouteSegments(msg: String): List<String> {
        // ";k:0," 才是路线段起点：`lane_k:0,` 里也有 "k:0,"，必须带分号
        val marks = ROUTE_SEG_MARK.findAll(msg).map { it.range.first + 1 }.toList()
        if (marks.isEmpty()) return emptyList()
        val endAll = msg.indexOf("obstacle-sz").let { if (it > 0) it else msg.length }
        return marks.mapIndexed { i, start ->
            val stop = marks.getOrNull(i + 1) ?: endAll
            msg.substring(start, minOf(stop, endAll))
        }
    }

    /**
     * 灯态解析：**按括号层级绑定气泡**，不再把整行展平。
     *
     * 已确认的两个真实格式差异（早前都栽在"测试样本照正则写"上）：
     * 1) 灯条目字段顺序是 `light_type → turn_arrow_type → remain_time → text → total_time`，
     *    中间多一个 `text`，旧的"四字段紧挨"正则对 279 条真实数据匹配数为 0；
     * 2) `bubbleInfo` 的第一个气泡常是 `lightInfo:[]` + `timer:-1`，有灯的是后面的气泡。
     *
     * 所以这里按 `{...}` 层级切出气泡 → 气泡内切出灯对象 → **按键读取**（允许字段增减/换序）。
     */
    private fun parseTrafficLight(time: String, tag: String, msg: String): Parsed? {
        val fields = LinkedHashMap<String, String>()
        val isHd = grab(msg, "is_hd:", ",", "isHd")
        if (isHd != null) {
            fields["isHd"] = isHd
            fields["variant"] = if (isHd == "1") "hd" else "sd"
        }
        grab(msg, "is_green_wave:", ",", "isGreenWave")?.let { fields["isGreenWave"] = it }

        val (bubbles, bubblesComplete) = parseBubbles(msg)
        val lit = bubbles.filter { it.lamps.isNotEmpty() }
        fields["bubbleCount"] = bubbles.size.toString()
        fields["lightCount"] = lit.sumOf { it.lamps.size }.toString()
        // 任一气泡的 lightInfo 被截断：灯数只是"解析到的数量"，不是完整数量
        if (!bubblesComplete || bubbles.any { !it.complete }) {
            fields["partial"] = "1"
            fields["lightCountState"] = "truncated"
        }
        // 空泡也要留状态：只有含灯的气泡才能当"当前气泡"
        val primary = lit.firstOrNull()

        bubbles.take(3).forEachIndexed { i, b ->
            fields["bubble${i}LinkIndex"] = b.linkIndex ?: "-1"
            fields["bubble${i}Timer"] = b.timer ?: "-1"
            fields["bubble${i}Show"] = b.show ?: "?"
            fields["bubble${i}LightCount"] = b.lamps.size.toString()
            b.lamps.take(2).forEachIndexed { j, l ->
                fields["bubble${i}Light${j}Color"] = l.color ?: "-1"
                fields["bubble${i}Light${j}Arrow"] = l.arrow ?: "-1"
                fields["bubble${i}Light${j}Remain"] = l.remain ?: "-1"
                fields["bubble${i}Light${j}Total"] = l.total ?: "-1"
            }
            if (b.lamps.size > 2) fields["bubble${i}Truncated"] = "1"
        }

        // 兼容旧页面字段：取"第一个有灯气泡"的第一盏
        primary?.let { b ->
            fields["linkIndex"] = b.linkIndex ?: "-1"
            fields["timer"] = b.timer ?: "-1"
            b.lamps.firstOrNull()?.let { l ->
                fields["light0Color"] = l.color ?: "-1"
                fields["light0Arrow"] = l.arrow ?: "-1"
                fields["light0Remain"] = l.remain ?: "-1"
                fields["light0Total"] = l.total ?: "-1"
            }
            if (b.lamps.size > 1) {
                val l = b.lamps[1]
                fields["light1Color"] = l.color ?: "-1"
                fields["light1Arrow"] = l.arrow ?: "-1"
                fields["light1Remain"] = l.remain ?: "-1"
                fields["light1Total"] = l.total ?: "-1"
            }
        }
        if (fields.isEmpty()) return null
        return Parsed("trafficLight", tag, time, fields, msg)
    }

    private data class LampInfo(
        val color: String?,
        val arrow: String?,
        val remain: String?,
        val total: String?,
        val text: String?,
    )

    private data class BubbleInfo(
        val linkIndex: String?,
        val timer: String?,
        val show: String?,
        val lamps: List<LampInfo>,
        /** lightInfo 数组是否完整（截断时不能宣称"灯数=解析到的数量"） */
        val complete: Boolean = true,
    )

    private fun String.digitsOnly(): String? {
        val v = trim()
        return if (v.isNotEmpty() && (v.trimStart('-').all { it.isDigit() })) v else null
    }

    /**
     * 读对象的**顶层** key/value（忽略嵌套对象/数组与字符串内的内容）。
     *
     * 灯对象里可能有 `text:"light_type:5"` 这种内容；直接对整段跑正则会把 5 当成颜色。
     */
    private fun topLevelFields(obj: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val end = obj.length - 1
        var depth = 0
        var inStr = false
        var esc = false
        var segStart = 1
        val segs = ArrayList<String>()
        for (p in 1 until end) {
            val c = obj[p]
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{', '[' -> depth++
                '}', ']' -> depth--
                ',' -> if (depth == 0) {
                    segs.add(obj.substring(segStart, p))
                    segStart = p + 1
                }
            }
        }
        segs.add(obj.substring(segStart, minOf(end, obj.length)))
        for (seg in segs) {
            val colon = seg.indexOf(':')
            val eq = seg.indexOf('=')
            val idx = when {
                colon > 0 && eq > 0 -> minOf(colon, eq)
                colon > 0 -> colon
                eq > 0 -> eq
                else -> -1
            }
            if (idx <= 0) continue
            val k = seg.substring(0, idx).trim().trim('"')
            val v = seg.substring(idx + 1).trim().trim('"')
            if (k.isNotEmpty()) out[k] = v
        }
        return out
    }

    /** 从 `bubbleInfo:[...]` 里按花括号层级切出气泡对象。 */
    private fun parseBubbles(msg: String): Pair<List<BubbleInfo>, Boolean> {
        val idx = msg.indexOf("bubbleInfo:")
        if (idx < 0) return emptyList<BubbleInfo>() to true
        val arrayStart = msg.indexOf('[', idx)
        if (arrayStart < 0) return emptyList<BubbleInfo>() to true
        val (segs, bubblesComplete) = splitObjectsChecked(msg, arrayStart)
        val bubbles = segs.map { seg ->
            val (lamps, lampsComplete) = parseLampsChecked(seg)
            // 同样只读顶层键：避免匹配到 lightInfo 里同名的嵌套字段
            val kv = topLevelFields(seg)
            BubbleInfo(
                linkIndex = kv["link_index"]?.digitsOnly(),
                timer = kv["timer"]?.digitsOnly(),
                show = kv["show"]?.trim()?.takeIf { it.length == 1 },
                lamps = lamps,
                complete = lampsComplete,
            )
        }
        // 气泡数组本身被截断时，最后那个气泡可能根本没闭合 → 也算不完整
        return bubbles to bubblesComplete
    }

    /** 气泡内的 `lightInfo:[{...},{...}]` → 按对象切，再按键读取（不依赖字段顺序）。 */
    private fun parseLamps(bubble: String): List<LampInfo> = parseLampsChecked(bubble).first

    private fun parseLampsChecked(bubble: String): Pair<List<LampInfo>, Boolean> {
        val i = bubble.indexOf("lightInfo:")
        if (i < 0) return emptyList<LampInfo>() to true
        val arr = bubble.indexOf('[', i)
        if (arr < 0) return emptyList<LampInfo>() to true
        val (objs, complete) = splitObjectsChecked(bubble, arr)
        return objs.map { obj ->
            // 只解析对象**顶层键**：`{"text":"light_type:5","light_type":3}` 必须取 3
            val kv = topLevelFields(obj)
            LampInfo(
                color = kv["light_type"],
                arrow = kv["turn_arrow_type"],
                remain = kv["remain_time"],
                total = kv["total_time"],
                text = kv["text"]?.takeIf { it.isNotBlank() },
            )
        }.filter { it.color != null } to complete
    }

    /**
     * 从 `start`（指向 `[`）开始，按深度切出顶层 `{...}` 对象。
     *
     * 引擎打印串不是严格 JSON（多逗号、键带引号），但括号层级是可靠的。
     */
    /**
     * 整行括号是否闭合（忽略字符串内的括号）。
     *
     * 真实日志里 `DumpLaneMatchResult` 的候选车道是**平铺**的
     * `laneID … lines[0] … lines[1] …`，没有候选数组可用，所以不能用"第一个 ["判断完整性。
     */
    private fun balanced(text: String): Boolean {
        val stack = ArrayDeque<Char>()
        var inStr = false
        var esc = false
        for (c in text) {
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{', '[' -> stack.addLast(c)
                '}', ']' -> {
                    val open = stack.removeLastOrNull() ?: return false
                    // 括号类型必须配对：`{]` 这种也要判为不完整
                    if ((c == '}' && open != '{') || (c == ']' && open != '[')) return false
                }
            }
        }
        // 字符串未闭合同样是截断
        return stack.isEmpty() && !inStr
    }

    private fun splitObjects(text: String, start: Int): List<String> =
        splitObjectsChecked(text, start).first

    /**
     * 切顶层对象，并返回**是否完整**。
     *
     * 两个真实边界：
     * 1) 打印串可能被 logcat 截断（12 个对象开头只闭合 11 个）——此时数量必须标 partial，
     *    不能和"完整空列表"同语义；
     * 2) 字符串里可能出现 `}`（如 text:"}"），必须按引号/转义跳过，否则会提前截断对象。
     */
    private fun splitObjectsChecked(text: String, start: Int): Pair<List<String>, Boolean> {
        val out = ArrayList<String>()
        var depth = 0
        var inStr = false
        var escaped = false
        var objStart = -1
        var opened = 0
        for (p in start until text.length) {
            val c = text[p]
            if (inStr) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inStr = false
                }
                continue
            }
            when (c) {
                '"' -> inStr = true
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) return out to (opened == out.size)
                }
                '{' -> {
                    if (depth == 1) {
                        objStart = p
                        opened++
                    }
                    depth++
                }
                '}' -> {
                    depth--
                    if (depth == 1 && objStart >= 0) {
                        out.add(text.substring(objStart, p + 1))
                        objStart = -1
                    }
                }
            }
        }
        return out to false
    }

    private fun parseLightCountDown(time: String, tag: String, msg: String): Parsed? {
        val fields = LinkedHashMap<String, String>()
        grab(msg, "is_hd:", ",", "isHd")?.let { fields["isHd"] = it }
        grab(msg, "light_count_down:", ",", "lightCountDown")?.let { fields["lightCountDown"] = it }
        grab(msg, "remain:", ",", "remain")?.let { fields["remain"] = it }
        if (fields.isEmpty()) return null
        return Parsed("lightCountdown", tag, time, fields, msg)
    }

    private fun parseDiagnosis(time: String, tag: String, msg: String): Parsed? {
        val fields = LinkedHashMap<String, String>()
        // 方括号配对取值：`showHintType:[0,0,0,...]` 用逗号截止只能拿到 "[0"
        bracketValue(msg, "showHintType:")?.let { fields["showHintType"] = it }
        // 只取标量，且用长键名避免子串陷阱（intersectionType 会命中 nextIntersectionType）
        for (key in listOf(
            "roadName", "isHd", "isAdMode", "laneMatchResult",
            "isGpsAvailable", "naviMode", "roadClass", "originLocationMode",
        )) {
            // 行尾字段会带 `}`（如 `isGpsAvailable:true}`），必须削掉
            grab(msg, "$key:", ",", key)?.trimEnd('}', ',', ' ')?.let { fields[key] = it }
        }
        grab(msg, "routeId:", ",", "routeId")?.let { fields["routeId"] = it }
        grab(msg, "totalRemainSeconds:", ",", "trs")?.let { fields["totalRemainSeconds"] = it }
        grab(msg, "totalRemainDistance:", ",", "trd")?.let { fields["totalRemainDistanceM"] = it }
        grab(msg, "nextIntersectionType:", ",", "nit")
            ?.let { fields["nextIntersectionType"] = it }
        grab(msg, "nextIntersectionRemainDistance:", ",", "nid")
            ?.let { fields["nextIntersectionRemainDistanceM"] = it }
        // 嵌套写法：nextIntersection{intersectionType:2,remainDistance:128}
        // 和带 position 子对象的写法：nextIntersection:{ position:{…},intersectionType:60,…}
        // 后者里的 `}` 会截断 `[^}]*`，所以要按"窗口内逐字段"取，不能用单条正则。
        parseNextIntersection(msg, fields)
        /*
         * 三个位置源（2026-11-25 补）：`originPosition` = 原始融合、
         * `roadMatchPosition` = 吸附到道路、`routeMatchPosition` = 吸附到路线。
         *
         * 三者差值直接反映匹配质量：原始与路线吸附差几十米，说明定位漂了；
         * 这也是判"车道/路口数据到底属于哪条路"的旁证。
         *
         * 只进 8088 诊断卡，**不进 7714**：这是 1Hz 诊断快照，不是定位源。
         */
        DIAG_POS.findAll(msg).forEach { m ->
            val prefix = when (m.groupValues[1]) {
                "originPosition" -> "origin"
                "roadMatchPosition" -> "road"
                else -> "route"
            }
            fields["${prefix}Lng"] = m.groupValues[2]
            fields["${prefix}Lat"] = m.groupValues[3]
            fields["${prefix}Heading"] = m.groupValues[4]
        }
        DIAG_NEXT_POS.find(msg)?.let {
            fields["nextIntLng"] = it.groupValues[1]
            fields["nextIntLat"] = it.groupValues[2]
        }
        if (fields.isEmpty()) return null
        /*
         * 完整性标记（2026-11-26 三重校验）。
         *
         * 不能靠"行尾有没有 `}`"判截断 —— logcat 自身的单行上限（各版本 4KB 左右）
         * 会在进应用前就切掉尾巴，形态不统一。改用**业务判据**：
         *
         * 1. 三位置源齐全且**坐标非零**：`(0,0)` 是脱导后的哨兵，1126 日志里
         *    107 帧 `routeMatchPosition={0,0}`，旧判据"键存在"会通过，
         *    算出约 1288 万米的吸附偏移；
         * 2. `roadName` 非空：脱导帧连路名都没有；
         * 3. 吸附偏移 ≤ [MAX_SNAP_OFFSET_M]：正常 p90 只有 10.5m，超 1km 必是坏帧。
         */
        fun finiteNonNull(p: String): Boolean {
            val lng = fields["${p}Lng"]?.toDoubleOrNull() ?: return false
            val lat = fields["${p}Lat"]?.toDoubleOrNull() ?: return false
            return lng.isFinite() && lat.isFinite() &&
                kotlin.math.abs(lng) > MIN_VALID_COORD && kotlin.math.abs(lat) > MIN_VALID_COORD
        }
        val fullSources = listOf("origin", "road", "route").count { finiteNonNull(it) }
        val roadNameOk = !fields["roadName"].isNullOrBlank()
        val offsetOk = snapOffsetForPartial(fields)?.let { it <= MAX_SNAP_OFFSET_M } == true
        if (fullSources < 3 || !roadNameOk || !offsetOk) fields["partial"] = "1"
        return Parsed("diagnosis", tag, time, fields, msg)
    }

    /** 坐标绝对值下限：`(0,0)` 及其附近是脱导哨兵，不是真实位置。 */
    private const val MIN_VALID_COORD = 1.0

    /** 吸附偏移上限：正常 p90 只有 10.5m，超过 1km 必是坏帧/哨兵坐标。 */
    private const val MAX_SNAP_OFFSET_M = 1000f

    /**
     * `originPosition` → `routeMatchPosition` 的米距，**只用于 partial 判据**。
     *
     * 与 `EngineLogObservation.snapOffsetM()` 同口径（等距投影 + 纬度余弦修正）。
     * 两处各算一次是有意的：解析层要"标坏帧"，观察层要"出数值"，职责不同；
     * 但公式必须一致，否则会出现"解析说 900m 有效、观察说 1200m 无效"。
     */
    private fun snapOffsetForPartial(f: Map<String, String>): Float? {
        val ol = f["originLng"]?.toDoubleOrNull() ?: return null
        val oa = f["originLat"]?.toDoubleOrNull() ?: return null
        val rl = f["routeLng"]?.toDoubleOrNull() ?: return null
        val ra = f["routeLat"]?.toDoubleOrNull() ?: return null
        val dx = (rl - ol) * 111_320.0 * Math.cos(Math.toRadians((oa + ra) / 2.0))
        val dy = (ra - oa) * 110_574.0
        return kotlin.math.hypot(dx, dy).toFloat().takeIf { it.isFinite() }
    }

    /**
     * 从 `nextIntersection` 之后的窗口里取 `intersectionType` 与 `remainDistance`。
     *
     * 为什么不能一条正则搞定：1125B 的写法是
     * `nextIntersection:{ position:{ longitude:…,latitude:…},intersectionType:60,remainDistance:128}`，
     * 里面的 `}` 会让 `[^}]*` 停住，`intersectionType` 永远取不到（旧正则就是这样丢的）。
     *
     * `(?<!spec)` 是必须的：同一段里有 `specIntersectionType:90`，
     * 它是"下一路口的特殊类型"，不是 `intersectionType`。
     */
    private fun parseNextIntersection(msg: String, fields: MutableMap<String, String>) {
        val i = msg.indexOf("nextIntersection")
        if (i < 0) return
        val window = msg.substring(i, minOf(msg.length, i + NEXT_INTERSECTION_WINDOW))
        NI_TYPE.find(window)?.let { fields["nextIntersectionType"] = it.groupValues[1] }
        NI_REMAIN.find(window)?.let { fields["nextIntersectionRemainDistanceM"] = it.groupValues[1] }
    }

    /** 取 `key:[...]` 的完整方括号内容（含括号内所有逗号）。 */
    private fun bracketValue(msg: String, key: String): String? {
        val i = msg.indexOf(key)
        if (i < 0) return null
        val open = msg.indexOf('[', i)
        if (open < 0) return null
        var depth = 0
        for (p in open until msg.length) {
            when (msg[p]) {
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) {
                        return msg.substring(open, p + 1).trim().takeIf { it.length > 2 }
                    }
                }
            }
        }
        return null
    }

    // ── 2026-11-22 扩容的 7 个解析（样本均来自真机实测）──────────────────

    /** track_service 五类行分流（457 加速度 / 260 定位 / 286 里程 / 310 高度 / 318 时长）。 */
    private fun parseTrackService(time: String, tag: String, msg: String): Parsed? = when {
        /*
         * `track_service.cc:457`：融合定位的纵向加速度对照（2026-11-28 补）。
         *
         * 原文：`acceleration, last_speed = 0, cur_speed = 0, last_acc = 0, acc_speed_cnt = 1, coor:...`
         *
         * 用途：交叉验证 48 定位速度是否"冻结"（last_speed == cur_speed 连续多帧），
         * 以及加减速状态是否与 2002 的加速度一致。只在诊断页展示，不进控车。
         * 注意 `=` 两侧**有空格**，与 `total_distance:` 那种 `key:` 形式不同。
         */
        msg.contains("acceleration,") -> {
            val f = LinkedHashMap<String, String>()
            TRACK_LAST_SPEED.find(msg)?.let { f["lastSpeedMps"] = it.groupValues[1] }
            TRACK_CUR_SPEED.find(msg)?.let { f["curSpeedMps"] = it.groupValues[1] }
            TRACK_LAST_ACC.find(msg)?.let { f["lastAccMps2"] = it.groupValues[1] }
            TRACK_ACC_CNT.find(msg)?.let { f["accSpeedCnt"] = it.groupValues[1] }
            if (f.isEmpty()) null else Parsed("trackAccel", tag, time, f, msg)
        }
        msg.contains("total_distance:") -> {
            val f = LinkedHashMap<String, String>()
            grab(msg, "total_distance:", "pre", "totalDistance")?.let {
                f["totalDistance"] = it.substringBefore("pre").trim()
            }
            PRE_POS.find(msg)?.let {
                f["preLng"] = it.groupValues[1]
                f["preLat"] = it.groupValues[2]
            }
            CUR_POS.find(msg)?.let {
                f["curLng"] = it.groupValues[1]
                f["curLat"] = it.groupValues[2]
            }
            if (f.isEmpty()) null else Parsed("panguTrack", tag, time, f, msg)
        }
        msg.contains("delta_altitude") -> {
            val f = LinkedHashMap<String, String>()
            DELTA_ALT.find(msg)?.let { f["deltaAltitudeM"] = it.groupValues[1] }
            MATCH_SPEED.find(msg)?.let { f["matchSpeedMps"] = it.groupValues[1] }
            if (f.isEmpty()) null else Parsed("panguAltitude", tag, time, f, msg)
        }
        msg.contains("total_time") -> {
            val f = LinkedHashMap<String, String>()
            // 这一行是空格分隔、**没有逗号**，不能用逗号截止的 grab
            TOTAL_TIME.find(msg)?.let { f["totalTimeS"] = it.groupValues[1] }
            CUR_TS.find(msg)?.let { f["curTs"] = it.groupValues[1] }
            START_TS.find(msg)?.let { f["startTs"] = it.groupValues[1] }
            if (f.isEmpty()) null else Parsed("panguTime", tag, time, f, msg)
        }
        msg.contains("pos:") && msg.contains("head:") -> parsePanguPos(time, tag, msg)
        else -> null
    }

    /**
     * `LaneLineLevelGuideHelper onLaneMatchResultUpdate`：引擎自己的车道匹配工作态。
     *
     * 原文（11/28 实车）：
     * `onLaneMatchResultUpdate mLaneMatchMode: 2 ,mLaneMatchStatus: true ,is_changing_lane: false`
     *
     * 两个坑：
     * 1. 冒号后有空格、逗号前也有空格 —— 正则必须写成 `\s*:\s*`；
     * 2. 这行**不带** `HDLaneMatchResult`，走的是另一条分支，别指望 [parseHdLaneMatch]。
     */
    private fun parseLaneMatchUpdate(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        MATCH_MODE.find(msg)?.let { f["matchMode"] = it.groupValues[1] }
        MATCH_STATUS.find(msg)?.let { f["matchStatus"] = it.groupValues[1] }
        CHANGING_LANE.find(msg)?.let { f["isChangingLane"] = it.groupValues[1] }
        if (f.isEmpty()) return null
        return Parsed("laneMatchUpdate", tag, time, f, msg)
    }

    /**
     * `PanguNaviScene OnUpdateDistanceToTarget`：引擎给的目标类型 + 剩余距离。
     *
     * 原文：`OnUpdateDistanceToTarget ... type:2,distance:3131,car_pos:...`
     *
     * 这是 `GuideInfoModel.nextIntersectionRemainDistance` 的**独立对照源**：
     * 两边同时有值却差一个量级时，优先怀疑 AIDL 侧取错了字段。
     * `type` 的码表未标定，原样透传（不做"2=路口"这种猜测）。
     */
    private fun parseTargetDistance(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        /*
         * 用带左边界锚定的正则而不是 `grab("type:")`：`callback_type:` / `sub_type:`
         * 这类键里也含 `type:`，grab 会取到第一个（错的那个）。
         */
        TARGET_TYPE.find(msg)?.let { f["targetType"] = it.groupValues[1] }
        TARGET_DIST.find(msg)?.let { f["distanceM"] = it.groupValues[1] }
        if (f.isEmpty()) return null
        return Parsed("targetDistance", tag, time, f, msg)
    }

    /**
     * `PanguNaviScene [HandleIndoorLocation]`：室内/地库定位状态。
     *
     * 原文：`[HandleIndoorLocation] building_id:,floor_name:,is_indoor:0,is_mapfree_indoor:0`
     *
     * 用途只有一个：**解释定位为什么降级**（进地库/长隧道 → GNSS 失锁 → 吸附偏移暴涨）。
     * `building_id` / `floor_name` 在室外通常是空串，`grab` 对空值返回 null 正好跳过，
     * 所以判"是否有室内信息"要看 `is_indoor`，不是看 id 有没有值。
     */
    private fun parseIndoorState(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        grab(msg, "building_id:", ",", "bid")?.let { f["buildingId"] = it }
        grab(msg, "floor_name:", ",", "floor")?.let { f["floorName"] = it }
        grab(msg, "is_indoor:", ",", "indoor")?.let { f["isIndoor"] = it }
        grab(msg, "is_mapfree_indoor:", ",", "mapfree")?.let { f["isMapfreeIndoor"] = it }
        if (f.isEmpty()) return null
        return Parsed("indoorState", tag, time, f, msg)
    }

    /**
     * `NaviGuideFragment updateRouteConditionPos`：整条路线的总里程与已行驶里程。
     *
     * 原文：`updateRouteConditionPos totalDistance = 4860, passedDistance = 1596`
     *
     * 这是 UI 层的实时进度，**不是** AIDL 那种"下一段"距离 —— 它补的是
     * "腾讯侧没有可信总里程"这个缺口。`remainDistance` 是本地减法推出来的，
     * 用独立字段名标清楚来源（不做四舍五入，原样给）。
     */
    private fun parseRouteConditionPos(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        val total = eqValue(msg, "totalDistance")
        val passed = eqValue(msg, "passedDistance")
        total?.let { f["totalDistanceM"] = it }
        passed?.let { f["passedDistanceM"] = it }
        val remain = if (total != null && passed != null) {
            total.toLongOrNull()?.let { t -> passed.toLongOrNull()?.let { p -> t - p } }
        } else {
            null
        }
        remain?.takeIf { it >= 0 }?.let { f["remainDistanceM"] = it.toString() }
        if (f.isEmpty()) return null
        return Parsed("routeConditionPos", tag, time, f, msg)
    }

    /**
     * `MapBiz_NAV UpdateGuidanceSegmentInfoCom`：单行信息密度最高的一条（~2.2k 字符）。
     *
     * 只取 AIDL 完全没有的三样：`lane_result.workMode`（车道工作模式门控）、
     * `guardian.mc`（匹配置信度）、候选路线数。其余长字段不进结构化，原文仍在 NDJSON。
     */
    private fun parseMatchSnapshot(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        grab(msg, "NavMode:", ",", "navMode")?.let { f["navMode"] = it }
        grab(msg, "selected_route_id:", ",", "sel")?.let { f["selectedRouteId"] = it }
        LANE_WORK_MODE.find(msg)?.let { f["laneWorkMode"] = it.groupValues[1] }
        GUARDIAN_CONF.find(msg)?.let { f["guardianMc"] = it.groupValues[1] }
        GUARDIAN_MCONF.find(msg)?.let { f["guardianMConf"] = it.groupValues[1] }
        EXTRA_MC.find(msg)?.let { f["matchConf"] = it.groupValues[1] }
        // 只数 route_result 容器里的候选（selected_route_id / match_info 里的引用不算候选）
        val rr = msg.indexOf("route_result")
        val candidates = if (rr >= 0) {
            val arr = msg.indexOf('[', rr)
            if (arr >= 0) splitObjects(msg, arr).size else 0
        } else 0
        f["routeCount"] = candidates.toString()
        if (f.isEmpty()) return null
        return Parsed("matchSnapshot", tag, time, f, msg)
    }

    /** `UpdateLocationAndFrameRate`：定位与**渲染帧率**，用来判断是否卡顿。 */
    private fun parseFrameRate(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        FRAME_CHANGED.find(msg)?.let { f["changed"] = it.groupValues[1] }
        FRAME_TIMER.find(msg)?.let { f["timerMs"] = it.groupValues[1] }
        FRAME_FPS.find(msg)?.let { f["fps"] = it.groupValues[1] }
        if (f.isEmpty()) return null
        return Parsed("frameRate", tag, time, f, msg)
    }

    /**
     * `PanguNaviScene support_*_mode`：**能力位**。
     *
     * 三项全 0 表示当前路线不支持车道级匹配/特殊模式/引导区 ——
     * 这比任何结果字段（`lane_mode:-16`）都更硬，因为它说明源头就没开。
     */
    private fun parseLaneCapability(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        SUP_LANE.find(msg)?.let { f["supportLaneMatch"] = it.groupValues[1] }
        SUP_SPECIAL.find(msg)?.let { f["supportSpecial"] = it.groupValues[1] }
        SUP_GUIDE.find(msg)?.let { f["supportGuideArea"] = it.groupValues[1] }
        grab(msg, "frequency:", ",", "freq")?.let { f["frequency"] = it }
        if (f.isEmpty()) return null
        return Parsed("laneCapability", tag, time, f, msg)
    }

    private fun parseGuideArea(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        GUIDE_IS_MAIN.find(msg)?.let { f["isMain"] = it.groupValues[1] }
        GUIDE_ROUTE.find(msg)?.let { f["matchedRouteId"] = it.groupValues[1] }
        GUIDE_SIZE.find(msg)?.let { f["matchCount"] = it.groupValues[1] }
        if (f.isEmpty()) return null
        return Parsed("guideArea", tag, time, f, msg)
    }

    /** `OnCameraEnlarge`：电子眼放大提示，与 `_NaviDataCollector.dis` 互为独立来源。 */
    private fun parseCameraEnlarge(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        CAM_ENLARGE.find(msg)?.let {
            f["index"] = it.groupValues[1]
            f["distanceM"] = it.groupValues[2]
            f["priority"] = it.groupValues[3]
        }
        if (f.isEmpty()) return null
        return Parsed("cameraEnlarge", tag, time, f, msg)
    }

    private fun parsePanguPos(time: String, tag: String, msg: String): Parsed? {
        // pos: 120.6232278,31.1459533,timestamp:1795339175,head:262.2,speed:0.0,alt:0.0status:0,is_recording:1
        val fields = LinkedHashMap<String, String>()
        // pos 是 "lng,lat" 两段，不能用逗号截止的 grab
        grab(msg, "pos:", ",", "lng")?.let { fields["lng"] = it }
        posSecond(msg)?.let { fields["lat"] = it }
        grab(msg, "timestamp:", ",", "ts")?.let { fields["ts"] = it }
        grab(msg, "head:", ",", "head")?.let { fields["head"] = it }
        grab(msg, "speed:", ",", "speed")?.let { fields["speed"] = it }
        // 实测原文是 "alt:0.0000000status:0"：alt 与 status 之间没有分隔符
        ALT.find(msg)?.let { fields["alt"] = it.groupValues[1] }
        grab(msg, "is_recording:", ",", "isRecording")?.let { fields["isRecording"] = it }
        if (fields.isEmpty()) return null
        return Parsed("panguPos", tag, time, fields, msg)
    }

    private fun parseRemainInfo(time: String, tag: String, msg: String): Parsed? {
        val fields = LinkedHashMap<String, String>()
        eqValue(msg, "remain_seconds")?.let { fields["remainSeconds"] = it }
        eqValue(msg, "total_remain_distance")?.let { fields["totalRemainDistanceM"] = it }
        eqValue(msg, "remain_light_count")?.let { fields["remainLightCount"] = it }
        eqValue(msg, "segment_index")?.let { fields["segmentIndex"] = it }
        if (fields.isEmpty()) return null
        return Parsed("remainInfo", tag, time, fields, msg)
    }

    private fun parseLightControl(time: String, tag: String, msg: String): Parsed? {
        val fields = LinkedHashMap<String, String>()
        fields["controlLightCountdown"] = when {
            msg.contains("is false") -> "0"
            msg.contains("is true") -> "1"
            else -> "?"
        }
        return Parsed("lightControl", tag, time, fields, msg)
    }

    private fun parseHdNavi(time: String, tag: String, msg: String): Parsed? {
        val fields = LinkedHashMap<String, String>()
        grab(msg, "route_id:", ",", "routeId")?.let { fields["routeId"] = it }
        grab(msg, "car_hd_start_distance_:", ",", "carHdStartDistance")
            ?.let { fields["carHdStartDistanceM"] = it }
        if (fields.isEmpty()) return null
        return Parsed("hdNavi", tag, time, fields, msg)
    }

    /**
     * `LaneLineLevelGuideHelper onLaneMatchResultUpdate HDLaneMatchResult{...}`。
     *
     * 这是行驶态里车道对象最全的出口（10-22 静止态 0 行，曾被误判为空转 tag）。
     * 第一版只取标量与第一条 LocLine：日志**没有打印 mTotalLaneCnt**，
     * 因此不能用 mLocLane.size 推"总车道数"。
     */
    /**
     * `LaneLineLevelGuideHelper onLaneMatchResultUpdate HDLaneMatchResult{...}`。
     *
     * 真实格式是 `key=value`（`type=0, color=0, c=[...], width=0.0`），
     * 早前用 `type:0,color:0` 匹配，183 条真实车道详情**零命中**。
     * 另外今早 1076 条线的几何/宽度/质量全为 0：读到 0 不等于"有边界"，
     * 所以额外给 `geometryAvailable`，页面据此显示"几何不可用"。
     */
    private fun parseHdLaneMatch(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        HLM_WORK_MODE.find(msg)?.let { f["workMode"] = it.groupValues[1] }
        HLM_CUR_NUM.find(msg)?.let { f["curLaneNum"] = it.groupValues[1] }
        HLM_CUR_CONF.find(msg)?.let { f["curLaneNumConf"] = it.groupValues[1] }
        HLM_TOTAL_CONF.find(msg)?.let { f["totalLaneCntConf"] = it.groupValues[1] }

        // 逐候选车道（mLaneLane[{...},{...}]）：取前 3 条，字段用 = 分隔
        val (lanes, lanesComplete) = laneObjects(msg)
        f["laneCount"] = lanes.size.toString()
        if (!lanesComplete) f["partial"] = "1"
        lanes.take(3).forEachIndexed { i, lane ->
            HLM_LANE_ID.find(lane)?.let { f["lane${i}Id"] = it.groupValues[1] }
            HLM_TILE_ID.find(lane)?.let { f["lane${i}TileId"] = it.groupValues[1] }
            HLM_TP_ID.find(lane)?.let { f["lane${i}TpId"] = it.groupValues[1] }
            HLM_LANE_CONF.find(lane)?.let { f["lane${i}MatchConf"] = it.groupValues[1] }
            HLM_LANE_TYPE.find(lane)?.let { f["lane${i}Type"] = it.groupValues[1] }
        }

        // 第一条线的边界属性（含几何质量；旧正则只取 type/color 且分隔符错）
        HLM_LINE.find(msg)?.let {
            f["lineType"] = it.groupValues[1]
            f["lineColor"] = it.groupValues[2]
            f["lineWidth"] = it.groupValues[3]
            f["lineGeoQuality"] = it.groupValues[4]
            f["lineTypeQuality"] = it.groupValues[5]
        }
        val width = f["lineWidth"]?.toDoubleOrNull() ?: 0.0
        val geo = f["lineGeoQuality"]?.toDoubleOrNull() ?: 0.0
        f["geometryAvailable"] = if (width > 0.0 && geo > 0.0) "1" else "0"
        if (width == 0.0 && geo == 0.0) f["geometryNote"] = "几何/宽度为 0，不可当有效车道边界"

        HLM_POS_ACC.find(msg)?.let { f["posAcc"] = it.groupValues[1] }
        HLM_DIR_CONF.find(msg)?.let { f["dirConf"] = it.groupValues[1] }
        HLM_POS_CONF.find(msg)?.let { f["posConf"] = it.groupValues[1] }
        HLM_QUALITY_CONF.find(msg)?.let { f["qualityConf"] = it.groupValues[1] }
        // 行尾独立片段（不在 HDLaneMatchResult{} 内）
        HLM_IS_HD.find(msg)?.let { f["isHd"] = it.groupValues[1] }
        HLM_IS_AD.find(msg)?.let { f["isAdMode"] = it.groupValues[1] }
        HLM_OVERVIEW.find(msg)?.let { f["isInOverview"] = it.groupValues[1] }
        HLM_MATCH.find(msg)?.let { f["matchStatus"] = it.groupValues[1] }
        HLM_CHANGING.find(msg)?.let { f["isChanging"] = it.groupValues[1] }
        if (f.isEmpty()) return null
        return Parsed("hdLaneMatch", tag, time, f, msg)
    }

    /** 切 `mLocLane[...]` 里的候选车道对象（对象内 `c=[...]` 有嵌套方括号，按深度切）。 */
    /** 候选车道对象 + 是否完整（真实日志可能被 logcat 截断）。 */
    private fun laneObjects(msg: String): Pair<List<String>, Boolean> {
        val key = msg.indexOf("mLocLane")
        if (key < 0) return emptyList<String>() to true
        val arr = msg.indexOf('[', key)
        if (arr < 0) return emptyList<String>() to true
        return splitObjectsChecked(msg, arr)
    }

    /**
     * `navi_scene.cc:1528` 车道匹配摘要 —— 这是**总车道数** `laneCount` 的唯一来源。
     *
     * 之前文档说"日志没打印 mTotalLaneCnt"，在这条行上不成立：它明确打印 laneCount。
     * 但 `laneCount=28/16` 这类值可能是路口放大的合并集合，先按"原始值透传"标注。
     */
    private fun parseDumpLaneSummary(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        grab(msg, "workMode:", ",", "wm")?.let { f["workMode"] = it }
        grab(msg, "laneCount:", ",", "lc")?.let { f["laneCount"] = it }
        grab(msg, "laneNum:", ",", "ln")?.let { f["laneNum"] = it }
        grab(msg, "laneIdx:", ",", "li")?.let { f["laneIdx"] = it }
        grab(msg, "mapSceneType:", ",", "st")?.let { f["mapSceneType"] = it }
        grab(msg, "timestamp:", ",", "ts")?.let { f["srcTs"] = it }
        if (f.isEmpty()) return null
        return Parsed("dumpLaneSummary", tag, time, f, msg)
    }

    /**
     * `guide_line_data:{routeId},{distance},0,{errorMsg},{c1},{c2},{laneCount}[`
     *
     * `errorMsg` 用 `[^,\[]+` 而不是 `\w+`：实测是 success，
     * 但换成失败原因短语时仍要能解析出来并标 consistent=0，不能整帧丢掉。
     */
    private val GUIDE_HEADER = Regex(
        """guide_line_data:(\d+),([\d.]+),(\d+),([^,\[]+),(\d+),(\d+),(\d+)\[""",
    )

    /** 实测最多 7 条；8 是防御上限，超出标 partial，业务层不展示。Store 派生 tpId 表也用它。 */
    internal const val MAX_GUIDE_LANES = 8

    /**
     * `{tileId}:{tpId}` 形式的车道 ID 是否"真的匹配到了地图车道"。
     *
     * `0:0` 是未匹配的哨兵值（真机静止态大量出现），把它当 ID 会让下游
     * 以为"自车在某条真实车道上、只是不在引导线里"。所以只认 tpId > 0。
     */
    internal fun isRealTpId(value: String?): Boolean {
        val s = value?.trim().orEmpty()
        if (!s.contains(':')) return false
        return s.substringAfter(':').toLongOrNull()?.let { it > 0 } == true
    }

    /**
     * `_NaviDataCollector` 的 `SetGuideLineData` —— 当前唯一能表达「从哪条车道变到哪条车道」的数据源。
     *
     * 纪律：
     * 1. 只做结构解析，不解释 `group` 的左右顺序、`c2`、`ratio` 的业务含义；
     * 2. 实测每帧恰好 1 条 type=2，多于 1 条标 partial（不猜哪条是主引导）；
     * 3. `consistent=1` 才允许进车道卡片；坏帧仍返回 Parsed，让 8088 能看见「有帧但不一致」。
     */
    private fun parseGuideLine(time: String, tag: String, msg: String): Parsed? {
        val start = msg.indexOf("guide_line_data:")
        if (start < 0) return null
        val m = GUIDE_HEADER.find(msg, start) ?: return null
        val f = LinkedHashMap<String, String>()
        var partial = false

        f["routeId"] = m.groupValues[1]
        f["scanRadiusM"] = m.groupValues[2].toDoubleOrNull()?.roundToInt()?.toString()
            ?: run { partial = true; m.groupValues[2] }
        f["guideStatus"] = m.groupValues[3]
        f["errorMsg"] = m.groupValues[4].trim()
        f["guideLenM"] = m.groupValues[5].toDoubleOrNull()?.roundToInt()?.toString()
            ?: run { partial = true; m.groupValues[5] }
        // c2（guideSegIdx）语义未定：只透传，不进任何业务判断
        f["guideSegIdx"] = m.groupValues[6]
        val laneCount = m.groupValues[7].toIntOrNull()
        if (laneCount == null) partial = true
        f["laneCount"] = laneCount?.toString() ?: m.groupValues[7]

        // 复用现有的深度扫描器：它已处理字符串内括号、尾随逗号与截断检测
        val arrStart = msg.indexOf('[', m.range.last)
        val (segments, segmentsComplete) =
            if (arrStart >= 0) splitObjectsChecked(msg, arrStart) else emptyList<String>() to false
        if (!segmentsComplete) partial = true
        if (segments.size > MAX_GUIDE_LANES) partial = true

        /** 取 `{a:1,b:2}` 形式嵌套对象的顶层字段；非对象返回空表，不抛异常。 */
        fun inner(raw: String?): Map<String, String> =
            if (raw.isNullOrEmpty() || !raw.trimStart().startsWith("{")) emptyMap()
            else topLevelFields(raw.trim())

        var type0 = 0
        var type1 = 0
        var type2 = 0
        var modifyCount = 0
        var from = emptyMap<String, String>()
        var to = emptyMap<String, String>()

        segments.take(MAX_GUIDE_LANES).forEachIndexed { i, segment ->
            val top = topLevelFields(segment)
            val lane = inner(top["lane_info"])
            when (top["type"]) {
                "0" -> type0++
                "1" -> type1++
                "2" -> type2++
            }
            // 扁平化：/api 只传 Map<String,String>，不能带嵌套结构
            f["lane${i}Id"] = lane["lane_id"].orEmpty()
            f["lane${i}Group"] = lane["group"].orEmpty()
            f["lane${i}Type"] = top["type"].orEmpty()
            f["lane${i}Start"] = lane["start_ratio"].orEmpty()
            f["lane${i}End"] = lane["end_ratio"].orEmpty()

            if (top["type"] == "2") {
                modifyCount++
                // 只取第一条变更段；实测每帧恰好一条，多条即视为异常帧
                if (modifyCount == 1) {
                    from = inner(top["prev"])
                    to = inner(top["next"])
                }
            }
        }

        if (modifyCount > 1) partial = true
        f["laneParsedCount"] = segments.size.toString()
        f["type0Count"] = type0.toString()
        f["type1Count"] = type1.toString()
        f["type2Count"] = type2.toString()
        f["modifyCount"] = modifyCount.toString()
        f["hasModify"] = if (modifyCount > 0) "1" else "0"
        if (modifyCount > 0) {
            f["modifyFromId"] = from["lane_id"].orEmpty()
            f["modifyFromGroup"] = from["group"].orEmpty()
            f["modifyFromStart"] = from["start_ratio"].orEmpty()
            f["modifyFromEnd"] = from["end_ratio"].orEmpty()
            f["modifyToId"] = to["lane_id"].orEmpty()
            f["modifyToGroup"] = to["group"].orEmpty()
            f["modifyToStart"] = to["start_ratio"].orEmpty()
            f["modifyToEnd"] = to["end_ratio"].orEmpty()
        }

        val consistent = f["errorMsg"] == "success" &&
            laneCount != null && laneCount == segments.size && !partial
        f["consistent"] = if (consistent) "1" else "0"
        if (!consistent) f["partial"] = "1"
        return Parsed("guideLine", tag, time, f, msg)
    }

    /**
     * `DumpGuideAreaCenterMatchResult` —— 引导区中心匹配的当前索引与 ID。
     *
     * 用途只有一个：判断"这一帧引导区到底属于哪个路口"，给跨路口串数据留判据。
     * `guideAreaMatchedGuideAreaId` 与 `SetAreaDataForCallback` 的 id 同格式
     * （`...$R` / `...$G`），但本轮样本仅 6 帧，对应关系还没核准 —— 只展示、不推断。
     *
     * 坐标只取 `freedPos`（自由定位），**不取** `matchPos`：后者是吸附后位置，
     * POS_TRIPLE 在整行里只命中第一个 `{...}`，正好是 freedPos，这是刻意的。
     * 但实测这两段是 logcat 多行消息的**续行**（首行才有 tag 前缀），按行解析时
     * 通常拿不到 —— 所以 `freedLng/freedLat` 是机会性字段，缺了不算错帧。
     */
    private fun parseGuideAreaCenter(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        GAC_MATCH.find(msg)?.let {
            f["srcTs"] = it.groupValues[1]
            f["workMode"] = it.groupValues[2]
            f["matchIdx"] = it.groupValues[3]
            f["guideAreaId"] = it.groupValues[4]
            f["matchedRouteId"] = it.groupValues[5]
        }
        POS_TRIPLE.find(msg)?.let {
            f["freedLng"] = it.groupValues[1]
            f["freedLat"] = it.groupValues[2]
        }
        grab(msg, "course:", ",", "c")?.let { f["course"] = it }
        /* 同一个 key 在行里出现两次（freedPos 后与 matchPos 后各一次），
         * grab() 取第一次 = 自由定位的时间戳，与 freedLng/freedLat 同源。 */
        grab(msg, "timestamp:", ",", "ts")?.let { f["posTs"] = it }
        if (f.isEmpty()) return null
        return Parsed("guideAreaCenter", tag, time, f, msg)
    }

    /**
     * `UpdateNaviGuidanceSegmentInfo`（map_biz_instance_impl.cc:1383）—— 引导段摘要。
     *
     * `light / distance / time / road_class` 都是 AIDL 没有的新事实。**不进 7714**：
     * 车端 `crossroad.distance_m` 是「到路口距离」，这里是「到引导段距离」，
     * 两个量混填会让 JCT 脚注显示错误的米数。
     *
     * 坐标顺序：原文 `match_pos:{idx,lng,lat,course:…}`，与 POS_TRIPLE 一致是 **lng,lat**
     * ——120.6 是经度、31.1 是纬度，写反会让地图跳到几内亚湾。
     */
    private fun parseGuidanceSegment(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        GS_HEAD.find(msg)?.let {
            f["routeId"] = it.groupValues[1]
            f["segmentPoint"] = it.groupValues[2]
            f["matchIdx"] = it.groupValues[3]
            f["matchLng"] = it.groupValues[4]
            f["matchLat"] = it.groupValues[5]
            f["matchCourse"] = it.groupValues[6]
            f["hasLight"] = it.groupValues[7]
            f["distanceM"] = it.groupValues[8]
            f["timeSec"] = it.groupValues[9]
            f["roadClassRaw"] = it.groupValues[10]
        }
        /* 降级：正则可写成分段抓取，避免一个字段换了写法整帧全丢。
         * 只在上面整段没命中时才走，保证正常帧的字段集稳定。 */
        if (f.isEmpty()) {
            grab(msg, "distance:", ",", "d")?.let { f["distanceM"] = it }
            grab(msg, "time:", ",", "t")?.let { f["timeSec"] = it }
            grab(msg, "road_class:", ",", "rc")?.let { f["roadClassRaw"] = it }
            grab(msg, "light:", ",", "l")?.let { f["hasLight"] = it }
        }
        if (f.isEmpty()) return null
        return Parsed("guidanceSegment", tag, time, f, msg)
    }

    /** 吸附前/后位置 + `accuracy`（定位精度，AIDL 没有）。 */
    private fun parseDumpPos(
        time: String,
        tag: String,
        msg: String,
        kind: String,
        key: String,
    ): Parsed? {
        val f = LinkedHashMap<String, String>()
        POS_TRIPLE.find(msg)?.let {
            val lng = it.groupValues[1].toDoubleOrNull()
            val lat = it.groupValues[2].toDoubleOrNull()
            val alt = it.groupValues[3].toDoubleOrNull()
            if (lng != null && lat != null && lng.isFinite() && lat.isFinite() &&
                lng in -180.0..180.0 && lat in -90.0..90.0
            ) {
                f["lng"] = it.groupValues[1]
                f["lat"] = it.groupValues[2]
                if (alt != null && alt.isFinite()) f["alt"] = it.groupValues[3]
            } else {
                f["posInvalid"] = "1"
            }
        }
        grab(msg, "course:", ",", "c")?.let { f["course"] = it }
        /*
         * `accuracyM` 只作**日志旁证**，不要再拿它做独立的定位质量门：
         * AIDL 的 code0/code73/code74 已经带 accuracy（1944 共 4519 帧），
         * 而引擎侧 dumpFreePos/dumpMatchPos 实测 2.4~6.92m、>30m **0 帧** ——
         * 拿它做门控是永远不会触发的死代码。
         */
        grab(msg, "accuracy:", ",", "acc")?.let { f["accuracyM"] = it }
        grab(msg, "timestamp:", ",", "ts")?.let { f["srcTs"] = it }
        if (f.isEmpty()) return null
        // key 只用于注释可读性，实际按 kind 区分
        return Parsed(kind, tag, time, f, msg)
    }

    /**
     * `hdLaneMatchResult.lanes:` 逐车道对象。
     *
     * 注意 `lines[0]0, 0, 0, 0, 0x6f2f048c10, 0` 里那串十六进制是 C++ 对象地址，
     * **不是坐标**，只取标量。
     */
    private fun parseDumpLaneObjects(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        val lanes = LANE_OBJ.findAll(msg).toList()
        f["laneObjectCount"] = lanes.size.toString()
        // 该行是平铺的 `laneID … lines[0] …`，没有候选数组：
        // 用"出现的 laneID 数 vs 成功解析的对象数"判断截断（12 开头只闭合 11 个时就是 12 vs 11）
        val declared = Regex("laneID").findAll(msg).count()
        f["laneIdCount"] = declared.toString()
        if (declared > lanes.size || !balanced(msg)) f["partial"] = "1"
        lanes.take(3).forEachIndexed { i, m ->
            f["lane${i}Id"] = m.groupValues[1]
            f["lane${i}Conf"] = m.groupValues[2]
            f["lane${i}Type"] = m.groupValues[3]
        }
        if (f.isEmpty()) return null
        return Parsed("dumpLaneObjects", tag, time, f, msg)
    }

    /** `traffic_light_manager.cc:966 OnLocationUpdate`：目前唯一分布合理的车速候选。 */
    private fun parseLightMgrSpeed(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        grab(msg, "lng:", ",", "lng")?.let { f["lng"] = it }
        grab(msg, "lat:", ",", "lat")?.let { f["lat"] = it }
        grab(msg, "speed:", ",", "sp")?.let { f["speed"] = it }
        grab(msg, "timestamp_ms:", ",", "ts")?.let { f["timestampMs"] = it }
        if (f.isEmpty()) return null
        return Parsed("lightMgrSpeed", tag, time, f, msg)
    }

    /**
     * `navi_scene.cc:4679 UpdateTrafficLightData`：灯态服务下发的原始码。
     *
     * **一律原样透传，不做颜色映射**：11/28 样本里出现过 `light_status=102`（3 帧），
     * 而 AIDL 侧已知的 `3红/5绿/7黄` 是**另一条通道**的码表（`AidlLights`），
     * 两边是否同一码空间没有任何证据。把它硬映射成"绿"或"未知以外的任何值"，
     * 都等于给车端一个编出来的灯色。页面照原码显示并标"未标定"即可。
     */
    private fun parseLightRaw(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        for (key in listOf(
            "rsp_type", "remain_time", "light_status", "next_light_status",
            "hd", "confidence_level", "is_hide", "timer", "dir", "guide_data size",
        )) {
            grab(msg, "$key:", ",", key)?.trimEnd('}', ' ')?.let { f[key] = it }
        }
        if (f.isEmpty()) return null
        return Parsed("lightRaw", tag, time, f, msg)
    }

    /** `traffic_light_manager.cc:882`：回调/请求类型与灯列表长度。 */
    private fun parseLightUpdate(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        grab(msg, "callback_type:", ",", "cb")?.let { f["callbackType"] = it }
        grab(msg, "req_type:", ",", "rq")?.let { f["reqType"] = it }
        grab(msg, "light_list_size:", ",", "ls")?.let { f["lightListSize"] = it }
        if (f.isEmpty()) return null
        return Parsed("lightUpdate", tag, time, f, msg)
    }

    /** `HD_RES_SUCCESS` 文本：HD 资源是否真加载的硬判据。 */
    private fun parseHdResourceStatus(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        grab(msg, "hd_status_str:", ",", "s")?.trimEnd('}', ',', ' ')?.let { f["hdStatusStr"] = it }
        grab(msg, "hd_status:", ",", "st")?.trimEnd('}', ',', ' ')?.let { f["hdStatus"] = it }
        grab(msg, "format:", ",", "fmt")?.trimEnd('}', ',', ' ')?.let { f["hdVersionFormat"] = it }
        if (f.isEmpty()) return null
        return Parsed("hdResourceStatus", tag, time, f, msg)
    }

    /** 中文拥堵气泡：`text` + 拥堵段起止 + 路线/区域身份。 */
    private fun parseHdTrafficBubble(time: String, tag: String, msg: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        grab(msg, "text:", ",", "t")?.let { f["text"] = it }
        grab(msg, "jam_start:", ",", "js")?.let { f["jamStart"] = it }
        grab(msg, "jam_end:", ",", "je")?.let { f["jamEnd"] = it }
        grab(msg, "route_id:", ",", "rid")?.let { f["routeId"] = it }
        grab(msg, "area_id:", ",", "aid")?.let { f["areaId"] = it }
        if (f.isEmpty()) return null
        return Parsed("hdTrafficBubble", tag, time, f, msg)
    }

    /** `road_match`：定位融合质量（航向/高度/精度/质量码），AIDL 没有。 */
    private fun parseRoadMatchQuality(time: String, tag: String, msg: String): Parsed? {
        val i = msg.indexOf("road_match:")
        if (i < 0) return null
        val seg = msg.substring(i)
        val f = LinkedHashMap<String, String>()
        grab(seg, "cs:", ",", "cs")?.let { f["course"] = it }
        grab(seg, "alt:", ",", "alt")?.let { f["alt"] = it }
        grab(seg, "p_a:", ",", "pa")?.let { f["pA"] = it }
        grab(seg, "acc:", ",", "acc")?.let { f["acc"] = it }
        grab(seg, "q_c:", ",", "qc")?.let { f["qC"] = it }
        grab(seg, "slc:", ",", "slc")?.let { f["slc"] = it }
        if (f.isEmpty()) return null
        return Parsed("roadMatchQuality", tag, time, f, msg)
    }

    private fun parseGuideInfo(time: String, tag: String, msg: String): Parsed? {
        val fields = LinkedHashMap<String, String>()
        // 长键名，避免命中 nextSpecIntersectionType / newRemainDistance 之类
        grab(msg, "nextIntersectionType:", ",", "type")?.let { fields["nextIntersectionType"] = it }
        grab(msg, "nextIntersectionRoadName:", ",", "road")?.let { fields["nextRoadName"] = it }
        grab(msg, "nextIntersectionRemainDistance:", ",", "dist")
            ?.let { fields["remainDistanceM"] = it }
        // UI 实际显示的限速，可与 AIDL 广播限速交叉校验
        grab(msg, "limitSpeedKmph:", ",", "limit")?.let { fields["limitSpeedKmph"] = it }
        grab(msg, "closeIntersectionLength:", ",", "closeLen")
            ?.let { fields["closeIntersectionLengthM"] = it }
        if (fields.isEmpty()) return null
        return Parsed("guideInfo", tag, time, fields, msg)
    }

    private fun parseLightHttp(time: String, tag: String, msg: String): Parsed? {
        // 云控配置请求不是灯服务：留给 parseCloudHttp，避免 lightHttp 里混两类数据
        if (msg.contains("channel_config")) return null
        val fields = LinkedHashMap<String, String>()
        grab(msg, "reqId =", ",", "reqId")?.let { fields["reqId"] = it }
        HTTP_CODE.find(msg)?.let { fields["code"] = it.groupValues[1] }
        fields["phase"] = when {
            msg.contains("onResponse") -> "response"
            msg.contains("requestHttpGet") -> "request"
            else -> "?"
        }
        if (msg.contains("GetMultiLightsPb")) fields["api"] = "GetMultiLightsPb"
        if (fields.size == 1 && fields["phase"] == "?") return null
        return Parsed("lightHttp", tag, time, fields, msg)
    }

    /*
     * ---- 云控开关快照 ----
     *
     * 三条边界，写死在字段里而不是文档里：
     * 1. 这是**配置读数**，不是数据内容——开关=开也不等于腾讯会输出 link/polyline；
     * 2. `0`/`false` 是"开关关闭"的明确读数，不是"没数据"；
     * 3. 不解析跨行 JSON 请求体：`create json success. data = {` 之后的 businessKey/
     *    moduleKey/gray 是独立日志行，`parse(line)` 是无状态纯函数，跨行关联要改
     *    store 的设计，收益不抵风险，这几行留在原始日志下载里即可。
     */

    /** `enableLinkInfo, config:false` / `IsEnableLinkInfo = 0` */
    private fun parseLinkSwitch(time: String, tag: String, msg: String, which: String): Parsed {
        val fields = LinkedHashMap<String, String>()
        fields["switch"] = which
        fields["value"] = when (which) {
            "enableLinkInfo" -> LINK_SWITCH_BOOL.find(msg)?.groupValues?.get(1) ?: "?"
            else -> LINK_SWITCH_NUM.find(msg)?.groupValues?.get(1) ?: "?"
        }
        fields["state"] = when (fields["value"]) {
            "true", "1" -> "开"
            "false", "0" -> "关"
            else -> "未知"
        }
        // 语义边界跟着数据走：只看 0 会以为"没有 link 数据"，其实是"开关关着"
        fields["meaning"] = "开关值，不是数据内容；开≠一定输出数据"
        return Parsed("cloudLinkSwitch", tag, time, fields, msg)
    }

    /** `load apk cfg, fileName = taahttp_config.json content = {... "useTaa": false}` */
    private fun parseTaaSwitch(time: String, tag: String, msg: String): Parsed {
        val fields = LinkedHashMap<String, String>()
        fields["useTaa"] = TAA_USE.find(msg)?.groupValues?.get(1) ?: "?"
        fields["source"] = if (msg.contains("load apk cfg")) "apk内置" else "运行时配置"
        return Parsed("cloudTaaSwitch", tag, time, fields, msg)
    }

    /**
     * `originSign:install_id=…&nonce=…&reqid=1&reqtime=…/pangu_infra/…<32hex>`
     *
     * 末尾 32 位 hex 疑似签名盐（可能是 AppSecret）：**页面打码展示**，
     * 但这里不脱敏——MITM 复现请求需要原文，日志本来就是本机自用数据。
     */
    private fun parseCloudSign(time: String, tag: String, msg: String): Parsed? {
        val fields = LinkedHashMap<String, String>()
        CLOUD_SIGN.find(msg)?.let { m ->
            fields["installId"] = m.groupValues[1]
            fields["nonce"] = m.groupValues[2]
            fields["reqTime"] = m.groupValues[3]
            fields["salt"] = m.groupValues[4]
        }
        if (fields.isEmpty()) return null
        return Parsed("cloudConfigSign", tag, time, fields, msg)
    }

    /** `req_id = 1 req_url = https://carapi.map.qq.com/pangu_infra/channel_config/config/query` */
    private fun parseCloudReq(time: String, tag: String, msg: String): Parsed? {
        val fields = LinkedHashMap<String, String>()
        CLOUD_REQ_ID.find(msg)?.let { fields["reqId"] = it.groupValues[1] }
        CLOUD_REQ_URL.find(msg)?.let { fields["reqUrl"] = it.groupValues[1] }
        if (fields.isEmpty()) return null
        return Parsed("cloudConfigReq", tag, time, fields, msg)
    }

    /** `configKey = key_pangu_general_control enableTest = 0` */
    private fun parseCloudKey(time: String, tag: String, msg: String): Parsed? {
        val fields = LinkedHashMap<String, String>()
        CLOUD_KEY.find(msg)?.let { fields["configKey"] = it.groupValues[1] }
        CLOUD_ENABLE_TEST.find(msg)?.let { fields["enableTest"] = it.groupValues[1] }
        if (fields.isEmpty()) return null
        return Parsed("cloudConfigKey", tag, time, fields, msg)
    }

    /**
     * 云控 HTTP 行（请求/响应两种）。
     *
     * 真实格式（同一 tag、同一 URL，靠 onResponse/start 区分）：
     * - 响应：`requestHttpPost onResponse: code: +200 url: … reqId:1, time cost=268ms,data length=336`
     * - 请求：`requestHttpPost start reqId = 1, url: …, timeoutMs=8000, data.length=283, headers = {…}`
     * 注意 `data length` 与 `data.length` 两种写法都要认，否则请求行的长度永远空着。
     */
    private fun parseCloudHttp(time: String, tag: String, msg: String): Parsed? {
        val fields = LinkedHashMap<String, String>()
        fields["phase"] = when {
            msg.contains("onResponse") -> "响应"
            msg.contains("start") -> "请求"
            else -> "?"
        }
        HTTP_CODE.find(msg)?.let { fields["code"] = it.groupValues[1] }
        CLOUD_DATA_LEN.find(msg)?.let { fields["dataLen"] = it.groupValues[1] }
        CLOUD_REQ_ID_INLINE.find(msg)?.let { fields["reqId"] = it.groupValues[1] }
        CLOUD_TIMEOUT.find(msg)?.let { fields["timeoutMs"] = it.groupValues[1] }
        if (fields.size == 1 && fields["phase"] == "?") return null
        return Parsed("cloudConfigHttp", tag, time, fields, msg)
    }

    /**
     * `HdNaviDataManager` 的 `Switch:` 行 —— **唯一带变道方向**的日志出口（2026-11-26）。
     *
     * 数据源：腾讯 `sa/c.java` 的 `l()`，逐车道遍历 `HDLaneInfo.switchInfos`。
     * 一行同时给出：方向（switchDir）、变道距离（switchLaneDist）、起始比例（startRatio）、
     * 匝道/收窄/禁变等事件（switchAttach.eventType）、T/Y 分叉（geoWay）、起止车道类型。
     *
     * ## 纪律
     * 1. **只做结构解析，不给语义**：`dir=2` 原样透传，展示层再查码表；
     * 2. `laneRef`（tileId:elementId）是**地图车道 ID**，不是"第几条"；
     *    它与 `laneMatch.lane_TpId` 是否同一命名空间**尚未核准**，这里只如实带出；
     * 3. `Switch:` 存在但没有任何 `[dir:...]` 是**合法帧**（本段无变道点），标 `emptyFrame=1`；
     * 4. 出现次数与解析数不符 / 方括号不闭合 / 超上限 → `partial=1`，
     *    store 据此判 `complete=false`，派生索引与观察项都会拒绝采用。
     */
    private fun parseSwitchLane(time: String, tag: String, msg: String): Parsed? {
        val at = msg.indexOf("Switch:")
        if (at < 0) return null
        val body = msg.substring(at + "Switch:".length)
        val f = LinkedHashMap<String, String>()
        var partial = false
        var idx = 0
        var lastRef = ""
        var rampCount = 0
        var forbidCount = 0
        val dirs = sortedSetOf<String>()

        for (m in SWITCH_ITEM.findAll(body)) {
            if (idx >= MAX_SWITCH_ITEMS) {
                // 超上限 = 帧异常（或正文混进别的东西），不猜
                partial = true
                break
            }
            val g = m.groupValues
            // 归属：本条 `[` 前有引用就用它，否则沿用上一条车道（同车道多条 switchInfo）
            if (g[1].isNotEmpty()) lastRef = g[1] + ":" + g[2]
            f["sw${idx}Lane"] = lastRef
            f["sw${idx}Dir"] = g[3]
            f["sw${idx}StartRatio"] = g[4]
            f["sw${idx}Dist"] = g[5]
            f["sw${idx}Event"] = g[6]
            f["sw${idx}EventSub"] = g[7]
            f["sw${idx}FromKind"] = g[8]
            f["sw${idx}ToKind"] = g[9]
            f["sw${idx}GeoWay"] = g[10]
            dirs.add(g[3])
            if (g[6] == "6") rampCount++
            if (g[6] == "4") forbidCount++
            idx++
        }

        /*
         * 完整性三判据（任一成立即 partial）：
         * 1. 正文 `[dir:` 次数 > 解析数 —— 有片段没被正则吃掉（数值格式变了 / 被截断）；
         * 2. 有 `[dir:` 却没有 `]` —— 行被截在方括号中间；
         * 3. 超过 [MAX_SWITCH_ITEMS]（循环里已标）。
         */
        val opens = body.split("[dir:").size - 1
        if (opens > idx) partial = true
        if (opens > 0 && !body.contains(']')) partial = true

        f["switchCount"] = idx.toString()
        // 有 `Switch:` 前缀但没有一条 switchInfo：合法"本段无变道点"，不是坏帧
        if (idx == 0 && opens == 0) f["emptyFrame"] = "1"
        f["dirSet"] = dirs.joinToString(",")
        f["rampCount"] = rampCount.toString()
        f["forbidCount"] = forbidCount.toString()
        if (partial) f["partial"] = "1"
        return Parsed("hdSwitchLane", tag, time, f, msg)
    }

    /** `ugsGuideExtRes size is N` —— `l()` 执行过的最硬证据（只做加法，不做语义）。 */
    private fun parseUgsSize(time: String, tag: String, msg: String): Parsed? {
        val v = msg.substringAfter("ugsGuideExtRes size is", "").trim().takeWhile { it.isDigit() }
        if (v.isEmpty()) return null
        return Parsed("hdUgsSize", tag, time, linkedMapOf("size" to v), msg)
    }

    /**
     * `isNeedUpdateRoute curPos RoutePos{…}, endPos RoutePos{…}, dist = 98454.11`
     *
     * 这是 `r()` 的**最后一道门**：`return distOnRoute <= 100.0`。
     *
     * `dist` 是"自车 → HD 刷新点"的**路线距离**，不是"距变道点还有多远"。
     * 它单调下降就是在逼近刷新点，是比"盯 Switch 有没有出现"更有效的观测点。
     *
     * `RoutePos.toString()` 形如 `RoutePos{coordstart=392, offset=0.0, lng=…, lat=…, z=0.0}`；
     * 花括号内无嵌套，所以用 `[^}]*` 比 `.*?` 稳（后者在多个 RoutePos 时会跨过去）。
     */
    private fun parseHdGateDist(time: String, tag: String, msg: String): Parsed? {
        val m = HD_GATE_DIST.find(msg) ?: return null
        val f = LinkedHashMap<String, String>()
        f["curCoordStart"] = m.groupValues[1]
        f["endCoordStart"] = m.groupValues[2]
        f["dist"] = m.groupValues[3]
        // 门槛原样带出（对应 r() 里的 100.0）；是否通过由展示层判，解析层只给读数
        f["threshold"] = "100"
        m.groupValues[3].toDoubleOrNull()?.let { f["pass"] = if (it <= 100.0) "1" else "0" }
        return Parsed("hdGateDist", tag, time, f, msg)
    }

    /**
     * 门禁链上的"直接短路"三种：只记成因码。
     *
     * 三种共用一个 kind（`hdGateFlag`）：它们是**顺序短路**关系，同一时刻只会有一个成立，
     * latest 覆盖正好表示"当前卡在哪道门"。
     */
    private fun parseHdGateFlag(time: String, tag: String, msg: String, code: String): Parsed? =
        Parsed("hdGateFlag", tag, time, linkedMapOf("gate" to code), msg)

    /**
     * `LaneGroup:123:456,123:457,…,` —— 末尾带逗号（append 之后才 join）。
     *
     * `laneGroupId` 与 `Switch:` 的 `laneID` **是否同一命名空间未核准**，所以这里不做任何关联。
     * 整串可达数百个 ref，只留前 [HEAD_LANE_REFS] 条供人工核对形态（全量存会挤爆单行上限）。
     */
    private fun parseLaneGroup(time: String, tag: String, msg: String): Parsed? {
        val at = msg.indexOf("LaneGroup:")
        if (at < 0) return null
        val body = msg.substring(at + "LaneGroup:".length)
        val all = body.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val f = LinkedHashMap<String, String>()
        f["count"] = all.size.toString()
        f["first"] = all.firstOrNull() ?: ""
        f["last"] = all.lastOrNull() ?: ""
        f["headRefs"] = all.take(HEAD_LANE_REFS).joinToString(",")
        if (all.size > HEAD_LANE_REFS) f["headTruncated"] = "1"
        // 形状不对（不是纯 tileId:elementId）就是帧异常，不猜
        if (all.any { !LANE_REF.matches(it) }) f["partial"] = "1"
        return Parsed("hdLaneGroup", tag, time, f, msg)
    }

    /** `curRouteId: <main>, curReqUgsRouteId: <ugs>` —— Switch 帧的路线代次来源。 */
    private fun parseHdRouteId(time: String, tag: String, msg: String): Parsed? {
        val m = HD_ROUTE_ID.find(msg) ?: return null
        val f = LinkedHashMap<String, String>()
        f["mainRouteId"] = m.groupValues[1]
        m.groupValues[2].takeIf { it.isNotBlank() }?.let { f["reqUgsRouteId"] = it }
        return Parsed("hdRouteId", tag, time, f, msg)
    }

    /**
     * 开关广播的**送达证据**（只做诊断，不做导航）。
     *
     * `src=logcat` 来自 `LogcatHelperBroadcastReceiver.a()` 的 `TLog.e`：
     * 格式是 `onReceive, componentName : all-log, logcat_switcher is : 1 , logcatLevel : 0`
     * （注意 switcher 与 logcatLevel 之间是 `" , "`，两端都有空格，正则用 `\s*,\s*` 吸收）。
     * `src=debug` 来自 `DebugBroadcastReceiver.onReceive` 的 `TLog.d`，只有级别已开才出现。
     */
    private fun parseLogSwitch(time: String, tag: String, msg: String, src: String): Parsed? {
        val f = LinkedHashMap<String, String>()
        f["src"] = src
        if (src == "logcat") {
            val m = LOGCAT_SWITCH.find(msg) ?: return null
            f["module"] = m.groupValues[1].trim()
            f["switcher"] = m.groupValues[2]
            f["level"] = m.groupValues[3]
        } else {
            val action = msg.substringAfter("onReceive, action:", "").trim()
            if (action.isEmpty()) return null
            f["action"] = action
        }
        return Parsed("tencentLogSwitch", tag, time, f, msg)
    }

    private fun parseHdTurnArrow(time: String, tag: String, msg: String): Parsed? {
        val fields = LinkedHashMap<String, String>()
        // 实测恒为 not enable；措辞兼容 enable/disable 变体，未知给 ?
        fields["enabled"] = when {
            msg.contains("not enable") || msg.contains("disabled") -> "0"
            msg.contains("enable") -> "1"
            else -> "?"
        }
        SRC_FILE.find(msg)?.let { fields["src"] = it.groupValues[1] }
        return Parsed("hdTurnArrow", tag, time, fields, msg)
    }

    /** 取 `pos: lng,lat` 的第二段（lat）。 */
    private fun posSecond(msg: String): String? {
        val i = msg.indexOf("pos:")
        if (i < 0) return null
        val seg = msg.substring(i + 4).trimStart()
        val c1 = seg.indexOf(',')
        if (c1 < 0) return null
        val c2 = seg.indexOf(',', c1 + 1)
        if (c2 < 0) return null
        return seg.substring(c1 + 1, c2).trim().takeIf { it.isNotEmpty() }
    }

    /** 取 `key = 数字` 形式的值（`guidance_result = remain_seconds = 579`）。 */
    private fun eqValue(text: String, key: String): String? {
        val m = Regex("\\b" + Regex.escape(key) + "\\s*=\\s*(-?[0-9.]+)").find(text) ?: return null
        return m.groupValues[1].takeIf { it.isNotEmpty() }
    }

    private fun grab(text: String, prefix: String, delimiter: String, @Suppress("UNUSED_PARAMETER") key: String): String? {
        val i = text.indexOf(prefix)
        if (i < 0) return null
        var p = i + prefix.length
        while (p < text.length && text[p].isWhitespace()) p++
        // snap_text 的值可能含中文，截到第一个分隔符
        val end = text.indexOf(delimiter, p)
        val value = if (end < 0) text.substring(p) else text.substring(p, end)
        return value.trim().takeIf { it.isNotEmpty() }
    }

    private val THREADTIME = Regex(
        """^(\d\d-\d\d) (\d\d:\d\d:\d\d\.\d{3})\s+\d+\s+\d+\s+[A-Z]\s+([^:]+):\s*(.*)$"""
    )
    // 灯条目按键读取：允许带引号/不带引号、字段增减与换序（实测中间还有 text 字段）
    /**
     * 通用三元组：旧写法把经度前缀写死成 120/110~129，成都或更东地区会直接解析失败。
     * 先按通用数字取，再校验经纬度范围与有限性。
     */
    private val POS_TRIPLE = Regex("""\{(-?\d{1,3}\.\d+),(-?\d{1,2}\.\d+),(-?\d+\.\d+)\}""")
    private val LANE_OBJ = Regex("""laneID\s*=\s*(-?\d+)\s+curLaneMatchConf\s*([0-9.]+)\s*type\s*(-?\d+)""")
    private val LAMP_COLOR = Regex(""""?light_type"?\s*[:=]\s*(\d+)""")
    private val LAMP_ARROW = Regex(""""?turn_arrow_type"?\s*[:=]\s*(-?\d+)""")
    private val LAMP_REMAIN = Regex(""""?remain_time"?\s*[:=]\s*(-?\d+)""")
    private val LAMP_TOTAL = Regex(""""?total_time"?\s*[:=]\s*(-?\d+)""")
    private val LAMP_TEXT = Regex(""""?text"?\s*[:=]\s*"?([^",}]*)""")
    private val KEY_LINK_INDEX = Regex("""link_index[:=]\s*(-?\d+)""")
    private val KEY_TIMER = Regex("""timer[:=]\s*(-?\d+)""")
    private val KEY_SHOW = Regex("""show[:=]\s*(\d)""")
    private val LIGHT_ITEM = Regex("""\{"light_type":(\d+),"turn_arrow_type":(-?\d+),"remain_time":(-?\d+),"total_time":(-?\d+)\}""")
    private val CAM_SIZE = Regex("""cameras:size:(\d+)""")
    private val CAM_POINTS = Regex("""points:size:(\d+),\[\[\d+,\((-?\d+\.\d+),(-?\d+\.\d+)""")
    private val CAM_LINEVEC = Regex("""line_vec:\((-?[0-9.]+),(-?[0-9.]+),(-?[0-9.]+),(-?[0-9.]+),(-?[0-9.]+),(-?[0-9.]+)\)""")
    private val HLM_LINE = Regex("""LocLine\{[^}]*?type=(-?\d+),\s*color=(-?\d+),.*?width=([0-9.]+),\s*geometryQuality=([0-9.]+),\s*typeQuality=([0-9.]+)""")
    private val HLM_LANE_CONF = Regex("""curLaneMatchConf=([0-9.]+)""")
    private val HLM_LANE_TYPE = Regex("""\btype=(-?\d+)""")
    private val HLM_WORK_MODE = Regex("mWorkMode=(-?\\d+)")
    private val HLM_CUR_NUM = Regex("mCurLaneNum=(-?\\d+)")
    private val HLM_CUR_CONF = Regex("mCurLaneNumConf=([0-9.]+)")
    private val HLM_TOTAL_CONF = Regex("mTotalLaneCntConf=([0-9.]+)")
    private val HLM_LANE_ID = Regex("laneID=(\\d+)")
    private val HLM_TILE_ID = Regex("tileId=(\\d+)")
    private val HLM_TP_ID = Regex("tpId=(\\d+)")
    private val HLM_POS_ACC = Regex("posAcc=([0-9.Ee-]+)")
    private val HLM_DIR_CONF = Regex("dirConf=([0-9.]+)")
    private val HLM_POS_CONF = Regex("posConf=([0-9.]+)")
    private val HLM_QUALITY_CONF = Regex("qualityConf=([0-9.]+)")
    private val HLM_IS_HD = Regex("isHd=(true|false)")
    private val HLM_IS_AD = Regex("isAdMode=(true|false)")
    private val HLM_OVERVIEW = Regex("isInOverview=(true|false)")
    private val HLM_MATCH = Regex("matchStatus=(true|false)")
    /**
     * `is_changing_lane: false` —— **冒号后可能有空格**（2026-11-28 修）。
     *
     * 旧写法 `is_changing_lane:(true|false)` 在真实样本 `is_changing_lane: false` 上
     * 一帧都命不中，导致 `isChanging` 永远是 null，还被误判成"引擎不打这个字段"。
     */
    private val HLM_CHANGING = Regex("""is_changing_lane\s*:\s*(true|false)""")

    /** `onLaneMatchResultUpdate` 摘要行的三个字段（同一套空格容忍）。 */
    private val MATCH_MODE = Regex("""mLaneMatchMode\s*:\s*(-?\d+)""")
    private val MATCH_STATUS = Regex("""mLaneMatchStatus\s*:\s*(true|false)""")
    private val CHANGING_LANE = Regex("""is_changing_lane\s*:\s*(true|false)""")

    /** `track_service.cc:457` 加速度行：`last_speed = 0, cur_speed = 0, last_acc = 0` */
    private val TRACK_LAST_SPEED = Regex("""last_speed\s*=\s*(-?[0-9.]+)""")
    private val TRACK_CUR_SPEED = Regex("""cur_speed\s*=\s*(-?[0-9.]+)""")
    private val TRACK_LAST_ACC = Regex("""last_acc\s*=\s*(-?[0-9.]+)""")
    private val TRACK_ACC_CNT = Regex("""acc_speed_cnt\s*=\s*(-?\d+)""")

    /** `OnUpdateDistanceToTarget ... type:2,distance:3131`（左边界排除 `callback_type:`）。 */
    private val TARGET_TYPE = Regex("""(?<![A-Za-z_])type:(-?\d+)""")
    private val TARGET_DIST = Regex("""(?<![A-Za-z_])distance:(-?[0-9.]+)""")
    /**
     * 兼容旧写法（无 position 子对象）；新写法走 [parseNextIntersection]。
     *
     * 保留它是因为还有历史样本是这个形状，且有用例钉着。
     */
    private val NEXT_INTERSECTION = Regex("""nextIntersection\{[^}]*intersectionType:(-?\d+),remainDistance:(-?\d+)""")

    /** `nextIntersection` 的扫描窗口长度：足够覆盖 position + type + 剩余字段，又不至于跨到下一节。 */
    private const val NEXT_INTERSECTION_WINDOW = 400

    /** 下一路口的真实类型；`(?<!spec)` 排除 `specIntersectionType`。 */
    private val NI_TYPE = Regex("""(?<!spec)intersectionType:(-?\d+)""")
    private val NI_REMAIN = Regex("""remainDistance:(-?\d+)""")
    /**
     * 诊断三位置源：`originPosition:{ longitude:…,latitude:…,heading:…}`。
     *
     * **名字与花括号之间有一个冒号**（`originPosition:{`）—— 漏掉它整条正则
     * 会静默不匹配（第一次就是这么错的）。heading 在同组内但非末字段，
     * 所以逐字段精确取值，不用 `[^}]*` 兜底。
     */
    private val DIAG_POS = Regex(
        """(originPosition|roadMatchPosition|routeMatchPosition):\s*\{\s*""" +
            """longitude:(-?\d+(?:\.\d+)?),\s*latitude:(-?\d+(?:\.\d+)?),\s*heading:(-?\d+(?:\.\d+)?)""",
    )

    /** 下一路口坐标：`nextIntersection:{ position:{ longitude:…,latitude:…,heading:…},…}` */
    private val DIAG_NEXT_POS = Regex(
        """nextIntersection:\s*\{\s*position:\s*\{\s*longitude:(-?\d+(?:\.\d+)?),\s*latitude:(-?\d+(?:\.\d+)?)""",
    )
    private val LIGHT_COLOR = Regex("\"light_type\":(\\d+)")
    private val LIGHT_ARROW = Regex("\"turn_arrow_type\":(\\d+)")
    private val LIGHT_REMAIN = Regex("\"remain_time\":(\\d+)")
    private val LIGHT_TOTAL = Regex("\"total_time\":(\\d+)")
    private val LIGHT_LINK_INDEX = Regex("link_index:(\\d+)")
    private val LIGHT_TIMER = Regex("timer:(\\d+)")
    private val LIGHT_MAPBIZ = Regex("mapbiz_data size:(\\d+)")
    private val ALT = Regex("alt:(-?[0-9.]+)")
    private val AREA_MATCH_SZ = Regex("""area_match_sz:([^;]*)""")
    private val ROUTE_SEG_MARK = Regex(";k:\\d+,")
    private val GRAB_OBSTACLE = Regex("obstacle-sz:(-?\\d+)")
    private val GRAB_GUARD_STYLE = Regex("style_type:(-?\\d+)")
    private val GRAB_GUARD_CAMERA = Regex("camera_type:(-?\\d+)")
    private val GRAB_RECOMMEND = Regex("recommend:(-?\\d+)")
    /**
     * `recommend` 后紧跟的候选结构：`recommend:2{routeId:677…,areaId:…,index:265,lng,lat,alt,…}`。
     *
     * 只取 routeId（第一个候选）。坐标故意不取：它们是 L1 定位点、坐标系未核实，
     * 一旦进几何就会污染路线形状。
     */
    private val RECOMMEND_ROUTE = Regex("""recommend:-?\d+\{routeId:(\d+)""")
    private val PRE_POS = Regex("pre pos:\\s*(-?[0-9.]+),(-?[0-9.]+)")
    private val CUR_POS = Regex("cur pos:\\s*(-?[0-9.]+),(-?[0-9.]+)")
    private val DELTA_ALT = Regex("delta_altitude\\(m\\)\\s*(-?[0-9.]+)")
    private val MATCH_SPEED = Regex("match_pos\\.speed\\(m/s\\):\\s*(-?[0-9.]+)")
    private val LANE_WORK_MODE = Regex("lane_result:\\{[^}]*?workMode:(-?\\d+)")
    private val GUARDIAN_CONF = Regex("guardian:\\{[^}]*?mc:([0-9.]+)")
    private val GUARDIAN_MCONF = Regex("guardian:\\{[^}]*?m_conf:(-?\\d+)")
    private val EXTRA_MC = Regex("extra:\\{[^}]*?mc:([0-9.]+)")
    private val FRAME_CHANGED = Regex("changed:(-?\\d+)")
    private val FRAME_TIMER = Regex("timer:(-?\\d+)")
    private val FRAME_FPS = Regex("fps:(-?[0-9.]+)")
    private val SUP_LANE = Regex("support_lane_match_mode:(-?\\d+)")
    private val SUP_SPECIAL = Regex("support_special_mode:(-?\\d+)")
    private val SUP_GUIDE = Regex("support_guide_area_mode:(-?\\d+)")
    private val GUIDE_IS_MAIN = Regex("isMain\\s*=\\s*(-?\\d+)")
    private val GUIDE_ROUTE = Regex("guideAreaMatchedRouteId\\s*=\\s*(\\d+)")
    private val GUIDE_SIZE = Regex("hdGuideAreaMatchResult size\\s*:\\s*(\\d+)")
    private val CAM_ENLARGE = Regex("index:(-?\\d+)\\s*distance:(-?[0-9.]+)\\s*priority:(-?\\d+)")
    private val CUR_TS = Regex("cur_timestamp:\\s*(\\d+)")
    private val START_TS = Regex("start_timestamp:\\s*(\\d+)")
    private val TOTAL_TIME = Regex("total_time\\s+(\\d+)")
    private val HTTP_CODE = Regex("code: \\+?(\\d{3})")
    // ---- 云控开关（2026-11-23 真机样本）----
    private val LINK_SWITCH_BOOL = Regex("""enableLinkInfo,\s*config:(true|false)""")
    private val LINK_SWITCH_NUM = Regex("""IsEnableLinkInfo\s*=\s*(\d+)""")
    /**
     * 一条 switchInfo。
     *
     * 前导 `(?:(\d+):(\d+),)?` 是**可选的车道引用**：正则取最左匹配，正文形如
     * `ref1,ref2,[dir:...]` 时命中的正好是紧贴方括号的 `ref2`（= 该条的所有者）；
     * 同一车道有多条 switchInfo 时第二个方括号前是 `;`，该组为空 → 沿用上一条。
     *
     * 数值位用 `[-0-9.Ee+]+`：`double` 经 StringBuilder.append 可能是 `320.5` / `320.0` /
     * `1.0E-4`，写死 `[-\d.]+` 会在科学计数法上整条漏掉。
     */
    private val SWITCH_ITEM = Regex(
        """(?:(\d+):(\d+),)?\[dir:(-?\d+),sRat:([-0-9.Ee+]+),dis:([-0-9.Ee+]+),""" +
            """eType:(-?\d+),sub:(-?\d+),form:(-?\d+),to:(-?\d+),way:(-?\d+)\]""",
    )

    /**
     * 见 [parseHdGateDist]。`dist` 由 `StringBuilder.append(double)` 输出，可能是科学计数法。
     */
    private val HD_GATE_DIST = Regex(
        """isNeedUpdateRoute\s+curPos\s+RoutePos\{[^}]*coordstart=(-?\d+)[^}]*\},\s*""" +
            """endPos\s+RoutePos\{[^}]*coordstart=(-?\d+)[^}]*\},\s*dist\s*=\s*([-0-9.Ee+]+)""",
    )

    /** `tileId:elementId` —— LaneGroup 里的一个车道引用。 */
    private val LANE_REF = Regex("""\d+:\d+""")

    /** LaneGroup 只留前几条 ref 供核对形态，避免整条路线挤爆 4000 字符行上限。 */
    private const val HEAD_LANE_REFS = 6

    /** `curRouteId: 12345, curReqUgsRouteId: 12345` —— 第二个可能为空串。 */
    private val HD_ROUTE_ID = Regex("""curRouteId:\s*([^,\s]+),\s*curReqUgsRouteId:\s*([^,\s]*)""")

    /**
     * 开关广播回执：`onReceive, componentName : all-log, logcat_switcher is : 1 , logcatLevel : 0`
     *
     * 模块名可能带空格（被 `[^,]+?` 非贪婪吃到 `,` 前），switcher 与 level 之间是 `" , "`。
     */
    private val LOGCAT_SWITCH = Regex(
        """componentName\s*:\s*([^,]+?)\s*,\s*logcat_switcher is\s*:\s*(-?\d+)\s*,\s*logcatLevel\s*:\s*(-?\d+)""",
    )

    /**
     * 单帧最多解析多少条 switchInfo。
     *
     * 实测 3 车道 × 1 条 ≈ 230 字符；8 车道 × 3 条 = 24 段约 1.6KB，仍在
     * `MAX_STORED_LINE_CHARS`(4000) 之内。超过 24 说明帧异常，标 partial。
     */
    private const val MAX_SWITCH_ITEMS = 24

    private val TAA_USE = Regex("""\"useTaa\"\s*:\s*(true|false)""")
    /**
     * 签名行：`originSign:install_id=…&nonce=…&reqid=…&reqtime=…<路径><hex 盐>`
     *
     * 两个实测细节（都与"照 32 位 MD5 猜"不符）：
     * 1. 路径与盐之间**没有分隔符**（实测 `…/config/query066be067…`）；
     * 2. 盐是 **33 位** hex，不是 32 位——写死 `{32}` 会静默切掉最后一位。
     * 所以改成"路径后面的行尾 hex 串，至少 16 位"，长度原样上报，不臆断算法。
     */
    private val CLOUD_SIGN = Regex(
        """originSign:install_id=([0-9a-fA-F]+)&nonce=(\d+)&reqid=\d+&reqtime=(\d+)/\S*?([0-9a-fA-F]{16,})\s*$""",
    )
    private val CLOUD_REQ_ID = Regex("""req_id\s*=\s*(\d+)""")
    private val CLOUD_REQ_URL = Regex("""req_url\s*=\s*(\S+)""")
    private val CLOUD_KEY = Regex("""configKey\s*=\s*([A-Za-z0-9_]+)""")
    private val CLOUD_ENABLE_TEST = Regex("""enableTest\s*=\s*(\d+)""")
    /** 响应写 `data length=336`、请求写 `data.length=283`，两种都要认 */
    private val CLOUD_DATA_LEN = Regex("""data[\s.]length\s*=\s*(\d+)""")
    private val CLOUD_REQ_ID_INLINE = Regex("""reqId[:=]\s*(\d+)""")
    private val CLOUD_TIMEOUT = Regex("""timeoutMs\s*=\s*(\d+)""")
    private val SRC_FILE = Regex("\\[([a-z0-9_]+\\.cc):\\d+")

    /**
     * `DumpGuideAreaCenterMatchResult`：`$R` / `$G` 结尾的 id 里有冒号与下划线，
     * 所以 id 用 `[^,]+` 而不是 `\w+`；routeId 后面可能直接换行，用 `[^,\s]+`。
     */
    private val GAC_MATCH = Regex(
        """timestamp:(\d+),workMode:(-?\d+),matchIdx:(-?\d+),""" +
            """guideAreaMatchedGuideAreaId:([^,]+),routeId:([^,\s]+)""",
    )

    /**
     * `main route:{id},{?},[{…}],…,match_pos:{idx,lng,lat,course:…},light:N,distance:N,time:N,road_class:N`
     *
     * 中间那段 `[26,120.62,31.14,0.0,0]` 的字段数以实测为准，不做定长匹配；
     * `match_pos` 的 `course` 在花括号内、用 `course:` 而不是 `,` 分隔。
     */
    private val GS_HEAD = Regex(
        """main route:(\d+),.*?\[([\d.,\-]+)\].*?""" +
            """match_pos:\{(\d+),([\d.]+),([\d.]+),course:([\d.]+)\},""" +
            """light:(\d+),distance:(\d+),time:(\d+),road_class:(\d+)""",
    )
}
