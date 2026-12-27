package com.jixiexiaoge.drivingassist.tencentcar

/**
 * 车道四串的**自洽性检查 + 双源自校准**（2026-11-27）。
 *
 * 两件事放在一起，因为它们的输入是同一帧的四个串、输出都是"计数器增量"：
 *
 * 1. **推荐位 × 禁行位冲突**：`recommend='1'` 却落在 `flag='0'`（禁行）上。
 *    理论上不该出现（20:39 日志 0 次），一旦 >0 说明我们对 recommend 的位序
 *    或 flag 的字符理解有误 —— 这是最早、最省事的纠错信号。
 * 2. **与 code24 `drawableName` 逐车道对齐**：drawable 名是腾讯自家机器编码
 *    （`lane_{arrow}_{flag}_{prop}`），语义自解释，是唯一"不用人工猜"的标定源。
 *    `flag='d'` 这类剩余字符只能靠它核准。
 *
 * 纯函数、不依赖 Android：两个判据都是"错一位就全错"的逻辑，必须有确定性单测。
 */
internal object LaneSymbolCrossCheck {

    /**
     * 统计 `recommend='1'` 与 `flag='0'` 同位的次数。
     *
     * 长度按两者较短计：调用方通常已保证等长，这里再兜一次，避免下标越界
     * （越界会直接崩在回调线程上，比少统计几帧更糟）。
     */
    fun recommendFlagConflicts(recommend: String, flag: String): Int {
        val n = minOf(recommend.length, flag.length)
        var conflicts = 0
        for (i in 0 until n) {
            if (recommend[i] == RECOMMEND_ON && flag[i] == FLAG_BLOCKED) conflicts++
        }
        return conflicts
    }

    /** 一次对齐的增量结果（按车道计，字段失配按次计）。 */
    data class Result(
        val checks: Int,
        val mismatchedLanes: Int,
        val arrowMiss: Int,
        val flagMiss: Int,
        val propertyMiss: Int,
    ) {
        val hasData: Boolean get() = checks > 0
    }

    /**
     * 把 code8 四串与 code24 解析出的逐车道路对比对。
     *
     * 口径：
     * - 只比**两边都有**的车道（图标数组比四串短是正常现象，缺的那条不算不一致）；
     * - `arrow` **忽略大小写**：code8 用 `'B'`，资源名侧被 lowercase 成 `'b'`，
     *   不统一的话每次都会报假不一致；
     * - `'!'` 与资源名 `text` 的归一化在 [TencentLaneIconParser] 里已经做完，这里不再管。
     */
    fun align(
        arrow: String,
        flag: String,
        property: String,
        lanes: List<TencentLaneItem>,
    ): Result {
        var checks = 0
        var mismatched = 0
        var arrowMiss = 0
        var flagMiss = 0
        var propertyMiss = 0
        for (item in lanes) {
            val i = item.index - 1
            if (i < 0 || i >= arrow.length || i >= flag.length || i >= property.length) continue
            checks++
            var differs = false
            if (!arrow[i].equals(item.arrowRaw, ignoreCase = true)) {
                arrowMiss++; differs = true
            }
            if (flag[i] != item.flagRaw) {
                flagMiss++; differs = true
            }
            if (property[i] != item.propertyRaw) {
                propertyMiss++; differs = true
            }
            if (differs) mismatched++
        }
        return Result(checks, mismatched, arrowMiss, flagMiss, propertyMiss)
    }

    /** `recommend` 位串用的"是推荐"字符 */
    private const val RECOMMEND_ON = '1'

    /** `flag` 位串用的"禁行"字符 */
    private const val FLAG_BLOCKED = '0'
}
