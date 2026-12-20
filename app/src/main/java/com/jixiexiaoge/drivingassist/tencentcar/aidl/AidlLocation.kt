package com.jixiexiaoge.drivingassist.tencentcar.aidl

/**
 * `getLastLocationDetailInfo`(48) 的解析结果。
 *
 * ## Parcel 字段顺序是硬编码的
 * 腾讯这侧没有公开 AIDL，顺序是从 `LocationDetailInfo.readFromParcel` 反推的，
 * 与 `tcprobe8888/NaviAidlClient.java` 里已验证过的顺序保持一致（真机取到
 * `lat=31.146196 / lon=120.623218 / direction=97.48` 与地图画面吻合）。
 *
 * 顺序一旦错位，后面所有字段都会串味，所以：
 * - 解析整体包在 try/catch 里，失败就整条作废，不返回"半对"的数据；
 * - [verified] 标记这一条是否成功读满，页面据此决定要不要显示。
 *
 * ## 坐标系
 * 原始 type=1 为 GCJ-02，type=2 为 WGS-84；其它类型未知。
 * 本模块保留原坐标，由业务适配器按显式类型转换，未知类型不得猜测。
 */
internal data class AidlLocation(
    val lat: Double = 0.0,
    val lon: Double = 0.0,
    /** km/h（48 接口实测口径） */
    val speed: Double = 0.0,
    /** 航向角，正北 0° 顺时针 */
    val direction: Double = 0.0,
    /** 定位精度（米） */
    val accuracy: Double = 0.0,
    val sats: Int = 0,
    val altitude: Double = 0.0,
    val type: Int = 0,
    /** 定位时刻（epoch ms） */
    val timeMs: Long = 0L,
    val provider: String? = null,
    val phonedir: Double = 0.0,
    val azimuth: Double = 0.0,
    val elevation: Double = 0.0,
    val province: String? = null,
    val city: String? = null,
    val district: String? = null,
    val street: String? = null,
    val gpsQuality: Int? = null,
    val loctype: Int? = null,
    /** 原始值；SDK 未填充时 false 不证明真实定位。 */
    val isSimulateLoc: Boolean? = null,
    val inPark: Int? = null,
    val fixmode: Int? = null,
    val hdop: Double? = null,
    val vdop: Double? = null,
    val pdop: Double? = null,
) {
    fun toJson(): String = buildString {
        append('{')
        append("\"lat\":").append(number(lat))
        append(",\"lon\":").append(number(lon))
        append(",\"speed\":").append(number(speed))
        append(",\"direction\":").append(number(direction))
        append(",\"accuracy\":").append(number(accuracy))
        append(",\"sats\":").append(sats)
        append(",\"altitude\":").append(number(altitude))
        append(",\"type\":").append(type)
        append(",\"time\":").append(timeMs)
        append(",\"provider\":").append(provider?.let(AidlJson::quote) ?: "null")
        append(",\"phonedir\":").append(number(phonedir))
        append(",\"azimuth\":").append(number(azimuth))
        append(",\"elevation\":").append(number(elevation))
        append(",\"province\":").append(province?.let(AidlJson::quote) ?: "null")
        append(",\"city\":").append(city?.let(AidlJson::quote) ?: "null")
        append(",\"district\":").append(district?.let(AidlJson::quote) ?: "null")
        append(",\"street\":").append(street?.let(AidlJson::quote) ?: "null")
        append(",\"gpsQuality\":").append(gpsQuality)
        append(",\"loctype\":").append(loctype)
        append(",\"isSimulateLoc\":").append(isSimulateLoc)
        append(",\"inPark\":").append(inPark)
        append(",\"fixmode\":").append(fixmode)
        append(",\"hdop\":").append(number(hdop))
        append(",\"vdop\":").append(number(vdop))
        append(",\"pdop\":").append(number(pdop))
        append('}')
    }

    private fun number(value: Double?): String =
        value?.takeIf { it.isFinite() }?.toString() ?: "null"
}
