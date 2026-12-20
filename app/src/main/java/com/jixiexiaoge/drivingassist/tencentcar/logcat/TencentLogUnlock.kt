package com.jixiexiaoge.drivingassist.tencentcar.logcat

import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * 腾讯车机日志开关（**只用于诊断采集**，不碰导航业务）—— 2026-11-26。
 *
 * 只做两件腾讯自己调试用的动作：
 * 1. `ACTION_OPEN_VERBOSE_LOG_LEVEL` → 全模块 VERBOSE（腾讯 `DebugBroadcastReceiver`）；
 * 2. `WECARNAVI_LOGCAT_CONTROLL_BROADCAST_RECV` → 细分 logcat 开关。
 *
 * 为什么需要它：`HdNaviDataManager: Switch:` 走 `TLog.d`，默认 `logLevel=ERROR` 时
 * 被 `if (logLevel > sLevelDebug) return` 挡在**源头**，采集端怎么等都不会有行。
 *
 * ## 2026-11-28：接收方其实挂得比想象的稳
 *
 * 反编译（`b5.java:1553`）显示 `LogcatHelperBroadcastReceiver` 注册在 **SDK 管理器生命周期**上，
 * 只要 `NaviSdkService` 进程活着就能收，不要求腾讯 UI 在前台；只有
 * `DebugBroadcastReceiver`（`n.java:64`）才挂在 Activity 上。下面这段旧注释因此更正。
 *
 * 另外 `name=all-log, level=0` 会连带打开 TTS（`SpeechClientMgr`）等子系统日志，
 * 这也解释了为什么开关一开日志量会明显上涨 —— 只在抓样本时开。
 *
 * ## 自动补发（默认不生效）
 *
 * 腾讯进程重启后日志级别会被重置，手动点过开关的人每次都要再点一遍。
 * 所以**只有用户手动点过一次**（本机记住）之后，才在**每进程首次绑定 AIDL 成功后**
 * 自动补发一次；没点过就什么都不做，避免擅自抬高车机日志量与 CPU。
 *
 * ## 已知限制
 * 第三方 App 发的广播能否送达取决于它的 exported / ROM 拦截策略。
 * 所以每次调用都返回"发没发出去"，而不是"是否生效"。**生效与否只看 logcat 有没有行**。
 */
internal object TencentLogUnlock {

    private const val TAG = "TencentLogUnlock"

    /** 腾讯车机导航包名（wecarnavi 9.11.0.159 实测）。换版本/换包要改这里。 */
    const val PKG = "com.tencent.wecarnavi"

    /** 主开关：全模块 VERBOSE。 */
    const val ACTION_VERBOSE = "ACTION_OPEN_VERBOSE_LOG_LEVEL"

    /** 补助：细分 logcat 开关（主开关没生效时再发）。 */
    const val ACTION_LOGCAT_SWITCH = "WECARNAVI_LOGCAT_CONTROLL_BROADCAST_RECV"

    private const val PREFS = "tencent_log_unlock"
    private const val KEY_OPTED_IN = "opted_in"

    /** 每个进程只自动补发一次：AIDL 掉线重连很频繁，不该每次都往车机发广播。 */
    private val autoFired = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * 发送两个开关，返回每一步的结果。
     *
     * 返回 `true` 只代表"广播已交给系统"，**不代表腾讯收到了**。
     * 手动调用会记住"用户接受过这个开销"，供 [reapplyIfOptedIn] 在下次启动时补发。
     */
    fun openVerbose(context: Context): Map<String, Boolean> {
        rememberOptIn(context)
        return sendAll(context)
    }

    /**
     * 本进程首次绑定 AIDL 成功后调用：用户手动开过才补发，且每进程一次。
     *
     * 返回 null = 没做（没 opt-in 或本进程已发过）。
     */
    fun reapplyIfOptedIn(context: Context): Map<String, Boolean>? {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_OPTED_IN, false)) return null
        if (!autoFired.compareAndSet(false, true)) return null
        val result = sendAll(context)
        Log.i(TAG, "已按上次的选择自动补发日志开关：$result")
        return result
    }

    private fun rememberOptIn(context: Context) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_OPTED_IN, true).apply()
        }
    }

    private fun sendAll(context: Context): Map<String, Boolean> = linkedMapOf(
        "verbose" to send(context, ACTION_VERBOSE, emptyMap()),
        /*
         * 模块名必须是 `all-log`，不能是 `pangu`（2026-11-27 修正）。
         *
         * `pangu` 走 `d0.a().b(...)`，只镜像 **Pangu C++ 引擎** 这一路日志；
         * 而 `HdNaviDataManager` 是 Java 层 navibiz 的 `TLog`，不属于 pangu 模块——
         * 开 pangu 对它等于没开。`all-log` 走 `d0.a().h(...)`，覆盖全部模块，
         * 是这里唯一能保证覆盖到目标 tag 的取值。
         *
         * 代价是全模块日志量上升，所以只在"抓一次样本"时点，不要常开。
         */
        "logcatAll" to send(
            context,
            ACTION_LOGCAT_SWITCH,
            mapOf("name" to "all-log", "logcat_switcher" to 1, "level" to 0),
        ),
    )

    private fun send(context: Context, action: String, extras: Map<String, Any>): Boolean = try {
        // setPackage 是必须的：Android 14 起隐式广播受限，显式指定包名才可能送达
        val intent = Intent(action).setPackage(PKG)
        extras.forEach { (key, value) ->
            when (value) {
                is Int -> intent.putExtra(key, value)
                else -> intent.putExtra(key, value.toString())
            }
        }
        context.sendBroadcast(intent)
        Log.i(TAG, "已发送 $action → $PKG")
        true
    } catch (error: Throwable) {
        Log.w(TAG, "发送 $action 失败", error)
        false
    }
}
