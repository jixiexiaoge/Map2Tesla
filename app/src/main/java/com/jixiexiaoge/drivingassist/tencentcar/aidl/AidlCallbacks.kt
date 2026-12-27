package com.jixiexiaoge.drivingassist.tencentcar.aidl

/**
 * `ICommonStateListener` 的 17 个回调（编号与参数**全部来自反编译接口定义**）。
 *
 * 之前只消费了 9（`onAutoStatusChangedDetail`，携带 73/74 的 JSON），
 * 其余 16 个一直在被腾讯调用、我们直接丢掉 —— 其中包括车道线(5)、
 * 引导(4)、NMEA(13)、当前路名(16)、途经点 ETA(17) 这些有实际价值的。
 *
 * 参数形态不统一，必须按编号区分，否则 Parcel 读错位会把后面的回调全带偏：
 * - `INT`：1、3
 * - `INT + STRING`：9、11
 * - `STRING + STRING`：8
 * - 无参：7、14
 * - 其余：单个 STRING
 */
internal object AidlCallbacks {

    enum class Param { NONE, INT, STRING, INT_STRING, STRING_STRING }

    const val AUTO_STATUS = 1
    const val PARK_POI_LIST = 2
    const val ROAD_FACILITIES = 3
    const val NAVI_GUIDE = 4
    const val LANE_LINE = 5
    const val HIGHWAY_EXIT = 6
    const val CONTINUE_LAST_NAVI = 7
    const val NAVI_INFO = 8
    const val AUTO_STATUS_DETAIL = 9
    const val DISTRICT_INFO = 10
    const val SETTING_ITEM = 11
    const val ENTRANCE_EXIT = 12
    const val NMEA = 13
    const val NOA_BUTTON = 14
    const val ROUTE_LINK = 15
    const val CURRENT_ROAD_NAME = 16
    const val VIA_ETA = 17

    fun param(code: Int): Param = when (code) {
        AUTO_STATUS, ROAD_FACILITIES -> Param.INT
        AUTO_STATUS_DETAIL, SETTING_ITEM -> Param.INT_STRING
        NAVI_INFO -> Param.STRING_STRING
        CONTINUE_LAST_NAVI, NOA_BUTTON -> Param.NONE
        else -> Param.STRING
    }

    /** 英文名（与反编译一致，便于对照源码与日志）。 */
    fun name(code: Int): String = when (code) {
        AUTO_STATUS -> "onAutoStatusChanged"
        PARK_POI_LIST -> "onParkPoiListChanged"
        ROAD_FACILITIES -> "onRoadFacilities"
        NAVI_GUIDE -> "onNaviGuideInfoChanged"
        LANE_LINE -> "onLaneLineInfoChanged"
        HIGHWAY_EXIT -> "onHighwayExitInfoChanged"
        CONTINUE_LAST_NAVI -> "onShowContinueLastNaviDialog"
        NAVI_INFO -> "updateNaviInfo"
        AUTO_STATUS_DETAIL -> "onAutoStatusChangedDetail"
        DISTRICT_INFO -> "onGetDistrictInfo"
        SETTING_ITEM -> "onSettingItemChange"
        ENTRANCE_EXIT -> "onEntranceAndExitChanged"
        NMEA -> "onNmeaInfoChanged"
        NOA_BUTTON -> "onNoaBtnClick"
        ROUTE_LINK -> "onRouteLinkInfoUpdate"
        CURRENT_ROAD_NAME -> "onCurrentRoadNameUpdate"
        VIA_ETA -> "onViaEtaUpdate"
        else -> "callback#$code"
    }

    /** 中文短名（页面用）。 */
    fun label(code: Int): String = when (code) {
        AUTO_STATUS -> "状态变化"
        PARK_POI_LIST -> "停车场列表"
        ROAD_FACILITIES -> "道路设施"
        NAVI_GUIDE -> "引导变化"
        LANE_LINE -> "车道线变化"
        HIGHWAY_EXIT -> "高速出口"
        CONTINUE_LAST_NAVI -> "续导弹窗"
        NAVI_INFO -> "导航信息"
        AUTO_STATUS_DETAIL -> "状态详情(73/74)"
        DISTRICT_INFO -> "行政区"
        SETTING_ITEM -> "设置项"
        ENTRANCE_EXIT -> "出入口"
        NMEA -> "NMEA"
        NOA_BUTTON -> "NOA 按钮"
        ROUTE_LINK -> "路线链路"
        CURRENT_ROAD_NAME -> "当前路名"
        VIA_ETA -> "途经点 ETA"
        else -> "回调 $code"
    }
}

/**
 * 异步拉取的接口（`ISdkResultCallback`）与用途。
 *
 * 这些接口**没有同步版本**，只能传一个回调 Binder 过去，结果在 binder 线程回来；
 * 而且回调里不带请求标识，所以每个请求必须用**独立的 Binder 实例**，
 * 否则分不清回来的 JSON 属于谁。
 */
internal object AidlAsyncRequests {
    /** 完整导航状态 JSON；39 只返回状态整数。 */
    const val NAVI_STATE = 34

    const val DESCRIPTOR = "com.tencent.wecarnavi.sdk.bean.ISdkResultCallback"
    const val CB_SUCCESS = 1
    const val CB_FAIL = 2

