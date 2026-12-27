package com.navipilot.amap2tesla.projection

import android.content.Context

/**
 * 领航地图模式（仅保留高德车机版与腾讯车机版；支持自动识别）。
 */
enum class RunMode(
    val storageKey: String,
    val label: String,
    val packageName: String,
) {
    AMAP("amap", "高德车机版", "com.autonavi.amapauto"),
    TENCENT("tencent", "腾讯车机版", "com.tencent.wecarnavi");

    val isTencent: Boolean get() = this == TENCENT

    companion object {
        fun fromKey(key: String?): RunMode? = entries.firstOrNull { it.storageKey == key }
    }
}

enum class PilotMapPreference(val storageKey: String) {
    AUTO("auto"),
    AMAP("amap"),
    TENCENT("tencent");

    companion object {
        fun fromKey(key: String?): PilotMapPreference =
            entries.firstOrNull { it.storageKey == key } ?: AUTO
    }
}

object RunModePrefs {
    private const val PREFS = "amap2tesla_run_mode"
    private const val KEY_MODE = "run_mode"
    private const val KEY_PREF = "pilot_map_pref"

    fun load(context: Context): RunMode? = RunMode.fromKey(
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MODE, null)
    )

    fun save(context: Context, mode: RunMode) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, mode.storageKey)
            .apply()
    }

    fun loadOrDefault(context: Context): RunMode = load(context) ?: RunMode.AMAP

    fun loadPreference(context: Context): PilotMapPreference = PilotMapPreference.fromKey(
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PREF, null)
    )

    fun savePreference(context: Context, pref: PilotMapPreference) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PREF, pref.storageKey)
            .apply()
    }
}
