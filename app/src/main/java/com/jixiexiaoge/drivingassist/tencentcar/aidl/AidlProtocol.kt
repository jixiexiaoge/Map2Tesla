package com.jixiexiaoge.drivingassist.tencentcar.aidl

/**
 * 腾讯车机版 SDK AIDL 的坐标（**全部来自反编译 jadx 源码，不是猜的**）。
 *
 * 服务：`com.tencent.wecarnavi` / `com.tencent.wecarnavi.sdk.NaviSdkService`
 * （manifest 里 `exported=true`、无 `android:permission`；`onBind` 直接返回 Binder，
 * 服务端零校验，所以三方 App 能 bind —— 前提是调用方解决了 Android 11+ 包可见性）。
 *
 * ## 为什么用裸 Binder 而不是生成 AIDL 接口
 * 1. 车机上不保证有那个 .aidl 文件，生成的 Stub 反而更脆弱；
 * 2. 我们只需要 5 个同步方法 + 1 个回调，裸 `transact` 足够；
 * 3. 出问题时能精确控制 Parcel 顺序（见 [AidlLocation.read]）。
 *
 * ## 兼容性红线
 * transaction 号会随腾讯版本变化。启动时先调一次 [T_STATE] 做握手：
 * 返回 [FAILED_INT] 说明接口不兼容，页面直接标红，而不是显示一堆 0。
 */
internal object AidlProtocol {

    const val PACKAGE = "com.tencent.wecarnavi"
    const val ACTION = "com.tencent.wecarnavi.sdk.NaviSdkService"
    const val DESCRIPTOR = "com.tencent.wecarnavi.sdk.INaviSdkService"

    /** 回调接口：ICommonStateListener */
    const val CALLBACK_DESCRIPTOR = "com.tencent.wecarnavi.sdk.ICommonStateListener"

    // ---- 同步取值（服务端 INaviSdkService）----
    /** 导航状态，int。 */
    const val T_STATE = 39
    /** 最新引导信息，String(JSON) —— 与广播 2002 同源同值，仅作对照。 */
    const val T_GUIDE = 49
    /** 路线信息，String(JSON)。实测常在导航早期返回 null，不代表接口坏。 */
    const val T_ROUTE = 41
    /** 路况分段，String(JSON) —— 广播没有，这是真增量。 */
    const val T_CONDITION = 42
    /** 定位详情，Parcelable(LocationDetailInfo) —— 广播完全没有的自车坐标/航向。 */
    const val T_LOCATION = 48

    // ---- 订阅 ----
    /** registerCommonStateListener(String pkg, ICommonStateListener) */
    const val T_REGISTER_STATE = 15
    /** unregisterCommonStateListener(String pkg, ICommonStateListener) */
    const val T_UNREGISTER_STATE = 16
    /** registerLocationListener(ISdkResultStateListener)：道路匹配结果（含 matchedIndex） */
    const val T_REGISTER_LOCATION = 17
    const val T_UNREGISTER_LOCATION = 18

    /**
     * 路况推送监听（19/20）。
     *
     * **Parcel 只有 writeStrongBinder，没有包名字符串** —— 这点和 15（registerCommonStateListener）
     * 不同。照抄 15 多写一个 String 会让注册**静默失败**（反编译 v9.11.0.159
     * `INaviSdkService.java:2746` 逐行核对）。
     */
    const val T_REGISTER_ROAD_CONDITION = 19
    const val T_UNREGISTER_ROAD_CONDITION = 20
    const val ROAD_CONDITION_DESCRIPTOR = "com.tencent.wecarnavi.sdk.IRoadConditionUpdateListener"
    const val CB_ROAD_CONDITION = 1

    /** 定位监听的回调接口（注意在 .bean 包下，和主接口不同） */
    const val LOCATION_DESCRIPTOR = "com.tencent.wecarnavi.sdk.bean.ISdkResultStateListener"
    /** ISdkResultStateListener.onStateChanged(String) */
    const val CB_LOCATION_STATE = 1

    // ---- 回调（ICommonStateListener）----
    /** onAutoStatusChangedDetail(int code, String json)：73=定位状态、74=红绿灯倒计时 */
    const val CB_STATUS_DETAIL = 9

    const val CODE_LOCATION_STATUS = 73
    const val CODE_TRAFFIC_LIGHT = 74

    /** transact 失败时 Parcel 读出来的哨兵，与 `Int.MIN_VALUE` 区分不开也不用区分。 */
    const val FAILED_INT = Int.MIN_VALUE
}
