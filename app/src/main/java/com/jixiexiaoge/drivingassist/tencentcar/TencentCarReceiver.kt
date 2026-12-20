package com.jixiexiaoge.drivingassist.tencentcar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.jixiexiaoge.drivingassist.data.DashboardStore
import com.navipilot.amap2tesla.projection.RunMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

internal class TencentCarReceiver(
    private val context: Context,
    private val scope: CoroutineScope,
    /**
     * `2000 / TYPE=6|22` 回吐目的地时回调（已换算 WGS-84）。
     *
     * 为什么放在接收器而不是诊断类：诊断只回答「链路通不通」，而目的地是要**用**的
     * ——6 号格下发 7000 靠的就是 `CarrotManFields.goalPosX/Y/szGoalName`。
     */
    private val onDestination: (TencentDestination) -> Unit = {},
    /** 导航结束（退出 / 结束 / 到达 / 模拟结束）：目的地必须跟着撤销 */
    private val onNavigationEnded: () -> Unit = {},
) {
    private var registered: BroadcastReceiver? = null
    private var consumer: Job? = null

    fun start() {
        if (registered != null) return
        val queue = Channel<TencentCarObservation>(64, BufferOverflow.DROP_OLDEST)
        val senderPermission = resolveSenderPermission()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val now = System.nanoTime() / 1_000_000
                logNavigationEventKeys(intent)
                val packet = runCatching {
                    TencentCarBroadcast.classify(intent.action) { intent.extras?.get(it) }
                }.getOrElse {
                    TencentCarPacket(null, TencentCarOutcome.INVALID, "parse_exception", null)
                }
                val sender = if (Build.VERSION.SDK_INT >= 34) sentFromPackage else null
                if (sender != null && sender != RunMode.TENCENT.packageName) {
                    return
                }
                queue.trySend(
                    TencentCarObservation(
                        packet = packet,
                        atMs = now,
                        wallMs = System.currentTimeMillis(),
                        sender = sender,
                        signatureFiltered = senderPermission != null,
                    ),
                )
            }
        }
        val filter = IntentFilter(TencentCarBroadcast.ACTION).apply {
            addAction(TencentCarBroadcast.LEGACY_ACTION)
        }
        ContextCompat.registerReceiver(
            context, receiver, filter, senderPermission, null, ContextCompat.RECEIVER_EXPORTED,
        )
        registered = receiver
        consumer = scope.launch {
            var diagnostics = TencentCarDiagnostics()
            for (event in queue) {
                diagnostics = diagnostics.withObservation(event)
                DashboardStore.publishTencent(diagnostics)
                dispatchDestination(event)
                /*
                 * 备用引导：2002 的 ACCEPTED 帧交给业务桥。它只在 AIDL 引导过期时
                 * 才被采用，且用自己的时间戳（不续期、不跨源拼接）。
                 * 这里仍然只做"转交"，不写任何业务字段。
                 */
                if (event.packet.type == 2002 &&
                    event.packet.outcome == TencentCarOutcome.ACCEPTED
                ) {
                    // 用**收到广播那一刻**的时间（不是队列消费时刻），否则排队会把旧值变新鲜
                    event.frame?.observations?.let {
                        TencentNaviBridge.offerBroadcastGuide(it, event.wallMs, event.atMs)
                    }
                }
                /*
                 * 备用车道：2001 交给桥当**第四级回退**（2026-11-27，B1）。
                 *
                 * 只处理两种结论：
                 * - ACCEPTED（show=true、三串完整）→ 存成广播车道组；
                 * - RETRACTED（show=false）→ 立刻撤掉，比 TTL 更权威。
                 * INCOMPLETE/INVALID 一律不动旧值：坏包不该把好图打掉。
                 *
                 * 与 2002 一样是"转交"：不写 laneGroup / 7714，只喂展示。
                 */
                if (event.packet.type == 2001) {
                    val observations = event.frame?.observations
                    when (event.packet.outcome) {
                        TencentCarOutcome.ACCEPTED -> observations?.let {
                            TencentNaviBridge.offerBroadcastLane(it, event.wallMs, event.atMs)
                        }
                        TencentCarOutcome.RETRACTED -> TencentNaviBridge.retractBroadcastLane()
                        else -> Unit
                    }
                }
                /*
                 * 2004 区间测速 / 2005 高速出口（2026-11-28）。
                 *
                 * 只做**互补观测**：AIDL 那两个 model 只在导航态下发，实测
                 * `not in navi mode` 时整条链是断的；广播这两条是独立推送的。
                 * 桥里统一带 `bc_` 前缀发布，绝不会顶替 `speed_limit_zone` 的主字段。
                 * ACCEPTED/INCOMPLETE 都尝试转交（能读到几个字段就先记着），
                 * 唯独 RETRACTED 必须立即撤 —— 那是腾讯明确说"这段过去了"。
                 */
                if (event.packet.type == 2004) {
                    when (event.packet.outcome) {
                        TencentCarOutcome.ACCEPTED, TencentCarOutcome.INCOMPLETE ->
                            event.frame?.observations?.let {
                                TencentNaviBridge.offerBroadcastZone(it, event.wallMs, event.atMs)
                            }
                        TencentCarOutcome.RETRACTED -> TencentNaviBridge.retractBroadcastZone()
                        else -> Unit
                    }
                }
                if (event.packet.type == 2005) {
                    when (event.packet.outcome) {
                        TencentCarOutcome.ACCEPTED, TencentCarOutcome.INCOMPLETE ->
                            event.frame?.observations?.let {
                                TencentNaviBridge.offerBroadcastHighway(it, event.atMs)
                            }
                        TencentCarOutcome.RETRACTED -> TencentNaviBridge.retractBroadcastHighway()
                        else -> Unit
                    }
                }
                Log.d(
                    TAG,
                    "Observed type=${event.packet.type} outcome=${event.packet.outcome.wire} " +
                        "sender=${event.sender ?: "unknown"} fields=${event.frame?.observations?.size ?: 0}",
                )
            }
        }
        Log.i(TAG, "Registered Tencent car broadcast receiver (read-only, signatureFilter=${senderPermission != null})")
    }

    @Suppress("DEPRECATION")
    private fun resolveSenderPermission(): String? {
        val packageName = RunMode.TENCENT.packageName
        val pm = context.packageManager
        val permission = runCatching { pm.getPermissionInfo(SENDER_PERMISSION, 0) }.getOrNull()
        return SENDER_PERMISSION.takeIf {
            permission?.packageName == packageName &&
                permission.protectionLevel == PermissionInfo.PROTECTION_SIGNATURE &&
                pm.checkPermission(it, packageName) == PackageManager.PERMISSION_GRANTED
        }
    }

    /**
     * 2000 的**非周期**帧（子类型不是 12）只打字段名、不打值，用来核对协议。
     *
     * 背景：目的地只在「导航开始」那一帧回吐，而字段名一旦和实测不一致（腾讯的
     * 拼写/clazz 层经常改），解析就会静默失败。值涉及坐标与目的地，一律不落日志。
     */
    private fun logNavigationEventKeys(intent: Intent) {
        val type = intent.getIntExtra("KEY_TYPE", -1).takeIf { it >= 0 }
            ?: intent.getIntExtra("KEY_TPYE", -1)
        if (type != 2000) return
        val subtype = intent.getIntExtra("TYPE", -1)
        if (subtype == 12) return
        Log.i(TAG, "2000 subtype=$subtype keys=${intent.extras?.keySet()?.sorted()?.joinToString(",")}")
    }

    /**
     * 2000 的目的地回吐 / 撤销。
     *
     * 6/22（导航开始、模拟导航开始）带 `DestLAT/DestLNG/DestName` → 交给上层写进
     * `CarrotManFields`；2/7/23/26（退出 / 结束 / 模拟结束 / 到达）→ 明确撤销，
     * 不靠 TTL 等它自己过期（那样下一趟导航会带着上一趟的终点）。
     */
    private fun dispatchDestination(event: TencentCarObservation) {
        val frame = event.frame ?: return
        if (frame.type != 2000) return
        runCatching {
            frame.destination?.let { destination ->
                Log.i(
                    TAG,
                    "Destination: type=${frame.observations["TYPE"]} name=${destination.name.ifBlank { "-" }} " +
                        "gcj=(${destination.gcjLat},${destination.gcjLon}) " +
                        "wgs=(${destination.wgsLat},${destination.wgsLon})",
                )
                onDestination(destination)
            }
            val subtype = frame.observations["TYPE"]?.toIntOrNull()
            if (subtype in TencentDestinations.END_SUBTYPES) {
                Log.i(TAG, "Destination cleared: navigation ended (subtype=$subtype)")
                onNavigationEnded()
            }
        }.onFailure { Log.w(TAG, "Destination dispatch failed: ${it.message}") }
    }

    fun stop() {
        registered?.let { runCatching { context.unregisterReceiver(it) } }
        registered = null
        consumer?.cancel()
        consumer = null
        DashboardStore.clearTencent()
    }

    private companion object {
        const val TAG = "TencentCarReceiver"
        const val SENDER_PERMISSION = "com.tencent.wecarnavi.paop.permission.PROCESS_SUPERVISOR"
    }
}
