package com.jixiexiaoge.drivingassist.tencentcar.aidl

/**
 * `push 74`（业务码 74，事务 9）里 `bubbleInfo[]` 的**观测层**解析。
 *
 * ## 为什么要单独解析
 * 现在 `AidlLights.summarize()` 只取第一条可见气泡的 `lightType/remainTime`（灯色 + 倒计时），
 * 剩下这些字段全被丢掉：
 *
 * ```
 * linkId / linkIndex / id     路口与链路身份（灯挂在哪条 link 上）
 * point{lat,lng,offsetLength,z,coorStart}   灯的空间位置
 * show / style / timer / isAnimation        显示与动画状态
 * eventData                   385 字节 protobuf（车道闪烁/滚动引导线）
 * ```
 *
 * 这些正是"HD 导航气泡"与车道引导线研究的入口，所以先**原样保留 + 摘要**，
 * 不做任何语义推断（不判断灯属于哪条车道、不推断箭头方向）。
 *
 * ## eventData 只给摘要
 * 385 字节数组塞进 1Hz 页面会把 `/api` 撑大，所以只暴露长度与"是否含已知键"的标记；
 * 原始字节仍在 NDJSON 里，需要细看走 `/eventdata?seq=` 按需解码。
 */
/** 一盏灯的原始观测（颜色码/倒计时/箭头码），不做语义映射 */
internal data class HdLight(
    val lightType: Int?,
    val remainTime: Int?,
    val totalTime: Int?,
    val turnArrowType: Int?,
)

internal data class HdBubble(
    /** null = 载荷里没有 linkId（未知），不是 0 */
    val linkId: Long?,
    val linkIndex: Int,
    val id: String,
    val lat: Double?,
    val lng: Double?,
    val offsetLength: Double?,
    val z: Double?,
    val coorStart: Int?,
    /** null = 载荷里没有 show 字段（未知）；不能默认"可见" */
    val show: Boolean?,
    val style: Int?,
    val isAnimation: Boolean?,
    val timer: Long?,
    val lightCount: Int,
    /** 第一条灯的颜色码（3 红 / 5 绿 / 7 黄），没有灯则为 null */
    val firstLightType: Int?,
    /**
     * 第一条灯的 `turnArrowType` 原始值。
     *
     * 语义**未核准**（0/1 各对应哪根箭头要有画面/视频对照），所以只保留原值可查，
     * 不映射成 left/right/uturn。
     */
    val firstTurnArrowType: Int?,
    /** 该气泡里**全部**灯（上限 6）：一次路口可能同时挂多个方向灯 */
    val lights: List<HdLight>,
    val eventBytes: Int,
    /** eventData 里出现过的已知键（只做字符串匹配，不解 protobuf 语义） */
    val eventMarks: List<String>,
)

internal object AidlHdBubble {

    /**
     * eventData 里我们已经在日志里实证到的键名。
     *
     * 注意：这是**字符串扫描**，不是 protobuf 反序列化 —— 只能说明"这帧的字节流里出现了该键"，
     * 不能据此断言相位时序，更不能拿去生成控制指令。
     */
    private val KNOWN_EVENT_MARKS = listOf(
        "light_count_down",
        "first_blink_s",
        "first_blink_e",
        "first_scroll_s",
        "first_scroll_e",
    )

    /** 单帧气泡上限：防止异常载荷把页面撑爆（实测一帧 20~30 个）。 */
    private const val MAX_BUBBLES = 40

