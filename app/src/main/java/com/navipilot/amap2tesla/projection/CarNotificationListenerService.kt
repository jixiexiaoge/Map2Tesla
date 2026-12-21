package com.navipilot.amap2tesla.projection

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.navipilot.amap2tesla.ProjectionState
import java.util.concurrent.atomic.AtomicLong

data class CarNotificationBanner(
    val id: Long,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val postedAtMs: Long,
)

object CarNotificationStore {
    private const val PREFS_NAME = "navipilot_car_notification"
    // Require opt-in even on upgrades from versions with automatic listener access.
    private const val KEY_ENABLED = "banner_opt_in"
    private const val KEY_CONTENT = "include_content"
    private const val BANNER_TTL_MS = 8_000L

    private val idCounter = AtomicLong(1L)
    @Volatile
    private var latest: CarNotificationBanner? = null

    fun isEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)
    }

    fun isContentEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_CONTENT, false)

    @Synchronized
    fun setContentEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_CONTENT, enabled).apply()
        clear()
    }

    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
        if (!enabled) {
            setContentEnabled(context, false)
        }
    }

    @Synchronized
    internal fun publish(
        packageName: String,
        appName: String,
        title: String,
        text: String,
        nowMs: Long = System.currentTimeMillis(),
        includeContent: Boolean = false,
    ): CarNotificationBanner {
        val banner = CarNotificationBanner(
            id = idCounter.getAndIncrement(),
            packageName = packageName,
            appName = appName.take(24),
            title = if (includeContent) title.take(48) else "",
            text = if (includeContent) text.take(96) else "",
            postedAtMs = nowMs,
        )
        latest = banner
        return banner
    }

    @Synchronized
    fun currentActive(nowMs: Long = System.currentTimeMillis()): CarNotificationBanner? {
        val item = latest ?: return null
        return item.takeIf { nowMs - it.postedAtMs in 0L..BANNER_TTL_MS }.also { latest = it }
    }

    @Synchronized
    fun clear() {
        latest = null
    }

    internal fun shouldForward(
        ownPackage: String,
        packageName: String?,
        flags: Int,
        title: String,
        text: String,
    ): Boolean {
        if (packageName.isNullOrBlank()) return false
        if (packageName == ownPackage) return false
        if (packageName in IGNORED_PACKAGES) return false
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return false
        if ((flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return false
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return false
        return title.isNotBlank() || text.isNotBlank()
    }

    private val IGNORED_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.android.providers.downloads",
    )
}

class CarNotificationListenerService : NotificationListenerService() {
    override fun onListenerDisconnected() {
        CarNotificationStore.clear()
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || !ProjectionState.running || ProjectionState.displayId == null) return
        if (!CarNotificationStore.isEnabled(applicationContext)) return
        val notification = sbn.notification ?: return
        if (notification.visibility == Notification.VISIBILITY_SECRET) return
        val extras = notification.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (
            extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras?.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString()?.trim().orEmpty()
        if (!CarNotificationStore.shouldForward(
                ownPackage = packageName,
                packageName = sbn.packageName,
                flags = notification.flags,
                title = title,
                text = text,
            )
        ) {
            return
        }
        val appName = runCatching {
            val ai = packageManager.getApplicationInfo(sbn.packageName, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(sbn.packageName)

        CarNotificationStore.publish(
            packageName = sbn.packageName,
            appName = appName,
            title = title,
            text = text,
            includeContent = CarNotificationStore.isContentEnabled(applicationContext),
        )
    }
}
