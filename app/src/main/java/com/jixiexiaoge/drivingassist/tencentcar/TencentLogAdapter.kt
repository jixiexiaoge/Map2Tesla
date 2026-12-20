package com.jixiexiaoge.drivingassist.tencentcar

/**
 * 日志侧的**纯解析适配层**：只做严格解析与单位/类型归一。
 *
 * 为什么不放在映射页的 Resolver 里：
 * - Resolver 是诊断展示，不该承担"业务怎么读日志"的语义；
 * - 解析规则要能被业务融合（Bridge）和诊断（映射页）**共用同一套**，
 *   否则两边各写一份，迟早对不上。
 *
 * 硬边界：
 * - 不写 tracker、不决定来源优先级、不触发任何 IO；
 * - 解析失败就是 `null`，绝不 `?: 0.0` 兜底（坏值不能变成"合法的 0 米"）；
 * - 不做跨行关联（`parse(line)` 是无状态纯函数，跨行要改存储设计）。
 */
internal data class LogFactInput(
    val fields: Map<String, String>,
    val ageMs: Long,
    val captureSession: Long = 0,
    val seq: Long = 0,
    val complete: Boolean = true,
)

/** 一条类型化事实：值 + 来源位置 + 年龄 + 会话身份 + 完整性。 */
internal data class TypedFact<T>(
    val value: T,
    /** 来源位置，例如 `log:guideInfo.remainDistanceM` */
    val source: String,
    val ageMs: Long,
    val captureSession: Long,
    val seq: Long,
    val complete: Boolean,
    val note: String = "",
)

/** 电子眼候选：**不是** SDI，只有原始目标线索。 */
internal data class CameraLogFact(
    /** 腾讯的电子眼对象 key（如 `camera_0`）；这是唯一可用的目标身份线索 */
    val key: String?,
    val type: Int?,
    val distanceM: Double?,
    val snapText: String,
    /** `cameras_size`：本帧一共几个摄像头 */
    val setSize: Int?,
)

/**
 * 一批日志事实。
 *
 * 每个字段**独立**携带年龄与完整性：`guideInfo` 完整不代表 `panguPos` 也完整，
 * 用一个全局标志位会让截断数据混进仲裁。
 */
internal data class TencentLogFacts(
    val turnRaw: TypedFact<Int>? = null,
    val turnDistanceM: TypedFact<Int>? = null,
    val nextRoadName: TypedFact<String>? = null,
    val currentRoadName: TypedFact<String>? = null,
    val roadLimitKph: TypedFact<Int>? = null,
    val remainDistanceM: TypedFact<Int>? = null,
    val remainTimeSec: TypedFact<Int>? = null,
    val latitude: TypedFact<Double>? = null,
    val longitude: TypedFact<Double>? = null,
    val headingDeg: TypedFact<Double>? = null,
    /** 日志里的速度**单位未核准**，只做观察，不进 7714 */
    val speedRaw: TypedFact<Double>? = null,
    val camera: TypedFact<CameraLogFact>? = null,
    val cameraEnlargeDistanceM: TypedFact<Int>? = null,
) {
    val anyValue: Boolean
        get() = turnRaw != null || turnDistanceM != null || roadLimitKph != null ||
            remainDistanceM != null || remainTimeSec != null || latitude != null
}

internal object TencentLogAdapter {