    fun parse(json: String?): List<HdBubble> {
        val root = AidlJson.parse(json) as? Map<*, *> ?: return emptyList()
        val bubbles = root["bubbleInfo"] as? List<*> ?: return emptyList()
        val result = ArrayList<HdBubble>(minOf(bubbles.size, MAX_BUBBLES))
        for (item in bubbles.take(MAX_BUBBLES)) {
            val map = item as? Map<*, *> ?: continue
            val point = map["point"] as? Map<*, *>
            val lights = map["lightInfo"] as? List<*>
            // eventData 真机是 int 数组（NDJSON 里 [8,1,26,-4,...]），不是字符串。
            // 早先用 `as? String` 读，恒为 null → eventBytes=0/eventMarks=[]，
            // 于是"车道引导线标记"在页面上永远不显示。这里把两种形态都归一化成
            // 「字节数 + 可读文本」，再做纯字符串标记扫描（不做 protobuf 语义解析）。
            val eventRaw = map["eventData"]
            val eventBytes = when (eventRaw) {
                is List<*> -> eventRaw.size
                is String -> eventRaw.length
                else -> 0
            }
            val eventText = when (eventRaw) {
                is List<*> -> eventRaw.mapNotNull { (it as? Number)?.toInt() }
                    .joinToString("") { (it and 0xFF).toChar().toString() }
                is String -> eventRaw
                else -> ""
            }
            result += HdBubble(
                linkId = linkIdentity(map["linkId"]),
                linkIndex = int(map["linkIndex"]) ?: -1,
                id = map["id"] as? String ?: "",
                lat = coord(point?.get("lat"), lat = true),
                lng = coord(point?.get("lng"), lat = false),
                offsetLength = double(point?.get("offsetLength")),
                z = double(point?.get("z")),
                coorStart = int(point?.get("coorStart")),
                show = map["show"] as? Boolean,
                style = int(map["style"]),
                isAnimation = map["isAnimation"] as? Boolean,
                timer = longOrNull(map["timer"]),
                lightCount = lights?.size ?: 0,
                firstLightType = (lights?.firstOrNull() as? Map<*, *>)?.let { int(it["lightType"]) },
                firstTurnArrowType = (lights?.firstOrNull() as? Map<*, *>)?.let { int(it["turnArrowType"]) },
                lights = lights.orEmpty().take(6).mapNotNull { raw ->
                    val m = raw as? Map<*, *> ?: return@mapNotNull null
                    HdLight(
                        lightType = int(m["lightType"]),
                        remainTime = int(m["remainTime"]),
                        totalTime = int(m["totalTime"]),
                        turnArrowType = int(m["turnArrowType"]),
                    )
                },
                eventBytes = eventBytes,
                eventMarks = if (eventText.isEmpty()) emptyList() else {
                    KNOWN_EVENT_MARKS.filter { eventText.contains(it) }
                },
            )
        }
        return result
    }

    /**
     * 严格整数：小数、溢出、非有限值一律拒绝。
     *
     * 之前用 `(Number).toInt()`，`1.5` 会被静默截断成 `1`，把"非法载荷"变成"合法枚举"。
     */
    private fun int(value: Any?): Int? {
        val d = (value as? Number)?.toDouble() ?: return null
        if (!d.isFinite() || d % 1.0 != 0.0 || d < Int.MIN_VALUE || d > Int.MAX_VALUE) return null
        return d.toInt()
    }

    /**
     * 严格 64 位身份：先转 Double 会丢精度（2^53 以后两个不同 linkId 会撞成同一个），
     * 所以整数类型直接取 Long，浮点一律拒绝。
     */
    private fun linkIdentity(value: Any?): Long? = when (value) {
        is Long -> if (value > 0) value else null
        is Int -> if (value > 0) value.toLong() else null
        is Short -> if (value > 0) value.toLong() else null
        // JSON 解析可能给出 Double：只有**整数且在 2^53 内**才是精确的，超出就拒绝
        is Double -> {
            val exactLimit = 9_007_199_254_740_992.0
            if (value.isFinite() && value % 1.0 == 0.0 && value > 0 && value <= exactLimit) {
                value.toLong()
            } else {
                null
            }
        }
        else -> null
    }

    /** 坐标：必须有限且在范围内，不做"差不多就行"的截断 */
    private fun coord(value: Any?, lat: Boolean): Double? {
        val d = (value as? Number)?.toDouble() ?: return null
        if (!d.isFinite()) return null
        return if (lat) d.takeIf { it in -90.0..90.0 } else d.takeIf { it in -180.0..180.0 }
    }

    private fun longOrNull(value: Any?): Long? = (value as? Number)?.toLong()

    /** 数值型观测（偏移/高度等）：非有限值拒绝，避免 NaN 污染 JSON */
    private fun double(value: Any?): Double? = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }
}
