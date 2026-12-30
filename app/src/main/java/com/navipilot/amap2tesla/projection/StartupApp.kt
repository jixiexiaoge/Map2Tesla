package com.navipilot.amap2tesla.projection

import android.content.Context
import com.navipilot.amap2tesla.ConnectionMode
import com.navipilot.amap2tesla.MapProjectionTarget
import com.navipilot.amap2tesla.ProjectionState

internal object StartupApp {
    const val GRID_COLUMNS = 3
    private val slotKey = Regex("""slot_(\d+)_package""")

    // Preserve existing slot indices and DPI settings; add another row when the grid fills up.
    fun slotIndices(keys: Set<String>): IntRange {
        val occupied = keys.mapNotNull { slotKey.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
        val rows = maxOf(2, (occupied.maxOrNull() ?: 0) / GRID_COLUMNS + 1)
        val count = rows * GRID_COLUMNS
        return 0 until if (occupied.size == count) count + GRID_COLUMNS else count
    }
    private const val PINNED = "bluetooth_package"
    private const val LAST = "last_successful_package"
    private fun prefs(context: Context) = context.getSharedPreferences("custom_projection_apps", Context.MODE_PRIVATE)

    fun pinned(context: Context) = prefs(context).getString(PINNED, null)

    fun pin(context: Context, pkg: String?) = prefs(context).edit().putString(PINNED, pkg).apply()

    fun rememberSuccess(context: Context, pkg: String) {
        prefs(context).edit().putString(LAST, pkg).apply()
    }

    fun choose(slots: List<String>, pinned: String?, last: String?, legacy: String): String? =
        if (pinned != null) pinned.takeIf { it in slots }
        else listOfNotNull(last, legacy).firstOrNull { it in slots } ?: slots.firstOrNull()

    fun resolve(context: Context, bluetooth: Boolean): String? {
        val prefs = prefs(context)
        val slots = slotIndices(prefs.all.keys).mapNotNull { prefs.getString("slot_${it}_package", null) }
        return choose(
            slots,
            if (bluetooth) pinned(context) else null,
            prefs.getString(LAST, null),
            MapProjectionTarget.load(context).packageName,
        )
    }

    fun start(context: Context, mode: ConnectionMode) {
        val pkg = resolve(context, bluetooth = true)
        val manager = context.packageManager
        val info = pkg?.let { manager.getLaunchIntentForPackage(it)?.resolveActivityInfo(manager, 0) }
        if (pkg == null || info == null) {
            ProjectionState.reportFailure("BLUETOOTH_APP", "上车应用未配置或已卸载，请在投屏页重新选择")
            return
        }
        ProjectionService.start(
            context, mode,
            target = MapProjectionTarget.entries.firstOrNull { it.packageName == pkg }
                ?: MapProjectionTarget.load(context),
            targetPackageName = pkg,
            targetDisplayName = info.applicationInfo.loadLabel(manager).toString(),
        )
    }
}