    /**
     * `guideInfo` / `remainInfo` / `diagnosis` / `panguPos` / `camera` → 类型化事实。
     *
     * 注意 `diagnosis` 的引导/行程字段是**独立候选**，不自动覆盖 `guideInfo`：
     * 两者是不同日志点的采样，混用会拼出不存在的一帧。
     */
    fun fromLog(log: Map<String, LogFactInput>): TencentLogFacts {
        val guide = log["guideInfo"]
        val remain = log["remainInfo"]
        val diagnosis = log["diagnosis"]
        val pos = log["panguPos"]
        val camera = log["camera"]
        val enlarge = log["cameraEnlarge"]

        return TencentLogFacts(
            turnRaw = guide?.int("nextIntersectionType", "log:guideInfo.nextIntersectionType"),
            turnDistanceM = guide?.int("remainDistanceM", "log:guideInfo.remainDistanceM"),
            nextRoadName = guide?.text("nextRoadName", "log:guideInfo.nextRoadName"),
            // 当前道路名只在 diagnosis 里（guideInfo 的是"进入道路"）
            currentRoadName = diagnosis?.text("roadName", "log:diagnosis.roadName"),
            roadLimitKph = guide?.int("limitSpeedKmph", "log:guideInfo.limitSpeedKmph")
                ?.takeIf { it.value in 1..249 },
            remainDistanceM = remain?.int("totalRemainDistanceM", "log:remainInfo.totalRemainDistanceM"),
            remainTimeSec = remain?.int("remainSeconds", "log:remainInfo.remainSeconds"),
            latitude = pos?.double("lat", "log:panguPos.lat")?.takeIf { it.value in -90.0..90.0 },
            longitude = pos?.double("lng", "log:panguPos.lng")?.takeIf { it.value in -180.0..180.0 },
            headingDeg = pos?.double("head", "log:panguPos.head")
                ?.takeIf { it.value.isFinite() }
                ?.let { it.copy(value = ((it.value % 360.0) + 360.0) % 360.0) },
            // 日志速度单位没核准：原值透出，note 里写死"未经核准"
            speedRaw = pos?.double("speed", "log:panguPos.speed")
                ?.copy(note = "日志速度单位未核准（km/h vs m/s），仅观察"),
            camera = camera?.let { entry ->
                TypedFact(
                    value = CameraLogFact(
                        key = entry.fields["key"]?.takeIf { it.isNotBlank() },
                        type = entry.strictInt("type"),
                        distanceM = entry.strictDouble("disM")?.takeIf { it >= 0 },
                        snapText = entry.fields["snapText"] ?: "无",
                        setSize = entry.strictInt("camerasSize"),
                    ),
                    source = "log:camera",
                    ageMs = entry.ageMs,
                    captureSession = entry.captureSession,
                    seq = entry.seq,
                    complete = entry.complete,
                    note = "只有距离/类型，没有与 AIDL 电子眼对象绑定的 id",
                )
            },
            cameraEnlargeDistanceM = enlarge?.int("distanceM", "log:cameraEnlarge.distanceM"),
        )
    }

    // ---- 严格取值 ----

    /**
     * 严格整数：`"2"` → 2；`"2.9"` / `"2m"` / 空 → null。
     *
     * 以前用 `toInt()` / `toDouble().toInt()`：`2.9` 会变成 `2`，
     * 于是"某个未知动作"被翻译成"左转"、"限速 2.9" 变成"2 km/h"。
     */
    private fun LogFactInput.strictInt(key: String): Int? {
        val raw = fields[key]?.trim() ?: return null
        if (raw.isEmpty()) return null
        if (raw.any { it == '.' || it == 'e' || it == 'E' }) return null
        return raw.toIntOrNull()
    }

    private fun LogFactInput.strictDouble(key: String): Double? =
        fields[key]?.trim()?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()?.takeIf { it.isFinite() }

    private fun LogFactInput.int(key: String, source: String): TypedFact<Int>? =
        strictInt(key)?.let {
            TypedFact(it, source, ageMs, captureSession, seq, complete)
        }

    private fun LogFactInput.double(key: String, source: String): TypedFact<Double>? =
        strictDouble(key)?.let {
            TypedFact(it, source, ageMs, captureSession, seq, complete)
        }

    private fun LogFactInput.text(key: String, source: String): TypedFact<String>? =
        fields[key]?.trim()?.takeIf { it.isNotEmpty() }?.let {
            TypedFact(it, source, ageMs, captureSession, seq, complete)
        }
}
