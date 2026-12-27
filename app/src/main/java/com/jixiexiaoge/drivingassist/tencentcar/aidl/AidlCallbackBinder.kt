package com.jixiexiaoge.drivingassist.tencentcar.aidl

import android.os.Binder
import android.os.Parcel
import android.util.Log

/**
 * 通用回调 Binder：把 `ICommonStateListener` 的**全部 17 个回调**都收下来。
 *
 * 关键点：不同编号的参数形态不同（见 [AidlCallbacks.param]）。读错一个字段，
 * 后面的回调全部错位 —— 所以这里严格按接口定义逐个 case 读，读不出就整条作废，
 * 但**永远返回 true**（否则腾讯的 `RemoteCallbackList` 广播循环会抛异常）。
 */
internal class AidlCallbackBinder(
    /**
     * @param code 事务号（1..17）
     * @param arg  `INT` 类回调的整型参数；`INT_STRING` 时是业务码（73/74）。
     *             其它回调为 -1。**事务号 9 的业务码在参数里，别再混用。**
     */
    private val onEvent: (code: Int, arg: Int, json: String, summary: String) -> Unit,
) : Binder() {

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        return try {
            data.enforceInterface(AidlProtocol.CALLBACK_DESCRIPTOR)
            when (AidlCallbacks.param(code)) {
                AidlCallbacks.Param.NONE -> onEvent(code, -1, "", "")
                AidlCallbacks.Param.INT -> {
                    val value = data.readInt()
                    onEvent(code, value, "", "value=$value")
                }
                AidlCallbacks.Param.STRING -> {
                    val json = data.readString().orEmpty()
                    onEvent(code, -1, json, "")
                }
                AidlCallbacks.Param.INT_STRING -> {
                    // 9 = onAutoStatusChangedDetail：参数才是业务码（73 定位 / 74 灯态）
                    val business = data.readInt()
                    val json = data.readString().orEmpty()
                    onEvent(code, business, json, "code=$business")
                }
                AidlCallbacks.Param.STRING_STRING -> {
                    val first = data.readString().orEmpty()
                    val json = data.readString().orEmpty()
                    onEvent(code, -1, json, first.take(60))
                }
            }
            true
        } catch (error: Throwable) {
            Log.w(TAG, "回调解析失败 code=$code", error)
            true
        }
    }

    private companion object {
        const val TAG = "TencentAidl"
    }
}

/**
 * 异步拉取的回调（`ISdkResultCallback`）。
 *
 * 一个请求一个实例：接口本身不带请求标识，共用实例就分不清回来的 JSON 是谁的。
 */
/** 一次异步回调的结构化结果：成功/空/失败/解析异常都要能区分。 */
internal enum class AsyncStatus { SUCCESS, FAIL, PARSE_ERROR }

internal data class AsyncResult(
    val key: String,
    val status: AsyncStatus,
    val json: String? = null,
    val errorCode: Int = 0,
    val message: String = "",
)

internal class AidlResultBinder(
    private val key: String,
    private val onResult: (AsyncResult) -> Unit,
) : Binder() {

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        return try {
            data.enforceInterface(AidlAsyncRequests.DESCRIPTOR)
            when (code) {
                AidlAsyncRequests.CB_SUCCESS -> {
                    // 保留 null/空串原貌，结果状态与载荷分别记录。
                    onResult(AsyncResult(key, AsyncStatus.SUCCESS, json = data.readString()))
                }
                AidlAsyncRequests.CB_FAIL -> {
                    val errorCode = data.readInt()
                    val message = data.readString().orEmpty()
                    Log.w(TAG, "异步请求 $key 失败 code=$errorCode msg=$message")
                    onResult(AsyncResult(key, AsyncStatus.FAIL, null, errorCode, message))
                }
            }
            true
        } catch (error: Throwable) {
            Log.w(TAG, "异步回调解析失败 key=$key", error)
            onResult(AsyncResult(key, AsyncStatus.PARSE_ERROR, null, 0, error.javaClass.simpleName))
            true
        }
    }

    private companion object {
        const val TAG = "TencentAidl"
    }
}

/**
 * 定位监听（`registerLocationListener` / transaction 17）。
 *
 * 载荷是 `LocationInfoModel`：匹配后的经纬度、`rawLinkId`、`matchedIndex`、address/poiName。
 *
 * ⚠️ `matchedIndex` 取自**道路匹配结果**，实测值域 0..22（出现过 22），**不能**等同于
 * "自车在第几根车道" —— 与本车道路/车道显示的对应关系尚未核准，核准前不得当 current_lane。
 *
 * 服务端只在 `matchStatus==0 && matchPos!=null` 时才填，所以它天然稀疏，页面要用 TTL 兜底。
 */
internal class AidlStateBinder(
    private val onState: (json: String) -> Unit,
) : Binder() {

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        return try {
            data.enforceInterface(AidlProtocol.LOCATION_DESCRIPTOR)
            if (code == AidlProtocol.CB_LOCATION_STATE) {
                onState(data.readString().orEmpty())
            }
            true
        } catch (error: Throwable) {
            Log.w(TAG, "定位监听解析失败 code=$code", error)
            true
        }
    }

    private companion object {
        const val TAG = "TencentAidl"
    }
}
