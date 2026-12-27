package com.jixiexiaoge.drivingassist.tencentcar.aidl

/**
 * `RouteEventModel` 的**换代信号**判定。
 *
 * 为什么单独拎出来：本批 6 次「成功重算」之后引导内容确实换了
 * （17:17:28 剩余距离 3084→3853、动作原码 2→4），但 routeEpoch 一直是 2 ——
 * 因为换代只在 47/48 上做，重算事件只被记录展示。
 *
 * 判据必须保守：
 * - `isRouteSucc == true` **且** `resultCode == 0` 才算成功；
 * - 只收到"偏航开始"/"重算请求"不算 —— 还没有新路线；
 * - `key` 只作诊断指纹：**实测 6 次成功重算的载荷完全相同**（没有 routeId），
 *   所以真正去重必须由调用方按时间窗做，不能拿 key 判重。
 *
 * 这里只做判定，不碰任何状态（换代由 Bridge 统一入口执行）。
 */
internal object RouteModelSignal {

    data class Verdict(
        /** 是否构成一次成功重算 */
        val success: Boolean,
        /** 去重键：优先路线 id，没有就退化为载荷指纹 */
        val key: String,
    )

    fun of(json: String): Verdict? {
        if (json.isBlank()) return null
        val obj = AidlJson.parse(json) as? Map<*, *> ?: return null
        val succ = obj["isRouteSucc"] as? Boolean == true
        val resultCode = (obj["resultCode"] as? Number)?.toInt()
        val key = (obj["routeId"] ?: obj["routeIdentify"] ?: obj["routeID"] ?: obj["id"])
            ?.toString()?.takeIf { it.isNotBlank() }
            ?: json.hashCode().toString()
        return Verdict(success = succ && resultCode == 0, key = key)
    }

    /**
     * 这次成功重算要不要**真的**换代。
     *
     * 载荷没有 routeId（6 次成功的 JSON 逐字节相同），只能靠时间区分
     * "同一事件的重复回调"与"两次真实重算"。窗口取值依据详见
     * `TencentAidlHub.ROUTE_MODEL_DEDUPE_MS` 的注释（实测两次真重算最小间隔 2237ms）。
     */
    fun acceptsSuccess(nowMs: Long, lastSuccessAtMs: Long, windowMs: Long): Boolean =
        nowMs - lastSuccessAtMs > windowMs
}
