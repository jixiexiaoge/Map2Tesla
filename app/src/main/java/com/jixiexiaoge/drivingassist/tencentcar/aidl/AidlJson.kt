package com.jixiexiaoge.drivingassist.tencentcar.aidl

/**
 * 极简 JSON 读写（纯 Kotlin，**不依赖 org.json**）。
 *
 * 为什么手写：单元测试跑在 JVM 上，`android.jar` 里的 `org.json` 是空实现，
 * 一调用就抛 `Stub!`。使用手写转义是为了让解析逻辑
 * 必须能被单测锁住，否则「字段读错一位」这类问题只能靠真机肉眼发现。
 *
 * 能力边界（够用就好，不追求完整规范）：
 * - 对象 / 数组 / 字符串（含 `\uXXXX`）/ 数字 / true / false / null；
 * - 数字统一解析成 `Double`（调用方自己 `toInt()`），避免 Int/Long/Double 三态判断；
 * - 解析失败一律返回 null，绝不抛异常 —— 腾讯的 JSON 来自服务端，宁可显示「—」。
 */
internal object AidlJson {

    fun parse(text: String?): Any? {
        if (text.isNullOrBlank()) return null
        val parser = Parser(text)
        return try {
            val value = parser.readValue()
            // 必须消费到文本末尾：`{"a":1}garbage` 这种尾随垃圾以前会被静默接受，
            // 结果就是一个"看起来解析成功"的错误对象。
            parser.requireEnd()
            value
        } catch (error: Throwable) {
            null
        }
    }

    /** 把解析结果重新写回 JSON 文本。 */
    fun write(value: Any?): String = buildString { appendValue(value) }

    fun write(obj: Map<String, Any?>): String = write(obj as Any?)

    fun quote(text: String): String = buildString(text.length + 8) { appendQuoted(text) }

    private fun StringBuilder.appendValue(value: Any?) {
        when (value) {
            null -> append("null")
            is String -> appendQuoted(value)
            is Boolean -> append(if (value) "true" else "false")
            is Map<*, *> -> {
                append('{')
                var first = true
                for ((key, item) in value) {
                    if (!first) append(',')
                    first = false
                    appendQuoted(key?.toString().orEmpty())
                    append(':')
                    appendValue(item)
                }
                append('}')
            }
            is Iterable<*> -> {
                append('[')
                var first = true
                for (item in value) {
                    if (!first) append(',')
                    first = false
                    appendValue(item)
                }
                append(']')
            }
            is Double -> append(numberText(value))
            is Float -> append(numberText(value.toDouble()))
            is Number -> append(value.toString())
            else -> appendQuoted(value.toString())
        }
    }

    /** Double 不许出现 `1.0E10` 这种科学计数（前端还要当普通数字用）。 */
    private fun numberText(value: Double): String {
        if (!value.isFinite()) return "null"
        if (value == value.toLong().toDouble()) return value.toLong().toString()
        return value.toString()
    }

    private fun StringBuilder.appendQuoted(text: String) {
        append('"')
        for (ch in text) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (ch < ' ') append("\\u").append(ch.code.toString(16).padStart(4, '0')) else append(ch)
            }
        }
        append('"')
    }

    private class Parser(private val text: String) {
        private var index = 0

        fun requireEnd() {
            skipWhitespace()
            if (index != text.length) throw IllegalStateException("trailing garbage at $index")
        }

        fun skipWhitespace() {
            while (index < text.length && text[index].isWhitespace()) index++
        }

        fun readValue(): Any? {
            skipWhitespace()
            if (index >= text.length) throw IllegalStateException("unexpected end")
            return when (text[index]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> readNumber()
            }
        }

        private fun readObject(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            index++ // {
            skipWhitespace()
            if (index < text.length && text[index] == '}') { index++; return map }
            while (true) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                if (text.getOrNull(index) != ':') throw IllegalStateException("expected :")
                index++
                map[key] = readValue()
                skipWhitespace()
                when (text.getOrNull(index)) {
                    ',' -> index++
                    '}' -> { index++; return map }
                    else -> throw IllegalStateException("expected , or }")
                }
            }
        }

        private fun readArray(): List<Any?> {
            val list = ArrayList<Any?>()
            index++ // [
            skipWhitespace()
            if (index < text.length && text[index] == ']') { index++; return list }
            while (true) {
                list.add(readValue())
                skipWhitespace()
                when (text.getOrNull(index)) {
                    ',' -> index++
                    ']' -> { index++; return list }
                    else -> throw IllegalStateException("expected , or ]")
                }
            }
        }

        private fun readString(): String {
            if (text.getOrNull(index) != '"') throw IllegalStateException("expected string")
            index++
            val out = StringBuilder()
            while (true) {
                val ch = text.getOrNull(index) ?: throw IllegalStateException("unterminated string")
                index++
                when (ch) {
                    '"' -> return out.toString()
                    '\\' -> {
                        val esc = text.getOrNull(index) ?: throw IllegalStateException("bad escape")
                        index++
                        when (esc) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                val hex = text.substring(index, index + 4)
                                index += 4
                                out.append(hex.toInt(16).toChar())
                            }
                            else -> throw IllegalStateException("bad escape $esc")
                        }
                    }
                    else -> out.append(ch)
                }
            }
        }

        private fun readLiteral(literal: String, value: Any?): Any? {
            if (!text.startsWith(literal, index)) throw IllegalStateException("expected $literal")
            index += literal.length
            return value
        }

        private fun readNumber(): Double {
            val start = index
            while (index < text.length && (text[index] == '-' || text[index] == '+' ||
                    text[index] == '.' || text[index] == 'e' || text[index] == 'E' ||
                    text[index].isDigit())
            ) {
                index++
            }
            if (start == index) throw IllegalStateException("expected value at $start")
            val value = text.substring(start, index).toDouble()
            /*
             * 2026-11-25 修 bug：`"1e999".toDouble()` **不抛异常**，返回 Infinity。
             * 一旦漏进来，`linkTrailJson()` 会输出 `Infinity` → 整个快照不是合法 JSON，
             * 8088 前端 `JSON.parse` 失败、整页不可用。
             *
             * 这里直接拒绝（调用方多用 runCatching，等于丢这一帧）。
             * 想"丢点不丢帧"的话在消费点再判 `isFinite()`，不要两头都做。
             */
            if (!value.isFinite()) throw IllegalStateException("non-finite number at $start")
            return value
        }
    }
}
