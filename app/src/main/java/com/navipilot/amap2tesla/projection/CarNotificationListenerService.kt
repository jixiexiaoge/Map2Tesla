package com.navipilot.amap2tesla.projection

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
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
    private const val KEY_ENABLED = "banner_enabled"
    private const val BANNER_TTL_MS = 8_000L

    private val idCounter = AtomicLong(1L)
    @Volatile
    private var latest: CarNotificationBanner? = null

    fun isEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
        if (!enabled) {
            latest = null
        }
    }

    fun publish(
        packageName: String,
        appName: String,
        title: String,
        text: String,
        nowMs: Long = System.currentTimeMillis(),
    ): CarNotificationBanner {
        val banner = CarNotificationBanner(
            id = idCounter.getAndIncrement(),
            packageName = packageName,
            appName = appName.take(24),
            title = title.take(48),
            text = text.take(96),
            postedAtMs = nowMs,
        )
        latest = banner
        return banner
    }

    fun currentActive(nowMs: Long = System.currentTimeMillis()): CarNotificationBanner? {
        val item = latest ?: return null
        if (nowMs - item.postedAtMs > BANNER_TTL_MS) {
            latest = null
            return null
        }
        return item
    }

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
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (!CarNotificationStore.isEnabled(applicationContext)) return
        val notification = sbn.notification ?: return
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
            title = title.ifBlank { appName },
            text = text,
        )
        Log.d(TAG, "Forwarded notification banner from $appName")
    }

    companion object {
        private const val TAG = "CarNotificationListener"
    }
}
