package com.jixiexiaoge.drivingassist.tencentcar.aidl

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.util.Log

/**
 * 腾讯车机版 `NaviSdkService` 的裸 Binder 客户端。
 *
 * 与探针 `tcprobe8888/NaviAidlClient.java` 的区别：
 * - 不再拼 JSON 字符串，直接回填 [TencentAidlHub]；
 * - 增加**握手自检**（[AidlProtocol.T_STATE] 返回哨兵就标不兼容）；
 * - 增加**退避重连**（腾讯升级/被杀后自愈），且只在腾讯模式下重连。
 *
 * 线程：一个 daemon 线程，1 Hz。轮询本身很轻（真机实测往返 1~3 ms）。
 */
internal class TencentAidlClient(
    context: Context,
    private val hub: TencentAidlHub,
    private val nowMonoMs: () -> Long = { System.nanoTime() / NANOS_PER_MS },
    private val resultBinderFactory: (String, (AsyncResult) -> Unit) -> IBinder = { key, receiver ->
        AidlResultBinder(key, receiver)
    },
) {
    private val appContext = context.applicationContext

    @Volatile private var binder: IBinder? = null
    @Volatile private var running = false
    private var bound = false
    private var registered = false
    private var pollThread: Thread? = null
    private var backoffMs = BACKOFF_MIN_MS
    private var bindRequestedAtMs = 0L
    private var handshakeDone = false
    private var tick = 0L
    private var cachedGuide: String? = null

    /** 49 的内容指纹：用来判断"这次读到的是不是同一份旧引导"（P0-2）。 */
    private var guideFingerprint: String? = null
    /**
     * 选路事件触发的备选路线请求（只置位，由轮询线程发）。
     *
     * 实车日志：56 的 30 秒轮询错过了约 9 秒的选路窗口，而唯一成功的一次正落在窗口内。
     * 所以改用"事件触发 + 去抖"，不改成高频轮询。
     */
    @Volatile private var routeListPending = false
    private var routeListRequestedMonoMs = 0L
    private var routeListVersion = 0L
    private var routeListConsumed = 0L

    /**
     * 刷新需求的唯一入口与唯一锁。
     *
     * 规矩：**锁内只读版本，锁外发 binder，锁内再核对连接身份后消费**。
     * 不持锁 transact，也不跨 Client→Hub→Bridge 持锁。
     */
    private val refreshLock = Any()

    private fun demandNaviRefresh() = synchronized(refreshLock) { naviRefreshVersion += 1 }

    private fun demandRouteList() = synchronized(refreshLock) { routeListVersion += 1 }

    /** 取一次需求快照（未消费的最高版本）；null = 没有需求 */
    private fun pendingNaviVersion(): Long? = synchronized(refreshLock) {
        if (naviRefreshVersion > naviConsumedVersion) naviRefreshVersion else null
    }

    /** 只消费"本次确实发出、且连接未变"的那一次需求 */
    private fun consumeNaviVersion(version: Long, sent: Boolean, generation: Long) {
        if (!sent) return
        synchronized(refreshLock) {
            if (generation == connectionGeneration && version > naviConsumedVersion) {
                naviConsumedVersion = version
            }
        }
    }

    /**
     * 34 的**刷新需求版本**（替代布尔 pending）。
     *
     * 布尔的问题是：回调线程提出新需求 → 轮询线程清 false → 新需求被旧请求吞掉。
     * 版本号没有这个问题：只有请求**真的发出**才把 consumed 提到捕获的版本，
     * 期间产生的新需求（版本更高）不会被清掉。
     */
    private var naviRefreshVersion = 0L
    /** 每接口连续业务失败次数与退避截止 tick */
    private val codeFailStreak = HashMap<Int, Int>()
    private val codeBackoffUntil = HashMap<Int, Long>()
    @Volatile private var currentTick = 0L
    private var naviConsumedVersion = 0L

    /** 引导/定位**真正取到**的时刻；缓存复用不会推进它。 */
    private var guideAtMs = 0L
    private var locationAtMs = 0L
    private var guideMonoMs = 0L
    private var locationMonoMs = 0L
    private val measurementClock = AidlMeasurementClock()
    private var callback: AidlCallbackBinder? = null
    private var stateCallback: AidlStateBinder? = null

    private var lastStateForModel: Int? = null
    private var naviStateRequestedMonoMs = 0L

    /** 一个请求一个 Binder（接口不带请求标识，共用就分不清是谁的结果）。 */
    /** 每个异步请求发出时的路线纪元；结果回来时用它判定是不是旧路线的答案 */
    /**
     * 一次异步请求的**身份**。回调只认身份，不认 code。
     *
     * 带连接代次：服务重连但路线纪元没变时，旧连接的回调也必须被拒。
     */
    private class RequestSlot(
        val requestId: Long,
        val code: Int,
        val epoch: Long,
        val generation: Long,
        val issuedMonoMs: Long,
        val target: IBinder,
    )

    /** 单个异步请求的截止时间；超时释放占位，允许下一次有界重试 */
    private val requestTimeoutMs = 2_000L

    private var requestSeq = 0L
    /** 连接代次：每次（重）连接或断开都 +1 */
    @Volatile private var connectionGeneration = 0L
    private val slotLock = Any()
    private val slots = HashMap<Int, RequestSlot>()

    private var locationRegistered = false

    /** 路况推送监听（19/20）：注册成功后 42 轮询降频为兜底 */
    private var roadConditionRegistered = false
    /**
     * 路况推送回调。
     *
     * 2026-11-25 修 bug：原来是 `private val`，全生命周期**唯一实例**、不捕获代次，
     * 于是旧连接排队的 19/20 帧会被写进新连接并打上"当下"时间戳 —— UI 把过期路况当最新。
     * 现在与 `callback` / `stateCallback` 同构：按连接重建、携带代次、Hub 侧校验。
     */
    private var roadConditionCallback: AidlRoadConditionBinder? = null
    private var routeJson: String? = null

    // 显式声明类型：匿名对象内部要引用 connection 自身（断开时解绑），
    // 不写类型会触发 Kotlin 的递归类型推断错误。
    private val connection: ServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (!running || service == null) return
            backoffMs = BACKOFF_MIN_MS
            registered = false
            // 新连接 = 新身份空间：旧请求的占位与归属全部作废
            invalidateConnection("重新绑定")
            binder = service
            val generation = connectionGeneration
            callback = AidlCallbackBinder { code, arg, json, summary ->
                hub.onCallback(code, arg, json, summary, generation)
            }
            stateCallback = AidlStateBinder { json ->
                if (hub.putAsyncExtra("locationMatch", json, hub.currentRouteEpoch(), generation)) {
                    hub.recordPull(AidlProtocol.T_REGISTER_LOCATION, json)
                }
            }
            // 与上面两个回调同构：捕获本次连接的 generation，旧连接迟到帧在 Hub 侧被丢弃
            roadConditionCallback = AidlRoadConditionBinder { json ->
                if (json.isNotBlank()) hub.onRoadConditionPush(json, generation)
            }
            hub.onConnected()
            hub.log.recordLife("connected", """{"generation":$connectionGeneration}""")
            // 新连接：HD 缓存已在上次断开时清掉，这里立刻安排一次重采（不等状态变化）
            lastStateForModel = null
            demandNaviRefresh()
            Log.i(TAG, "已绑定 NaviSdkService")
            /*
             * 2026-11-28：腾讯进程重启会把自己的日志级别重置，用户手动开过的开关失效。
             * 这里在**首次绑定成功后补发一次**（每进程一次，未 opt-in 直接返回 null）。
             * 用 runCatching 兜住：这条链路失败绝不能影响 AIDL 采集本身。
             */
            runCatching {
                com.jixiexiaoge.drivingassist.tencentcar.logcat.TencentLogUnlock
                    .reapplyIfOptedIn(appContext)
            }.onFailure { Log.w(TAG, "补发腾讯日志开关失败", it) }
            // 注册失败不影响轮询，页面会显示「推送未启用」。
            registerListener()
            registerLocationListener()
            registerRoadConditionListener()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binder = null
            registered = false
            roadConditionRegistered = false
            // 必须把 bound 归零并解绑，否则 attemptBind() 会以为"已经绑过了"而永不重试。
            runCatching { appContext.unbindService(connection) }
            bound = false
            bindRequestedAtMs = 0L
            invalidateConnection("服务断开，正在重连")
            Log.w(TAG, "NaviSdkService 断开")
        }
    }

    fun start() {
        if (running) return
        running = true
        hub.start()
        hub.log.recordLife("session_start", """{"schemaVersion":1}""")
        // 选路事件只置位，实际请求留给轮询线程，避免 Binder 回调线程递归 transact
        hub.onRouteEvent = {
            // 选路 = 路线代次变化：清掉旧 HD 后要立刻重采一次（去抖在轮询线程里）
            demandRouteList()
            demandNaviRefresh()
        }
        attemptBind()
        pollThread = Thread({ pollLoop() }, "tencent-aidl-poll").also {
            it.isDaemon = true
            it.start()
        }
    }

    fun stop() {
        running = false
        hub.onRouteEvent = null
        unregisterListener()
        unregisterLocationListener()
        /*
         * 2026-11-25 修 bug：`unregisterRoadConditionListener()` 原来是全项目零调用的死代码。
         * 用户主动停 AIDL 时腾讯服务还活着，不注销就会一直往这边回调（资源泄漏 + 脏数据）。
         * 必须在 `binder = null` 之前调 —— 它要拿 binder 去 transact。
         */
        unregisterRoadConditionListener()
        roadConditionCallback = null
        invalidateConnection()
        binder = null
        if (bound) {
            runCatching { appContext.unbindService(connection) }
            bound = false
        }
        pollThread?.let { thread ->
            thread.interrupt()
            runCatching { thread.join(800) }
        }
        pollThread = null
        hub.stop()
    }

    private fun attemptBind() {
        if (!running || bound) return
        val intent = Intent(AidlProtocol.ACTION).setPackage(AidlProtocol.PACKAGE)
        bound = try {
            appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (error: Throwable) {
            Log.w(TAG, "bindService 异常", error)
            false
        }
        bindRequestedAtMs = System.currentTimeMillis()
        if (!bound) {
            hub.onFailure("无法绑定腾讯车机版（未安装或未启动？）")
            Log.w(TAG, "bindService=false")
        }
    }

    /**
     * `bindService` 返回 true 不等于 `onServiceConnected` 会来（腾讯进程被冻结、
     * 服务在崩溃循环里都会出现这种"绑上了但永远不回调"）。超过
     * [CONNECT_TIMEOUT_MS] 还没有 binder，就主动解绑重来一次，避免永久卡死。
     */
    private fun dropStaleBindIfNeeded() {
        if (!bound || binder != null) return
        if (bindRequestedAtMs == 0L) return
        if (System.currentTimeMillis() - bindRequestedAtMs < CONNECT_TIMEOUT_MS) return
        Log.w(TAG, "绑上但 ${CONNECT_TIMEOUT_MS}ms 未回调，解绑重试")
        runCatching { appContext.unbindService(connection) }
        bound = false
        bindRequestedAtMs = 0L
        hub.onFailure("绑定超时，正在重试")
    }

    private fun registerListener() {
        val target = binder ?: return
        val listener = callback ?: return
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(AidlProtocol.DESCRIPTOR)
            data.writeString(appContext.packageName)
            data.writeStrongBinder(listener)
            val ok = runCatching { target.transact(AidlProtocol.T_REGISTER_STATE, data, reply, 0) }
                .getOrDefault(false)
            registered = ok && binder === target
            Log.i(TAG, "注册状态回调 -> $ok")
        } catch (error: Throwable) {
            registered = false
            Log.w(TAG, "注册状态回调失败", error)
        } finally {
            runCatching { reply.recycle() }
            runCatching { data.recycle() }
        }
    }

    /**
     * 注册路况推送。
     *
     * 与 [registerLocationListener] 的唯一差别是 transaction 号与 descriptor；
     * **Parcel 写入相同：只有 writeStrongBinder，没有包名 String**。
     */
    private fun registerRoadConditionListener() {
        val target = binder ?: return
        val callback = roadConditionCallback ?: return
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(AidlProtocol.DESCRIPTOR)
            data.writeStrongBinder(callback)
            val ok = runCatching {
                target.transact(AidlProtocol.T_REGISTER_ROAD_CONDITION, data, reply, 0)
            }.getOrDefault(false)
            roadConditionRegistered = ok && binder === target
            Log.i(TAG, "注册路况监听 -> $ok")
        } catch (error: Throwable) {
            roadConditionRegistered = false
            Log.w(TAG, "注册路况监听失败", error)
        } finally {
            runCatching { reply.recycle() }
            runCatching { data.recycle() }
        }
    }

    private fun unregisterRoadConditionListener() {
        val target = binder ?: return
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(AidlProtocol.DESCRIPTOR)
            roadConditionCallback?.let { data.writeStrongBinder(it) }
            runCatching { target.transact(AidlProtocol.T_UNREGISTER_ROAD_CONDITION, data, reply, 0) }
        } catch (error: Throwable) {
            Log.w(TAG, "注销路况监听失败", error)
        } finally {
            runCatching { reply.recycle() }
            runCatching { data.recycle() }
            roadConditionRegistered = false
        }
    }

    private fun registerLocationListener() {
        val target = binder ?: return
        val listener = stateCallback ?: return
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(AidlProtocol.DESCRIPTOR)
            data.writeStrongBinder(listener)
            val ok = runCatching { target.transact(AidlProtocol.T_REGISTER_LOCATION, data, reply, 0) }
                .getOrDefault(false)
            locationRegistered = ok && binder === target
            Log.i(TAG, "注册车道级定位监听 -> $ok")
        } catch (error: Throwable) {
            locationRegistered = false
            Log.w(TAG, "注册车道级定位监听失败", error)
        } finally {
            runCatching { reply.recycle() }
            runCatching { data.recycle() }
        }
    }

    private fun unregisterLocationListener() {
        val target = binder?.takeIf { locationRegistered } ?: return
        val listener = stateCallback ?: return
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(AidlProtocol.DESCRIPTOR)
            data.writeStrongBinder(listener)
            runCatching { target.transact(AidlProtocol.T_UNREGISTER_LOCATION, data, reply, 0) }
        } finally {
            runCatching { reply.recycle() }
            runCatching { data.recycle() }
            locationRegistered = false
        }
    }

    private fun unregisterListener() {
        val target = binder?.takeIf { registered } ?: return
        val listener = callback ?: return
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(AidlProtocol.DESCRIPTOR)
            data.writeString(appContext.packageName)
            data.writeStrongBinder(listener)
            runCatching { target.transact(AidlProtocol.T_UNREGISTER_STATE, data, reply, 0) }
        } finally {
            runCatching { reply.recycle() }
            runCatching { data.recycle() }
            registered = false
        }
    }

    private fun pollLoop() {
        while (running) {
            val target = binder
            if (target == null) {
                dropStaleBindIfNeeded()
                // 未连上：按退避重试，别把 CPU 烧在 bind 上。
                runCatching { Thread.sleep(backoffMs) }
                backoffMs = (backoffMs * 2).coerceAtMost(BACKOFF_MAX_MS)
                attemptBind()
                continue
            }
            try {
                pollOnce(target)
                backoffMs = BACKOFF_MIN_MS
            } catch (error: Throwable) {
                // DeadObject / SecurityException：当成断线处理，交给下一轮重连。
                binder = null
                bound = false
                registered = false
                invalidateConnection("调用失败：${error.javaClass.simpleName}")
                Log.w(TAG, "轮询失败", error)
                runCatching { appContext.unbindService(connection) }
            }
            runCatching { Thread.sleep(POLL_INTERVAL_MS) }
        }
    }

    private fun pollOnce(target: IBinder) {
        val generation = synchronized(slotLock) {
            if (!running || binder !== target) return
            connectionGeneration
        }
        val startedAt = System.nanoTime()
        // 握手：第一次调 39 拿不到数值就说明接口不兼容，后续不用白跑。
        if (!handshakeDone) {
            handshakeDone = true
            if (readInt(target, AidlProtocol.T_STATE) == AidlProtocol.FAILED_INT) {
                hub.markIncompatible()
            }
        }
        // 2026-11-28（P1-3）：注册统一放在 pollOnce 末尾的集中补注册处，
        // 这里原来还有一次一模一样的 `if (!registered) registerListener()`，
        // 注册失败时同一拍会连打两次无效 binder transact。
        val state = readInt(target, AidlProtocol.T_STATE).takeIf { it != AidlProtocol.FAILED_INT }
        // 49 与广播 2002 同源同值，没必要 1 Hz 拉，5 秒一次足够做对照。
        if (tick % GUIDE_EVERY_TICKS == 0L) {
            readString(target, AidlProtocol.T_GUIDE)?.let { text ->
                synchronized(slotLock) {
                    if (generation != connectionGeneration || binder !== target) return@let
                    cachedGuide = text
                    /*
                     * 2026-11-28（体检报告 P0-2）：**内容没变就不刷新时间戳**。
                     *
                     * 判据同时看两件事：
                     * - 导航中（state == 1）：49 与 2002/code4 同源，刷新时间戳是正常的；
                     * - 非导航态：只有**内容真的变了**才刷新。此时如果还是同一份旧引导，
                     *   说明腾讯只是没清缓存，不能给它续命。
                     *
                     * 指纹解析不出来（null）时按"无法比较"处理，仍然刷新 —— 宁可让
                     * 一份合法引导看起来更新，也不要因为解析失败把真引导判成过期。
                     */
                    val fingerprint = GuideFingerprint.of(text)
                    val contentChanged = fingerprint == null || fingerprint != guideFingerprint
                    if (state == NAVI_STATE_NAVIGATING || contentChanged) {
                        if (fingerprint != null) guideFingerprint = fingerprint
                        guideAtMs = System.currentTimeMillis()
                        guideMonoMs = System.nanoTime() / 1_000_000
                    }
                }
            }
            // 本次结果单独录制；null 不能拿上一份缓存冒充本次成功。
            val routeResult = readString(target, AidlProtocol.T_ROUTE)
            if (hub.putAsyncExtra("routeInfo", routeResult, hub.currentRouteEpoch(), generation)) {
                hub.recordPull(AidlProtocol.T_ROUTE, routeResult)
            }
            // 注意：91（路况段）**不要在这里再调度一次** —— 它在 ASYNC_SCHEDULE 里已被移除
            // （实测 code=206 未实现）。历史上这里和调度表各发一份，等于每 5 拍多打一次 binder。
        }
        /*
         * 42 路况分段。
         *
         * 注册了 19 之后，路况变化会**立即推**过来；这里的轮询降为 5 秒兜底 ——
         * 推送只在导航态有效，服务重启/切态时会静默，兜底避免路况卡冻住。
         * 两者写同一个 conditionJson，天然幂等。
         */
        val condition = if (tick % 5 == 0L) readString(target, AidlProtocol.T_CONDITION) else null
        // 48 定位：广播完全没有的自车坐标/航向。
        val location = readLocation(target)
        if (location != null) {
            synchronized(slotLock) {
                if (generation != connectionGeneration || binder !== target) return
                val nowMono = System.nanoTime() / 1_000_000
                when (measurementClock.observe(location.timeMs, nowMono)) {
                    AidlMeasurementClock.Outcome.MISSING -> hub.recordLocationMissingTime()
                    AidlMeasurementClock.Outcome.REPEATED -> hub.recordLocationRepeatRead()
                    AidlMeasurementClock.Outcome.BACKWARDS -> hub.recordLocationTimeBackwards()
                    AidlMeasurementClock.Outcome.ADVANCED -> Unit
                }
                locationAtMs = System.currentTimeMillis()
                locationMonoMs = System.nanoTime() / 1_000_000
            }
        }

        // 注册后腾讯才会推；掉了就补注册（服务重启后注册会失效）。
        if (!registered) registerListener()
        if (!locationRegistered) registerLocationListener()
        if (!roadConditionRegistered) registerRoadConditionListener()

        /*
         * 34 只作模式观测，不授权车道控制。
         *
         * - 已知状态变化立即读；
         * - **导航(1)与巡航(3)都每 30 秒复查**：车道级 UI 可以独立于导航状态变化，
         *   只盯 state==1 会让巡航期长时间不刷新；
         * - `naviStatePending` 只在**请求确实发出后**清掉 —— 之前先清后发，槽位被占时
         *   请求被跳过，这次刷新机会就永久丢了。
         */
        if (state in KNOWN_NAVI_STATES && state != lastStateForModel) {
            lastStateForModel = state
            demandNaviRefresh()
        }
        val stateMono = System.nanoTime() / 1_000_000
        val periodicStateDue = (state == 1 || state == 3) &&
            stateMono - naviStateRequestedMonoMs >= NAVI_STATE_REFRESH_MS
        // 锁内取需求快照 → 锁外发送 → 锁内核验身份后消费
        val wanted = pendingNaviVersion()
        if ((wanted != null || periodicStateDue) && stateMono - naviStateRequestedMonoMs >= NAVI_STATE_DEBOUNCE_MS) {
            val generationAtSend = generation
            val sent = requestAsync(target, AidlAsyncRequests.NAVI_STATE)
            if (sent) {
                wanted?.let { consumeNaviVersion(it, true, generationAtSend) }
                naviStateRequestedMonoMs = stateMono
            }
        }

        /*
         * 异步拉取按「变化快慢」分档，避免 12 个通道全部 1 Hz 把 binder 打满：
         * 1 Hz = 车道线/灯态列表/方向；2 s = 限速；5 s = 路况段/交通引导；
         * 10 s = 拥堵/引导段；30 s = 备选路线/途经点/目的地属性/路线形状点。
         */
        currentTick = tick
        /*
         * 86（guidanceSegment）的**按需单次拉取**（2026-11-25 第二次修正）。
         *
         * 上一版是"路口 <300m 就把 86 提到 2s、保持 15s"，1944 实证证伪：
         * 86 的载荷是整条路线段数组，全程 22 分钟只变了 **2 次**，相邻帧不同率 **0.5%**；
         * 而 remain ≤300m 的时长占比 35%，提频白打 +65% 的 binder。
         *
         * 现在只在 Hub 报"路口指纹变了"（code4 推送里 type/路名变化）时插一次请求。
         * 同一拍静态表若正好也要发 86，会被 `requestAsync` 的在途槽位挡掉 —— 不用额外去重。
         */
        val guidanceVersion = hub.pendingGuidanceVersion()
        if (guidanceVersion != null && !backoffActive(AidlAsyncRequests.GUIDANCE_SEGMENT)) {
            // 捕获发请求时的代次：断开后迟到的消费会被 Hub 按代次丢弃
            val generationAtSend = generation
            val sent = requestAsync(target, AidlAsyncRequests.GUIDANCE_SEGMENT)
            hub.consumeGuidanceVersion(guidanceVersion, sent, generationAtSend)
        }

        for ((code, everyTicks) in ASYNC_SCHEDULE) {
            if (backoffActive(code)) continue
            if (everyTicks == 1L || tick % everyTicks == 0L) requestAsync(target, code)
        }

        // 选路事件触发的一次性请求（10 秒去抖）
        val mono = System.nanoTime() / 1_000_000
        val wantedRoute = synchronized(refreshLock) {
            if (routeListVersion > routeListConsumed) routeListVersion else null
        }
        if (wantedRoute != null && mono - routeListRequestedMonoMs > 10_000) {
            val generationAtSend = generation
            if (requestAsync(target, AidlAsyncRequests.ROUTE_LIST)) {
                synchronized(refreshLock) {
                    if (generationAtSend == connectionGeneration) {
                        routeListConsumed = maxOf(routeListConsumed, wantedRoute)
                    }
                }
                routeListRequestedMonoMs = mono
            }
        }

        sweepRequestTimeouts(System.nanoTime() / 1_000_000)

        val latency = (System.nanoTime() - startedAt) / 1_000_000
        tick++
        hub.publish(
            state = state,
            guide = cachedGuide,
            guideAtMs = guideAtMs,
            condition = condition,
            location = location,
            locationAtMs = locationAtMs,
            latency = latency,
            guideMonoMs = guideMonoMs,
            locationMonoMs = locationMonoMs,
            locationMeasuredMonoMs = measurementClock.measuredMonoMs,
            monoMs = System.nanoTime() / 1_000_000,
            generation = generation,
        )
    }

    /**
     * 发起一次异步拉取。
     *
     * ## 为什么每次请求都新建 Binder（而不是按 code 复用）
     * 复用会把"请求身份"退化成一张可变表：旧请求 A 发出 → 换路线 → 新请求 B 覆盖表项 →
     * A 的结果迟到，读到的却是 B 的纪元，于是 A 绕过了旧路线丢弃保护。
     * 现在每个请求捕获**不可变身份**（请求号 + 路线纪元 + 发出时刻），迟到回调仍按 A 的身份拒收。
     *
     * 分配成本可以接受：一个 code 每次只允许 1 个在途请求，Binder 数量有界（最多 12 个）。
     */
    /**
     * 发起一次异步请求。
     *
     * @return true = 本次**确实发出**（transact 成功）；false = 有在途/无 key/发送失败。
     * 调度方靠返回值决定要不要清 pending —— 先清后发会丢失刷新机会。
     */
    internal fun requestAsync(target: IBinder, code: Int): Boolean {
        val key = AidlAsyncRequests.KEYS[code] ?: return false
        val now = nowMonoMs()

        // 取槽位：已有在途且未超时 → 本次跳过（有界）；已超时 → 释放并记一次 timeout
        val slot = synchronized(slotLock) {
            if (!running || binder !== target) return@synchronized null
            val existing = slots[code]
            if (existing != null) {
                if (now - existing.issuedMonoMs < requestTimeoutMs) return@synchronized null
                slots.remove(code)
                onRequestTimeout(code, existing.requestId)
            }
            RequestSlot(
                requestId = ++requestSeq,
                code = code,
                epoch = hub.currentRouteEpoch(),
                generation = connectionGeneration,
                issuedMonoMs = now,
                target = target,
            ).also { slots[code] = it }
        } ?: return false

        val binder = resultBinderFactory(key) { result ->
            /*
             * 核验 + 提交在**同一个临界区**完成：中间不留"检查完、还没写"的窗口。
             * 锁内只做短状态变更（删槽 + 写 map），日志/通知留在锁外，避免 Client→Hub→Bridge 互锁。
             */
            val nowMono = nowMonoMs()
            var outcome: String? = null
            synchronized(slotLock) {
                val owned = slots[code] === slot
                val shape = code == AidlAsyncRequests.ROUTE_SHAPE
                if (owned && !shape) slots.remove(code)
                val expired = nowMono - slot.issuedMonoMs >= requestTimeoutMs
                outcome = when {
                    !owned -> "stale"
                    expired -> "timeout"
                    slot.generation != connectionGeneration -> "stale"
                    binder !== slot.target -> "stale"
                    slot.epoch != hub.currentRouteEpoch() -> "stale"
                    else -> null
                }
                if (outcome == null) {
                    when (result.status) {
                        AsyncStatus.SUCCESS -> {
                            outcome = if (shape) AidlAsyncRequests.routeShapeOutcome(result.json)
                                else if (result.json.isNullOrBlank()) "empty" else "success"
                            if (outcome == "success" || !shape && outcome == "empty") {
                                if (!hub.putAsyncExtra(result.key, result.json, slot.epoch, slot.generation)) {
                                    outcome = "stale"
                                }
                            }
                        }
                        AsyncStatus.FAIL -> outcome = "fail"
                        AsyncStatus.PARSE_ERROR -> outcome = "parse_error"
                    }
                }
                // 94保留截止窗口内的全部片；partial仅录制，不组装或发布路线。
                if (shape && outcome != "partial") {
                    if (slots[code] === slot) slots.remove(code)
                }
            }
            // —— 以下全部在锁外 ——
            hub.recordPullOutcome(
                code = code,
                outcome = outcome,
                requestId = slot.requestId,
                json = result.json,
                errorCode = result.errorCode,
                message = result.message,
                generation = slot.generation,
                latencyMs = nowMono - slot.issuedMonoMs,
                requestRouteEpoch = slot.epoch,
            )
            noteAsyncOutcome(code, outcome, result.errorCode)
            when (outcome) {
                "success" -> Unit
                "empty" -> hub.onPullEmpty(result.key)
                "fail" -> hub.onPullFail(result.key, result.errorCode, result.message)
                "parse_error" -> hub.onPullParseError(result.key, result.message)
                "timeout" -> {
                    // 超时/被拒的 34：当前连接与路线仍有效就再排一次（去抖由轮询线程控制）
                    onRequestTimeout(code, slot.requestId)
                }
                "stale" -> {
                    hub.recordAsyncStale(result.key, slot.requestId)
                    // 跨路线被拒：清掉的 HD 需要新路线的值，而不是等 30 秒周期
                    if (code == AidlAsyncRequests.NAVI_STATE) demandNaviRefresh()
                }
            }
            hub.recordAsyncLatency(code, nowMono - slot.issuedMonoMs, slot.requestId)
        }

        val transacted = withParcel(code) { data, reply ->
            data.writeStrongBinder(binder)
            target.transact(code, data, reply, 0)
            reply.readException()
            Unit
        }
        if (transacted == null) {
            synchronized(slotLock) { if (slots[code] === slot) slots.remove(code) }
            hub.recordAsyncFail(code, slot.requestId)
            return false
        }
        return true
    }

    /**
     * 按结果调整调度：成功清零，业务不可用累计退避，205 视为正常。
     *
     * 退避只影响**调度频率**，不会取消监听/注册；模式或连接变化后由 invalidation 重置。
     */
    private fun noteAsyncOutcome(code: Int, outcome: String?, errorCode: Int) {
        synchronized(slotLock) {
            when (outcome) {
                "success" -> {
                    codeFailStreak.remove(code)
                    codeBackoffUntil.remove(code)
                }
                "fail" -> {
                    if (errorCode == 205) return // 正常缺数据，不计失败
                    val streak = (codeFailStreak[code] ?: 0) + 1
                    codeFailStreak[code] = streak
                    AidlAsyncRequests.backoffTicksFor(errorCode, streak)?.let {
                        codeBackoffUntil[code] = currentTick + it
                    }
                }
            }
        }
    }

    private fun backoffActive(code: Int): Boolean =
        synchronized(slotLock) { (codeBackoffUntil[code] ?: 0L) > currentTick }

    /** 轮询线程调用：释放超时占位，避免服务端不回调时该接口被永久跳过。 */
    /**
     * 超时的**唯一收口**（2026-11-25 修 bug）。
     *
     * 原来有三条路会"记一次超时"：回调 `timeout` 分支、`sweepRequestTimeouts()`、
     * `requestAsync()` 自己释放过期槽位。只有第一条会补 `demandNaviRefresh()`，
     * 另外两条让 34 白等到 30s 周期兜底（`HD_NAVI_TTL_MS=45s`，连续两次超时才真过期）。
     *
     * 收成一个函数，以后再加超时入口不会漏。
     */
    private fun onRequestTimeout(code: Int, requestId: Long) {
        hub.recordAsyncTimeout(code, requestId)
        if (code == AidlAsyncRequests.NAVI_STATE) demandNaviRefresh()
    }

    internal fun sweepRequestTimeouts(nowMonoMs: Long) {
        val expired = ArrayList<Pair<Int, RequestSlot>>()
        synchronized(slotLock) {
            val iterator = slots.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (nowMonoMs - entry.value.issuedMonoMs >= requestTimeoutMs) {
                    expired += entry.key to entry.value
                    iterator.remove()
                }
            }
        }
        expired.forEach { (code, slot) -> onRequestTimeout(code, slot.requestId) }
    }

    /**
     * 连接失效：所有"属于这条连接"的东西一次性作废。
     *
     * 断开回调不一定每次都来（进程被杀、poll 异常），所以 pollLoop 的异常分支也要调它；
     * 否则 registered / locationRegistered / handshakeDone 会一直保持 true，
     * 新服务接上来时不会重新注册。
     */
    internal fun invalidateConnection(reason: String? = null) {
        synchronized(slotLock) {
            slots.clear()
            connectionGeneration += 1
            hub.setConnectionGeneration(connectionGeneration)
        }
        registered = false
        locationRegistered = false
        /*
         * 2026-11-28（P1-3）：漏清这一对会让**重连后区间测速推送永久静默** ——
         * pollOnce 末尾是 `if (!roadConditionRegistered) registerRoadConditionListener()`，
         * 标志停在 true、binder 却已经换了，于是再也不会补注册。
         * `onServiceDisconnected` 里清了，异常断线这条路径没清。
         */
        roadConditionRegistered = false
        roadConditionCallback = null
        handshakeDone = false
        // 定位测量基线属于连接：不能把上一条连接的测量时间带进新连接
        measurementClock.reset()
        cachedGuide = null
        guideFingerprint = null
        guideAtMs = 0
        guideMonoMs = 0
        locationAtMs = 0
        locationMonoMs = 0
        routeJson = null
        /*
         * 2026-11-25 删掉这里的 `demandNaviRefresh()`：
         * 它加的 1 紧接着被下面 `naviRefreshVersion = 0` 覆盖，是从未生效的死代码。
         * 新连接要不要拉 34，由 `handshakeDone` / 状态变化 / 30s 周期决定，
         * 不需要在失效时预设一个立刻被抹掉的需求。
         */
        lastStateForModel = null
        naviStateRequestedMonoMs = 0
        routeListPending = false
        codeFailStreak.clear()
        codeBackoffUntil.clear()
        /*
         * 水位清零必须在 `refreshLock` 内：这两个字段不是 `@Volatile`，
         * 锁外写、锁内读（`pendingNaviVersion()`）可能让读线程看到
         * "refresh 已清零、consumed 还是旧值"的撕裂组合，需求会被静默吞掉。
         */
        synchronized(refreshLock) {
            naviRefreshVersion = 0
            naviConsumedVersion = 0
            routeListVersion = 0
            routeListConsumed = 0
        }
        routeListRequestedMonoMs = 0
        hub.onDisconnected(reason)
    }

    private fun readInt(target: IBinder, code: Int): Int = withParcel(code) { data, reply ->
        if (!target.transact(code, data, reply, 0)) return@withParcel null
        reply.readException()
        if (reply.dataAvail() < PARCEL_INT_BYTES) return@withParcel null
        reply.readInt()
    } ?: AidlProtocol.FAILED_INT

    private fun readString(target: IBinder, code: Int): String? = withParcel(code) { data, reply ->
        if (!target.transact(code, data, reply, 0)) return@withParcel null
        reply.readException()
        reply.readString()
    }

    /**
     * 48 的 Parcel 顺序与 `LocationDetailInfo.readFromParcel` 一致。
     * 任一字段越界都整体作废（返回 null），不返回"半对"的坐标。
     */
    private fun readLocation(target: IBinder): AidlLocation? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(AidlProtocol.DESCRIPTOR)
            if (!target.transact(AidlProtocol.T_LOCATION, data, reply, 0)) return null
            reply.readException()
            if (reply.dataAvail() < PARCEL_INT_BYTES) return null
            if (reply.readInt() == 0) return null // 空 Parcelable
            if (reply.dataAvail() < LOCATION_MIN_BYTES) return null
            val lat = reply.readDouble()
            val lon = reply.readDouble()
            val speed = reply.readFloat()
            val direction = reply.readFloat()
            val accuracy = reply.readFloat()
            val sats = reply.readInt()
            val altitude = reply.readDouble()
            val type = reply.readInt()
            val time = reply.readLong()
            val gpsQuality = reply.readInt()
            val loctype = reply.readInt()
            val isSimulateLoc = reply.readByte().toInt() != 0
            val provider = reply.readString()
            if (reply.dataAvail() < LOCATION_TAIL_MIN_BYTES) return null
            val inPark = reply.readInt()
            val fixmode = reply.readInt()
            val hdop = reply.readDouble()
            val vdop = reply.readDouble()
            val pdop = reply.readDouble()
            val phonedir = reply.readDouble()
            val azimuth = reply.readDouble()
            val elevation = reply.readDouble()
            fun readTailString(): String? {
                check(reply.dataAvail() >= PARCEL_INT_BYTES) { "truncated location string" }
                return reply.readString()
            }
            val province = readTailString()
            val city = readTailString()
            val district = readTailString()
            val street = readTailString()
            if (!lat.isFinite() || !lon.isFinite()) return null
            AidlLocation(
                lat = lat, lon = lon, speed = speed.toDouble(), direction = direction.toDouble(),
                accuracy = accuracy.toDouble(), sats = sats, altitude = altitude, type = type,
                timeMs = time, provider = provider, phonedir = phonedir, azimuth = azimuth,
                elevation = elevation, province = province, city = city, district = district,
                street = street,
                gpsQuality = gpsQuality, loctype = loctype, isSimulateLoc = isSimulateLoc,
                inPark = inPark, fixmode = fixmode, hdop = hdop, vdop = vdop, pdop = pdop,
            )
        } catch (error: android.os.DeadObjectException) {
            throw error
        } catch (error: Throwable) {
            Log.w(TAG, "定位解析失败", error)
            null
        } finally {
            runCatching { reply.recycle() }
            runCatching { data.recycle() }
        }
    }

    private inline fun <T> withParcel(
        code: Int,
        block: (Parcel, Parcel) -> T,
    ): T? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(AidlProtocol.DESCRIPTOR)
            block(data, reply)
        } catch (error: android.os.DeadObjectException) {
            throw error
        } catch (error: Throwable) {
            Log.v(TAG, "transact $code 失败: ${error.javaClass.simpleName}")
            null
        } finally {
            runCatching { reply.recycle() }
            runCatching { data.recycle() }
        }
    }

    private companion object {
        const val TAG = "TencentAidl"
        const val NANOS_PER_MS = 1_000_000L
        const val PARCEL_INT_BYTES = 4
        const val LOCATION_MIN_BYTES = 140
        const val LOCATION_TAIL_MIN_BYTES = 72
        const val NAVI_STATE_REFRESH_MS = 30_000L
        const val NAVI_STATE_DEBOUNCE_MS = 5_000L
        val KNOWN_NAVI_STATES = setOf(0, 1, 3)
        /** 39 的导航态：只有这个状态下 49 的时间戳才会被无条件刷新（见 P0-2 注释）。 */
        const val NAVI_STATE_NAVIGATING = 1
        const val POLL_INTERVAL_MS = 1_000L
        const val GUIDE_EVERY_TICKS = 5L
        /** 备选路线/途经点等慢变量：30 秒一次 */
        const val SLOW_EVERY_TICKS = 30L

        /*
         * 曾经有一个 `APPROACH_EVERY_TICKS = 2L`（路口 <300m 时把 86 提到 2s），已删除。
         * 1944 实证：86 payload 全程只变 2 次、相邻帧不同率 0.5%，提频拿不到新内容；
         * 现在改为 Hub 的 `pendingGuidanceVersion()` 事件驱动单次拉取，不需要第二个周期常量。
         */
        const val BACKOFF_MIN_MS = 1_000L
        const val BACKOFF_MAX_MS = 30_000L
        /** 绑上但迟迟不回调的容忍时限 */
        const val CONNECT_TIMEOUT_MS = 6_000L

        /**
         * code -> 每几拍拉一次。
         *
         * ## 61/91/93 已从默认调度里移除（有真机证据，不要加回来）
         *
         * | code | 方法 | 实测 |
         * |---:|---|---|
         * | 61 | getRouteListCountDownState | **会把腾讯车机版打崩**：`RouteListFragment.ua` → `CountDownButton.h()` NPE（`code=221 can not found page` 之后照样回调 success）。这是第三个进程的崩溃，不能用"反正失败无害"来辩护 |
         * | 91 | getRouteTrafficSegment | `code=206 current interface is not implement`，恒失败 |
         * | 93 | getTrafficGuideInfo | `code=206 current interface is not implement`，恒失败 |
         *
         * 93/91 若要再试，必须先确认腾讯版本实现了接口；61 必须确认路线列表页存在才可调用（当前无此判据）。
         */
        val ASYNC_SCHEDULE = listOf(
            AidlAsyncRequests.LANE_LINE to 1L,
            AidlAsyncRequests.NAVI_DIRECTION to 1L,
            AidlAsyncRequests.SPEED_LIMIT to 2L,
            AidlAsyncRequests.CONGESTION to 10L,
            AidlAsyncRequests.LOCATION_STATUS to 5L,
            AidlAsyncRequests.GUIDANCE_SEGMENT to 10L,
            // 80：服务区/收费站，30 秒一次。非导航态会回 207，别调高频率刷日志
            AidlAsyncRequests.HIGHWAY_INSTRUCTION to 30L,
            /*
             * 以下四个已从默认调度移除 —— 一次真机行程（13:06–13:13，含完整导航）
             * 各请求 17 次、**有效 0 次**，全部 onFail：
             *   37 viaPoints / 56 routeList / 92 destinationProperty / 94 routeShape
             * 继续每秒轮询只是白打 binder，还会刷满日志。需要时用 8899 手动触发或在
             * 确认腾讯版本实现后再加回来。
             */
        )
    }
}