    /**
     * 车道线图标（`getNewestLaneLineInfo`）。
     *
     * **只有 `drawableName`**（如 `map_route_guide_ic_lane_0_a_0`）—— 没有 `recommend`，
     * 也没有几何。旧注释写"能拿到推荐车道与几何"是错的（2026-11-28 体检报告 P2-3 更正）：
     * 推荐位只有 `code8 LineInfoModel` 的 `recommend` 串才有，别再指望 24。
     */
    const val LANE_LINE = 24
    /**
     * **路线列表页的倒计时**（`getRouteListCountDownState`），**不是**路口红绿灯倒计时。
     *
     * 已从默认调度移除：无路线列表页时它会先回 `221 can not found page` 再回调 success，
     * 触发腾讯自己的 `RouteListFragment` NPE（打崩第三方进程）。
     */
    const val LIGHT_COUNTDOWN = 61
    /** 路况分段（异步版，与 42 同步版口径可能不同，留作对照）。 */
    const val TRAFFIC_SEGMENT = 91
    /** 备选路线列表。 */
    const val ROUTE_LIST = 56
    /** 途经点列表。 */
    const val VIA_POINTS = 37
    /**
     * 接口原名 `getCurrentRoadSpeedLimit`，但实测返回的是 **`OverSpeedInfoModel`**
     * （cameraType / overSpeedKind / speedKmph），**没有**可信的独立道路限速；
     * 限速仍以引导里的 `limitSpeedKmph` 为准。保留原名只为对照源码。
     */
    const val SPEED_LIMIT = 77
    /** 导航方向/转向（可用于独立标定 direction 码）。 */
    const val NAVI_DIRECTION = 65
    /** 导航拥堵信息。 */
    const val CONGESTION = 66
    /** 交通引导信息（引导 + 交通事件）。 */
    const val TRAFFIC_GUIDE = 93
    /** 引导段信息。 */
    const val GUIDANCE_SEGMENT = 86
    /** 主路线形状点（**路线 polyline 候选**，静态确认，待抓 JSON）。 */
    const val ROUTE_SHAPE = 94
    /** 目的地属性。 */
    const val DESTINATION_PROPERTY = 92
    /** 定位状态（异步版 74，与推送 73 互补）。 */
    const val LOCATION_STATUS = 74

    /**
     * 80 `getHighwayInstructionAll`：前方服务区/收费站。
     *
     * 只有 `distance/name/rawID/type/saDesc/channelsType` 六个字段，
     * `channelsType` 是**通道位掩码**（bit2=ETC），与车道几何无关。
     * 有导航态门（非导航态回 207），所以调度频率要低。
     */
    const val HIGHWAY_INSTRUCTION = 80

    val KEYS = mapOf(
        NAVI_STATE to "naviStateModel",
        LANE_LINE to "lane",
        LIGHT_COUNTDOWN to "lightCountdown",
        TRAFFIC_SEGMENT to "trafficSegment",
        ROUTE_LIST to "routeList",
        VIA_POINTS to "viaPoints",
        SPEED_LIMIT to "speedLimit",
        NAVI_DIRECTION to "naviDirection",
        CONGESTION to "congestion",
        TRAFFIC_GUIDE to "trafficGuide",
        GUIDANCE_SEGMENT to "guidanceSegment",
        ROUTE_SHAPE to "routeShape",
        DESTINATION_PROPERTY to "destinationProperty",
        LOCATION_STATUS to "locationStatusAsync",
        HIGHWAY_INSTRUCTION to "highwayInstruction",
    )

    /**
     * 业务失败码 → 是否需要退避。
     *
     * - 205 `getNewestLaneLineInfo` 无当前车道图：**正常业务缺数据**，不退避、保留 1 Hz；
     * - 204/206/207：接口在当前模式/页面不可用，按连续失败次数做**有界退避**；
     * - 其它：解析/连接类问题交给重连路径，不在调度层退避。
     */
    fun backoffTicksFor(errorCode: Int, streak: Int): Long? = when {
        errorCode == 205 -> null
        errorCode in setOf(204, 206, 207) && streak >= 3 -> minOf(60L, streak * 5L)
        else -> null
    }

    /** 94 无分片序号：只能确认单片完整候选，绝不按到达顺序拼路线。 */
    fun routeShapeOutcome(json: String?): String {
        if (json.isNullOrBlank()) return "empty"
        val root = AidlJson.parse(json) as? Map<*, *>
        val total = (root?.get("total") as? Number)?.toDouble()
            ?.takeIf { it in 0.0..Int.MAX_VALUE.toDouble() && it % 1.0 == 0.0 }?.toInt()
        val points = root?.get("shapePoints") as? List<*>
        return when {
            total == null || points == null -> "invalid"
            points.size > ROUTE_CHUNK_MAX || points.size > total -> "invalid"
            !points.all(::routePointValid) -> "invalid"
            total == 0 -> "empty"
            total <= ROUTE_CHUNK_MAX && points.size == total -> "success"
            else -> "partial"
        }
    }

    private fun routePointValid(value: Any?): Boolean {
        val point = value as? Map<*, *> ?: return false
        val lat = (point["lat"] as? Number)?.toDouble()
        val lon = (point["lng"] as? Number)?.toDouble()
        val latitudeValid = lat != null && lat in -LATITUDE_MAX..LATITUDE_MAX
        val longitudeValid = lon != null && lon in -LONGITUDE_MAX..LONGITUDE_MAX
        return latitudeValid && longitudeValid
    }

    private const val ROUTE_CHUNK_MAX = 3000
    private const val LATITUDE_MAX = 90.0
    private const val LONGITUDE_MAX = 180.0
}
