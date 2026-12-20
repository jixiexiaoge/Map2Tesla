package com.jixiexiaoge.drivingassist.tencentcar.aidl

import org.json.JSONObject

/**
 * `49 T_GUIDE` 的内容指纹（2026-11-28，体检报告 P0-2）。
 *
 * ## 为什么需要
 *
 * `49` 读的是腾讯**内存缓存**（反编译 `NaviSdkApiImpl.a1()` → `b5.g0().l0()`），
 * 而不是"本次请求重新算一遍"。停导/重算窗口里腾讯若没清空该字段，
 * 每 5 秒轮询都会拿到同一份**旧引导**；旧实现只要非空就刷新
 * `guideAtMs/guideMonoMs`，等于给旧数据打上新鲜时间戳 ——
 * 它因此能绕过 `guideBoundaryMonoMs` 的路线边界检查，甚至反过来触发
 * `guideConflict` 把 `code4` 推来的真引导撤掉。
 *
 * ## 为什么用"关键字段"而不是整串哈希
 *
 * `remainSeconds`/`totalRemainDistance` 这类字段每秒都在变，整串哈希永远不相等，
 * 等于什么都没判。这里只取**指向同一路口、同一段路**的稳定字段：
 * 转向类型、到路口的距离、当前路名、下一条路名。
 *
 * 解析失败返回 null —— 调用方必须按"无法比较"处理（保守刷新），
 * 不能把 null 当成"内容未变"而停止刷新。
 */
internal object GuideFingerprint {

    /** 参与比较的字段，顺序固定。 */
    private val KEYS = arrayOf(
        "nextIntersectionType",
        "nextIntersectionRemainDistance",
        "roadName",
        "nextIntersectionRoadName",
    )

    /**
     * @return 稳定字段拼出的指纹；JSON 解析失败或字段全缺时返回 null
     */
    fun of(rawGuideJson: String?): String? {
        val text = rawGuideJson?.trim().orEmpty()
        if (text.isEmpty()) return null
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
        val parts = KEYS.mapNotNull { key ->
            val value = json.opt(key) ?: return@mapNotNull null
            if (value == JSONObject.NULL) return@mapNotNull null
            "$key=$value"
        }
        // 一个字段都取不到：说明这份 JSON 不是 GuideInfoModel，交给调用方走"保守刷新"
        return parts.takeIf { it.isNotEmpty() }?.joinToString("|")
    }
}
