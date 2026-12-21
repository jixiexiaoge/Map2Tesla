package com.jixiexiaoge.drivingassist.pilot

import com.jixiexiaoge.drivingassist.CarrotManFields
import com.jixiexiaoge.drivingassist.navigation.AmapRoadSpeedLimit
import com.jixiexiaoge.drivingassist.navigation.NaviSourceTracker
import com.jixiexiaoge.drivingassist.navigation.NaviV2Constants.STALE_TIMEOUT_MS
import com.jixiexiaoge.drivingassist.navigation.isPlausibleRoadLimitKph
import com.navipilot.amap2tesla.projection.PilotMapPreference
import com.navipilot.amap2tesla.projection.RunMode

internal data class PilotNavigation(
    val source: RunMode?,
    val ageMs: Long?,
    val amapLimit: AmapRoadSpeedLimit?,
)

/** 只消费广播处理器已绑定到原始限速的策略。轮询不能刷新收包时间，也不能把输出当成下一帧输入。 */
internal fun resolvePilotNavigation(
    preference: PilotMapPreference,
    fields: CarrotManFields,
    amap: NaviSourceTracker.Snapshot,
    tencentGuideAgeMs: Long?,
    nowMs: Long,
    smartSpeedEnabled: Boolean,
    policyResetMs: Long,
): PilotNavigation {
    val boundary = amap.updatedAt["ui_route_changed"] ?: Long.MIN_VALUE
    val amapAge = amap.navigationAge(fields, nowMs, boundary)
    val tencentAge = tencentGuideAgeMs?.takeIf { it in 0..STALE_TIMEOUT_MS }
    val source = selectSource(preference, amapAge, tencentAge)
    val age = when (source) {
        RunMode.AMAP -> amapAge
        RunMode.TENCENT -> tencentAge
        null -> null
    }
    val limit = if (source == RunMode.AMAP) {
        amap.roadSpeedLimit?.forPublication(
            fields.noaRouteGeneration, nowMs, boundary, smartSpeedEnabled, policyResetMs,
        )
    } else null
    return PilotNavigation(source, age, limit)
}

private fun NaviSourceTracker.Snapshot.navigationAge(fields: CarrotManFields, nowMs: Long, boundary: Long): Long? {
    fun fresh(name: String) = isFresh(name, nowMs, STALE_TIMEOUT_MS) && updatedAt.getValue(name) >= boundary
    if (!fields.isNavigating || !fresh("navigation_status")) return null
    val hasTurn = fresh("guidance_current") && fields.nTBTTurnType >= 0 && fields.nTBTDist >= 0
    val hasRoute = fresh("route") && route?.let {
        it.routeGeneration == fields.noaRouteGeneration && it.remainingDistanceM != null && it.remainingTimeSec != null
    } == true
    return if (hasTurn || hasRoute) nowMs - updatedAt.getValue("navigation_status") else null
}

private fun selectSource(preference: PilotMapPreference, amapAge: Long?, tencentAge: Long?): RunMode? {
    val amap = amapAge.takeUnless { preference == PilotMapPreference.TENCENT }
    val tencent = tencentAge.takeUnless { preference == PilotMapPreference.AMAP }
    return when {
        amap != null && (tencent == null || amap <= tencent) -> RunMode.AMAP
        tencent != null -> RunMode.TENCENT
        else -> null
    }
}

private fun AmapRoadSpeedLimit.forPublication(
    generation: Long,
    nowMs: Long,
    boundary: Long,
    smartSpeedEnabled: Boolean,
    policyResetMs: Long,
): AmapRoadSpeedLimit? {
    val currentRoute = routeGeneration == generation && receivedAtMs >= boundary
    if (!currentRoute || nowMs - receivedAtMs !in 0..STALE_TIMEOUT_MS || !limitKph.isPlausibleRoadLimitKph()) {
        return null
    }
    val policyFresh = smartSpeedEnabled && policyReceivedAtMs?.let {
        it > policyResetMs && it >= boundary && nowMs - it in 0..STALE_TIMEOUT_MS
    } == true
    return if (policyFresh) this else copy(policyLimitKph = null, policyReceivedAtMs = null)
}
