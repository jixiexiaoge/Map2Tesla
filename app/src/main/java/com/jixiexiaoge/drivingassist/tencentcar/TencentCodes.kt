package com.jixiexiaoge.drivingassist.tencentcar

/**
 * 腾讯码表的**单一来源**（2026-11-27）。
 *
 * 这里只收"能说清来源"的码。每条都标了出处，排查时不用跨五个文件翻：
 *
 * | 来源标记 | 含义 |
 * |---|---|
 * | `用户确认` | 实车对照 / 用户口述，语义可信，可直接展示 |
 * | `反编译` | 从 APK 常量或代码路径读出结构，语义可信但需样本佐证 |
 * | `实测` | 大量日志统计得到，属"观测事实"，不代表上游语义 |
 *
 * **未收录的码一律显示原文**，不做推断 —— 猜错一个方向比缺一个方向危险得多。
 */
internal object TencentCodes {

    /**
     * `arrow` 位串里的字符 → 车道方向语义。
     *
     * 只收录已确认的：
     * - `6` = **左转 + 右转**（用户确认 2026-11-27，位串实测出现于 `104` / `1003` 等）
     *
     * **刻意不收 0/1/2/3/4/5/b**：它们在 logcat 通道（`LanePreviewBuilder.directionOf`）
     * 已有实车确认的语义，但 AIDL 位串与 logcat 的 arrow **是否同一码空间尚未核准**。
     * 在两个通道对齐之前，这里保持"只加分歧为零的项"，避免一处改动影响另一处。
     */
    val ARROW_MEANINGS: Map<Char, String> = mapOf(
        // 2026-11-28：按 resources/res/drawable/map_route_guide_ic_lane_*.xml 的矢量几何补齐。
        // 与 `LanePreviewData.directionOf` 是同一份事实来源，改一处必须同步另一处。
        '0' to "直行",
        '1' to "左转",
        '2' to "直行+左转",
        '3' to "右转",
        '4' to "直行+右转",
        '5' to "掉头",
        '6' to "左转+右转",     // 用户确认 2026-11-27
        '7' to "直行+左转+右转",
        '8' to "右转+掉头",
        '9' to "直行+左掉头",
        'a' to "直行+右掉头",
        'b' to "左转+左掉头",
        'c' to "右转+右掉头",
        'e' to "右转+左掉头",
        'f' to "直行+左转+左掉头",
        '!' to "可变车道",  // 反编译 2026-11-26（资源名写作 text）
        'q' to "空车道",    // 反编译 2026-11-26（q_1_f / q_0_f / q_z_f）
        'Q' to "空车道",    // 同上，code8 侧用大写
    )

    /** 一个车道的解码结果：[index] 是 1-based 序号，[meaning] 为 null 表示未标定。 */
    internal data class ArrowLane(val index: Int, val raw: Char, val meaning: String?)

    /**
     * 把 arrow 位串解成逐车道语义。
     *
     * 未标定的字符**原样返回**（`meaning = null`），由展示层决定写"第 N 条：<字符>"，
     * 不在这里编一个"待核方向"之类的词 —— 那会让人误以为已经知道了。
     */
    fun decodeArrow(bitstring: String): List<ArrowLane> =
        bitstring.mapIndexed { i, ch ->
            ArrowLane(index = i + 1, raw = ch, meaning = ARROW_MEANINGS[ch])
        }

    /** 只给"已标定"的那些车道，用于结论条这类要直接说人话的地方。 */
    fun knownArrowLanes(bitstring: String): List<ArrowLane> =
        decodeArrow(bitstring).filter { it.meaning != null }

    /**
     * `recommend` 位串 → 被推荐车道的 1-based 序号列表。
     *
     * 只认 `'1'`，其它字符（含 `0`、`2`、空）一律不算 —— 上游只定义了 1/0 两态。
     */
    fun recommendedIndexes(bitstring: String): List<Int> =
        bitstring.mapIndexedNotNull { i, ch -> if (ch == '1') i + 1 else null }
}
