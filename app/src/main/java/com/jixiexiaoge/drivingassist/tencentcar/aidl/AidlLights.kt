package com.jixiexiaoge.drivingassist.tencentcar.aidl

import com.jixiexiaoge.drivingassist.navigation.TrafficSignalData

/**
 * 红绿灯灯色语义（**已由实车观察确认**）。
 *
 * | lightType | 颜色 |
 * |---|---|
 * | 3 | 红 |
 * | 5 | 绿 |
 * | 7 | 黄 |
 *
 * 依据：
 * 1. 反编译 `MultiLightCountdownTimerInfo.isValid()` 只接受 3/5/7 —— 三态，无第四种；
 * 2. `ba/j.java` 里 `lightType==3 && remainTime<=5` 触发 `red_light_bg_flashing` 红灯闪烁；
 * 3. **2026-11-21 00:2x 用户在路口实车对照画面确认：3 红、5 绿、7 黄**。
 *
 * 页面 JS 里有一份同样的映射（颜色渲染需要它），改这里时**必须同步改
 * `assets/aidl-probe.html` 的 `LIGHT_COLORS`**，否则会出现"文字说红、色块是绿"。
 */
internal object AidlLights {

    const val RED = 3
    const val GREEN = 5
    const val YELLOW = 7

    /**
     * push74 的一帧 → 7714 的 `traffic_signal`（2026-11-28）。
     *
     * ## 只发红/绿，黄与未标定码一律 null
     *
     * `TrafficSignalData` 协议里**没有黄灯位**（只有 red/green/left/right/uturn）。
     * 把黄灯(7)映射成红或绿都是编事实；留在"上一帧绿灯继续数到 0"更糟 —— 车端会把
     * `greenOn=true, remain=0` 继续当绿灯读。所以黄灯与未知码一律返回 null，
     * 由调用方撤销，车端显示"没有灯态"而不是一个错颜色。
     *
     * `remain` 越界（负数/超 999）也当没有：那是坏帧，不是"还剩 0 秒"。
     *
     * 多灯组（同一路口多个方向）只取**第一组可见气泡的第一盏** —— 与 [summarize] 同口径；
     * 逐方向展开（左转灯/直行灯分开）需要车端协议支持，当前协议没有这个位。
     */
    fun toTrafficSignalData(json: String?): TrafficSignalData? {
        val root = AidlJson.parse(json) as? Map<*, *> ?: return null
        val bubbles = root["bubbleInfo"] as? List<*> ?: return null
        var lightType: Int? = null
        var remain: Int? = null
        for (bubble in bubbles) {
            val map = bubble as? Map<*, *> ?: continue
            if (map["show"] == false) continue
            val lights = map["lightInfo"] as? List<*> ?: continue
            val first = lights.firstOrNull() as? Map<*, *> ?: continue
            lightType = (first["lightType"] as? Number)?.toInt() ?: continue
            remain = (first["remainTime"] as? Number)?.toInt()?.takeIf { it in 0..999 }
            break
        }
        val type = lightType ?: return null
        val sec = remain ?: return null
        return when (type) {
            RED -> TrafficSignalData(visible = true, redValid = true, redOn = true, redRemainSec = sec)
            GREEN -> TrafficSignalData(visible = true, greenValid = true, greenOn = true, greenRemainSec = sec)
            // 黄灯(7) / 未标定码：没有对应协议位，返回 null 让调用方撤销
            else -> null
        }
    }

    fun label(lightType: Int): String? = when (lightType) {
        RED -> "红"
        GREEN -> "绿"
        YELLOW -> "黄"
        else -> null
    }

    /** 灯色对应的 CSS 类（页面用 `.light.red/.green/.yellow`）。 */
    fun colorClass(lightType: Int): String? = when (lightType) {
        RED -> "red"
        GREEN -> "green"
        YELLOW -> "yellow"
        else -> null
    }

    /**
     * 把一条 74 的 JSON 压成一句人话，例如 `红 19s`、`绿 12s`、`黄 3s`。
     *
     * 只取第一组 `show != false` 气泡的第一盏灯 —— 页面本来也是这个口径，
     * 多组气泡（同路口多个方向）在页面上会逐一列出，这里只用于列表/日志摘要。
     */
    fun summarize(json: String?): String? {
        val root = AidlJson.parse(json) as? Map<*, *> ?: return null
        val bubbles = root["bubbleInfo"] as? List<*> ?: return null
        for (bubble in bubbles) {
            val map = bubble as? Map<*, *> ?: continue
            if (map["show"] == false) continue
            val lights = map["lightInfo"] as? List<*> ?: continue
            val first = lights.firstOrNull() as? Map<*, *> ?: continue
            val type = (first["lightType"] as? Number)?.toInt() ?: continue
            val remain = (first["remainTime"] as? Number)?.toInt()
            val label = label(type) ?: "码$type"
            return if (remain == null) label else "$label ${remain}s"
        }
        return null
    }
}
