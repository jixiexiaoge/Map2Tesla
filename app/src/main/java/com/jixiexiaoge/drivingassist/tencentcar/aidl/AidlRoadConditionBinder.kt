package com.jixiexiaoge.drivingassist.tencentcar.aidl

import android.os.Binder
import android.os.Parcel
import android.util.Log

/**
 * 路况推送回调（trans 19 注册）。
 *
 * 与 [AidlStateBinder] 同构：单 String、descriptor 不同、code=1。
 * 契约来自反编译 v9.11.0.159 `IRoadConditionUpdateListener.java:84-95`：
 *
 * ```
 * :92  enforceInterface("com.tencent.wecarnavi.sdk.IRoadConditionUpdateListener")
 * :93  onRoadConditionUpdate(parcel.readString())
 * ```
 *
 * **必须永远返回 true**：腾讯侧用 RemoteCallbackList 广播，返回 false 会让它的
 * 分发循环抛异常（现有 listener 实现也是这么做的）。
 */
internal class AidlRoadConditionBinder(
    private val onUpdate: (String) -> Unit,
) : Binder() {

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        return try {
            data.enforceInterface(AidlProtocol.ROAD_CONDITION_DESCRIPTOR)
            if (code == AidlProtocol.CB_ROAD_CONDITION) {
                onUpdate(data.readString().orEmpty())
            }
            true
        } catch (error: Throwable) {
            Log.w(TAG, "路况回调解析失败 code=$code", error)
            true
        }
    }

    private companion object {
        const val TAG = "TencentAidl"
    }
}
