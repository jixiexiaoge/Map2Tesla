package com.jixiexiaoge.drivingassist.tencentcar

/**
 * 腾讯车机版「控制下行」协议常量与参数构造（12.0.0）。
 *
 * 依据（jadx + 真机双向确认）：
 * `WECARNAVIAUTO_STANDARD_BROADCAST_RECV`
 *   → `com.tencent.wecarnavi.sdk.broadcast.NaviBroadcastReceiver`
 *   → `mt.b.r()`（handleActionGoHomeOrCompany），读 `EXTRA_OPERA`。
 *
 * 真机实测（vivo / wecarnavi v9.11.0.159）：
 * - `EXTRA_OPERA = 0` → 回家（1 分钟 286 米）
 * - `EXTRA_OPERA = 1` → 去公司（8 分钟 3.6 公里，目的地不同）
 *
 * 单独抽成对象的理由：这些常量写错时**编译和运行都不报错**，只是车机没反应，
 * 属于最难排查的一类问题。用纯 JVM 单测把它们钉死，比事后抓日志便宜得多。
 */
internal object TencentCarNavCommand {

    const val ACTION_RECV = "WECARNAVIAUTO_STANDARD_BROADCAST_RECV"

    const val KEY_TYPE = "KEY_TYPE"
    const val EXTRA_OPERA = "EXTRA_OPERA"
    const val SOURCE_APP = "SOURCE_APP"
    const val SOURCE_VALUE = "Navipilot"

    /** `NAVI_TO_HOME_COMPANY`，已确认在 RECV 分发表注册（可用的那 17 个之一）。 */
    const val TYPE_HOME_COMPANY = 1004

    /** `NAVI_TO_POI`：当 `RPTYPE=0` 时直接读取 `LAT/LON/COORD/POINAME` 发起导航（无需 POILIST）。 */
    const val TYPE_NAVI_TO_POI = 1008

    const val EXTRA_RPTYPE = "RPTYPE"
    const val EXTRA_LAT = "LAT"
    const val EXTRA_LON = "LON"
    const val EXTRA_COORD = "COORD"
    const val EXTRA_POINAME = "POINAME"

    /** `EXTRA_OPERA` 的两个已实测取值。 */
    const val OPERA_HOME = 0
    const val OPERA_COMPANY = 1

    /**
     * 构造「回家 / 去公司」的 extras。
     *
     * 注意：腾讯在**导航进行中**会拒绝该指令
     * （`The operation is not supported in navigation!`），调用方需要提示先退出导航。
     */
    fun homeCompanyExtras(opera: Int): Map<String, Any> = linkedMapOf(
        KEY_TYPE to TYPE_HOME_COMPANY,
        EXTRA_OPERA to opera,
        SOURCE_APP to SOURCE_VALUE,
    )

    /**
     * 构造「按 WGS-84 经纬度直接发起导航」的 extras（`KEY_TYPE=1008, RPTYPE=0, COORD=0`）。
     * 腾讯内部 `mt.b.k(Bundle)` 在 `COORD=0` 时自动将 WGS-84 转为 GCJ-02 并调用 `startNaviWithEndNote`。
     */
    fun naviToCoordinateExtras(latWgs: Double, lonWgs: Double, poiName: String): Map<String, Any> = linkedMapOf(
        KEY_TYPE to TYPE_NAVI_TO_POI,
        EXTRA_RPTYPE to 0,
        EXTRA_LAT to latWgs,
        EXTRA_LON to lonWgs,
        EXTRA_COORD to 0,
        EXTRA_POINAME to poiName,
        SOURCE_APP to SOURCE_VALUE,
    )
}
