package com.jixiexiaoge.drivingassist.tencentcar.logcat

import android.content.Context
import android.util.Log

/**
 * 引擎 logcat 采集总入口（供 [EngineLogObservation] 读取实时观测）。
 */
object EngineLogProbe {
    private const val TAG = "EngineLogProbe"

    @Volatile private var capture: EngineLogcatCapture? = null

    /** 在 Application.onCreate / 投影启动时调用；幂等、可重复调用。 */
    fun ensureStarted(context: Context) {
        val app = context.applicationContext
        try {
            val cap = capture ?: synchronized(this) {
                capture ?: EngineLogcatCapture(app).also { capture = it }
            }
            if (cap.canRestart()) runCatching { cap.start() }
            Log.i(TAG, "引擎采集就绪：授权=${cap.probe().authorized}")
        } catch (t: Throwable) {
            Log.w(TAG, "引擎采集启动失败（不影响主功能）", t)
        }
    }

    internal fun instance(): EngineLogcatCapture? = capture

    fun stop() {
        runCatching { capture?.stop() }
        capture = null
    }
}
