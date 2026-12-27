package com.jixiexiaoge.drivingassist.tencentcar.logcat

/**
 * 入库前的**正文级**过滤（只有 8877 用）。
 *
 * 为什么只能在 app 侧做：shell 的 `logcat -s` 只认 tag，没法按正文过滤，
 * 所以 `Pangu` 的 ~78 行/秒会全额占满 `-t` 窗口。实测这 78 行里约 62 行/秒是
 * `location_proxy*.cc` 的事件分发噪音（正文为空、只有 `main_runner_=` 或对象地址）。
 *
 * 判据用**源文件名**而不是正文关键词：有价值的行都带明确的 `.cc` 文件名，
 * 噪音行没有。没列进 [RULES] 的 tag 一律放行，保证"未知 tag 不误杀"。
 */
internal object EngineLogFilter {

    /**
     * tag → 必须命中的正文标记（源文件名 / 函数名）。
     *
     * 依据 2026-11-22 17:19 OPPO 导航态实测分组统计：
     * - Pangu 里保留 track_service / scene_resource / route_map_ad_data_service /
     *   location_reporter* / simplification_manager，丢弃 location_proxy* 与空正文；
     * - MapBiz_NAV 里丢弃 UpdateOverlayOptions，保留 HD 数据与段信息。
     */
    private val RULES: Map<String, List<String>> = mapOf(
        "Pangu" to listOf(
            "track_service.cc",
            "scene_resource.cc",
            "route_map_ad_data_service.cc",
            "location_reporter.cc",
            "location_reporter_util.cc",
            "location_reporter_controller.cc",
            "simplification_manager.cc",
            /*
             * 2026-11-23：云控开关的两条来源。**必须在这里放行**——
             * 只把 tag 加进白名单是不够的，`Pangu` 的正文规则会把这两行之下的所有行丢掉，
             * 于是页面上的云控卡永远空白（这个坑很容易在"只改白名单"时踩到）。
             */
            "cloud_config_manager.cc",
            "pangu_api.cc",
        ),
        "MapBiz_NAV" to listOf(
            "map_biz_instance_hd_impl.cc",
            "UpdateGuidanceSegmentInfo",
            "UpdateNaviGuidanceSegmentInfo",
            "UpdateLocationAndFrameRate",
        ),
    )

    /** 该 tag 是否有正文规则（没有就全放行）。 */
    fun hasRule(tag: String): Boolean = RULES.containsKey(tag)

    /**
     * 黑名单：**已知无信息量**的刷屏行（2026-11-28）。
     *
     * 为什么是黑名单而不是把整条 tag 塞进 [RULES] 白名单：
     * 白名单只认识"已知有价值"的标记，一旦腾讯给同 tag 加了新字段，新行会被静默丢掉；
     * 而这里三条噪音都是**固定文案**，按整句匹配就能精确剔除，语义上没有误杀面。
     *
     * 收益（11/28 的 5,096 条样本实测）：
     * - `_RouteDataProcessorManager` 的 `specified_type_intervals is empty` 560 条；
     * - `_laneGradual` 的 `IsDynamicGradualDataValid` + `dynamic gradual data invalid` 315 条；
     * - `PanguNaviScene` 的 `hdGuideAreaMatchResult size :0` 99 条 + 空正文 `CheckRouteCondUpdate` 48 条。
     *
     * 合计约 1,022 条 / 20%，全部挤在 `WHITELIST_MAX_LINES = 700` 的读取窗口里 ——
     * 剔除前，一分钟就能把 `dumpLaneSummary` 挤出窗口（样本里出现过 102 秒的 dump 间隔）。
     */
    private val DROP_RULES: Map<String, List<Regex>> = mapOf(
        "_RouteDataProcessorManager" to listOf(
            Regex("""specified_type_intervals is empty"""),
        ),
        "_laneGradual" to listOf(
            Regex("""IsDynamicGradualDataValid"""),
            Regex("""dynamic gradual data invalid"""),
        ),
        "PanguNaviScene" to listOf(
            // `size :0` 才是噪音；`size :3` 表示匹配到了引导区，必须留
            Regex("""hdGuideAreaMatchResult size\s*:\s*0\s*\]?\s*$"""),
            // 只有**正文为空**的才是噪音；带后续字段的行保留
            Regex("""CheckRouteCondUpdate\]?\s*$"""),
        ),
    )

    /**
     * 入库前脱敏。
     *
     * `PanguNaviScene/traffic_light_controller` 的请求 URL 会带 `imei=` 与 20 帧
     * `gps_point` 历史；8877 支持整包下载，原样落盘等于把 IMEI 写进可分享文件里。
     * 只替换 `imei=` 的值，不动其它字段（定位仍是本车自己的数据）。
     */
    private val IMEI = Regex("imei=([0-9A-Za-z]+)")

    fun redact(line: String): String =
        if (!line.contains("imei=")) line else line.replace(IMEI, "imei=***")

    /**
     * 入库单行上限（护栏，不是裁剪规则）。
     *
     * 实测最长真行 3.5KB（PanguNaviScene 车道 dump / BaseConfig 的整段 JSON），
     * 4KB 之上只可能是病态行（内联整包 JSON、二进制误入日志）。
     * 一旦命中就保留头部并附截断说明，行情报仍在，缓冲不会被单行吃掉。
     */
    const val MAX_STORED_LINE_CHARS = 4_000

    fun capForStore(line: String, max: Int = MAX_STORED_LINE_CHARS): String =
        if (line.length <= max) line
        else line.take(max) + "…[截断 ${line.length - max} 字符]"

    /** 一行是否应入库。解析不出 tag 的行放行，避免误杀。 */
    fun keep(line: String): Boolean {
        val tag = EngineLogParser.tagOf(line) ?: return true
        // 先判黑名单：三类噪音都在"整条 tag 本来全放行"的范围内，白名单管不到
        DROP_RULES[tag]?.let { patterns ->
            if (patterns.any { it.containsMatchIn(line) }) return false
        }
        val markers = RULES[tag] ?: return true
        return markers.any { line.contains(it) }
    }
}
