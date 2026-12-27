package com.jixiexiaoge.drivingassist.pilot

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jixiexiaoge.drivingassist.MainActivity
import com.jixiexiaoge.drivingassist.R

/**
 * 领航后台保活前台服务。
 *
 * 允许用户在不开启虚拟屏投屏的情况下，依然在后台稳定采集高德/腾讯车机导航数据
 * 并向局域网 OpenPilot（7000/7714/7706）持续传输。
 * Android 14+ 在缺少定位权限时自动降级为 specialUse 前台类型，防止 SecurityException 崩溃。
 */
class PilotForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            PilotCoordinator.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        startForegroundSafely(buildNotification())
        PilotCoordinator.start(applicationContext)
        return START_STICKY
    }

    override fun onDestroy() {
        PilotCoordinator.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundSafely(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val hasLoc = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
            val fgsType = if (hasLoc) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
            try {
                startForeground(NOTIFICATION_ID, notification, fgsType)
            } catch (e: SecurityException) {
                Log.w(TAG, "Location FGS rejected, falling back to specialUse: ${e.message}")
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Map2Tesla 领航服务",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "保持高德/腾讯车机导航采集与 OpenPilot 局域网通信活跃"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val isEn = com.jixiexiaoge.drivingassist.AppLocale.isEnglish(this)
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(if (isEn) "Map2Tesla · Pilot Active" else "特投屏 · 领航中")
            .setContentText(
                if (isEn) "Auto-detecting Amap/Tencent navigation and syncing with OpenPilot"
                else "正在自动识别高德/腾讯导航并与 OpenPilot 保持通信"
            )
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        private const val TAG = "PilotForegroundService"
        private const val CHANNEL_ID = "navipilot_pilot_channel"
        private const val NOTIFICATION_ID = 20080
        const val ACTION_START = "com.jixiexiaoge.map2tesla.action.PILOT_START"
        const val ACTION_STOP = "com.jixiexiaoge.map2tesla.action.PILOT_STOP"

        fun start(context: Context) {
            val intent = Intent(context, PilotForegroundService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, PilotForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
        }
    }
}
