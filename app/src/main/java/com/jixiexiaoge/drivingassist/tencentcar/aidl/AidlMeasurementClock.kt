package com.jixiexiaoge.drivingassist.tencentcar.aidl

/** 重复读取不续期，异常时间撤销测量资格，直到源时间重新前进。 */
internal class AidlMeasurementClock {
    enum class Outcome { ADVANCED, REPEATED, MISSING, BACKWARDS }

    private var lastSourceTimeMs = 0L
    var measuredMonoMs = 0L
        private set

    fun observe(sourceTimeMs: Long, receivedMonoMs: Long): Outcome = when {
        sourceTimeMs <= 0 -> {
            measuredMonoMs = 0
            Outcome.MISSING
        }
        sourceTimeMs > lastSourceTimeMs -> {
            lastSourceTimeMs = sourceTimeMs
            measuredMonoMs = receivedMonoMs
            Outcome.ADVANCED
        }
        sourceTimeMs == lastSourceTimeMs -> Outcome.REPEATED
        else -> {
            measuredMonoMs = 0
            Outcome.BACKWARDS
        }
    }

    fun reset() {
        lastSourceTimeMs = 0
        measuredMonoMs = 0
    }
}
