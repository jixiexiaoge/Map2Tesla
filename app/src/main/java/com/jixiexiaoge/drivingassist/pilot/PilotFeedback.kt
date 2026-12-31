package com.jixiexiaoge.drivingassist.pilot

import com.jixiexiaoge.drivingassist.data.CarrotDisplaySnapshot
import com.jixiexiaoge.drivingassist.data.CommaConnectionDisplay
import com.jixiexiaoge.drivingassist.data.CompactTelemetry
import com.jixiexiaoge.drivingassist.data.toDisplaySnapshot
import kotlin.math.roundToInt

internal fun CompactTelemetry?.pilotFeedback(connection: CommaConnectionDisplay): CarrotDisplaySnapshot? =
    if (connection == CommaConnectionDisplay.Compact) this?.toDisplaySnapshot() else null

internal fun CarrotDisplaySnapshot?.speedSourceLabel(isEn: Boolean): String {
    fun tr(zh: String, en: String) = if (isEn) en else zh
    if (this?.desiredSpeedKph == null) return tr("暂无建议", "No suggestion")
    return when (desiredSource?.trim()?.lowercase()) {
        "cruise" -> tr("巡航设定", "Cruise setting")
        "roadlimitspeed", "roadlimit" -> tr("道路限速", "Road limit")
        "curve" -> tr("弯道", "Curve")
        "atc" -> tr("ATC 转向", "ATC")
        "section" -> tr("区间测速", "Section limit")
        "speedcamera", "cam" -> tr("测速点", "Speed camera")
        else -> tr("来源未知", "Unknown source")
    }
}

internal fun CarrotDisplaySnapshot.pilotNotice(isEn: Boolean): String? {
    fun tr(zh: String, en: String) = if (isEn) en else zh
    alert?.let {
        val message = listOfNotNull(it.first, it.second).distinct().joinToString(" · ")
        return message.ifBlank { tr("请查看车端告警", "Check vehicle alert") }
    }
    val sectionNotice = section?.let { zone ->
        val details = listOfNotNull(
            zone.averageKph?.roundToInt()?.let { tr("均速 $it km/h", "Avg $it km/h") },
            zone.remainingM?.roundToInt()?.let { tr("剩余 $it m", "$it m left") },
        )
        if (details.isEmpty()) null else (listOf(tr("区间测速", "Section")) + details).joinToString(" · ")
    }
    return sectionNotice ?: laneNotice(isEn)
}

private fun CarrotDisplaySnapshot.laneNotice(isEn: Boolean): String? {
    fun tr(zh: String, en: String) = if (isEn) en else zh
    val phase = when (laneChange?.state) {
        "preLaneChange" -> tr("准备变道", "Preparing lane change")
        "laneChangeStarting" -> tr("变道中", "Changing lanes")
        "laneChangeFinishing" -> tr("变道收尾", "Finishing lane change")
        else -> return null
    }
    return when (laneChange.direction) {
        "left" -> "← $phase"
        "right" -> "$phase →"
        else -> phase
    }
}
