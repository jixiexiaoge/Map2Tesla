package com.navipilot.amap2tesla.projection

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.util.Log
import com.jixiexiaoge.drivingassist.pilot.PilotForegroundService
import com.navipilot.amap2tesla.ConnectionMode
import com.navipilot.amap2tesla.MapProjectionTarget
import com.navipilot.amap2tesla.ProjectionState
import com.navipilot.amap2tesla.network.TeslaVirtualIpService
import java.util.concurrent.Executors

class BluetoothProjectionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != BluetoothDevice.ACTION_ACL_CONNECTED &&
            action != BluetoothDevice.ACTION_ACL_DISCONNECTED
        ) {
            return
        }
        val config = BluetoothAutoStartPrefs.load(context)
        if (!config.enabled) return
        val device = extractBluetoothDevice(intent) ?: return
        val address = runCatching { device.address }.getOrNull()
        if (!BluetoothAutoStartPrefs.matchesConfiguredDevice(config, address)) {
            return
        }

        when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> handleConnected(context.applicationContext, config)
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> handleDisconnected(context.applicationContext, config)
        }
    }

    private fun handleConnected(appContext: Context, config: BluetoothAutoStartConfig) {
        Log.i(TAG, "Matched car Bluetooth connected: ${config.deviceName ?: config.deviceAddress}")
        ProjectionService.cancelAutoStop()
        if (config.syncPilotService) {
            runCatching { PilotForegroundService.start(appContext) }
                .onFailure { error -> Log.e(TAG, "Bluetooth auto-start PilotForegroundService failed", error) }
        }
        if (ProjectionState.running) {
            Log.i(TAG, "Projection already running; skipping Bluetooth auto-start")
            return
        }
        val mode = ConnectionMode.load(appContext)
        val target = MapProjectionTarget.load(appContext)
        if (mode != ConnectionMode.TESLA) {
            runCatching {
                ProjectionService.start(appContext, mode = mode, target = target)
            }.onFailure { error ->
                Log.e(TAG, "Bluetooth auto-start failed in LAN mode", error)
            }
            return
        }

        if (VpnService.prepare(appContext) != null) {
            Log.w(TAG, "Tesla VPN permission not yet granted; cannot auto-start in Tesla mode")
            ProjectionState.status = "蓝牙已连接，但尚未授权 Tesla VPN，请先打开 App 授权"
            return
        }

        val pendingResult = goAsync()
        executor.execute {
            try {
                if (!TeslaVirtualIpService.isReady()) {
                    TeslaVirtualIpService.start(appContext)
                    val deadline = System.currentTimeMillis() + VPN_READY_TIMEOUT_MS
                    while (!TeslaVirtualIpService.isReady() && System.currentTimeMillis() < deadline) {
                        Thread.sleep(VPN_POLL_INTERVAL_MS)
                    }
                }
                if (TeslaVirtualIpService.isReady() && !ProjectionState.running) {
                    ProjectionService.start(appContext, mode = mode, target = target)
                } else if (!TeslaVirtualIpService.isReady()) {
                    Log.w(TAG, "Tesla VPN did not become ready in time for Bluetooth auto-start")
                }
            } catch (error: Throwable) {
                Log.e(TAG, "Bluetooth auto-start failed in Tesla mode", error)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun handleDisconnected(appContext: Context, config: BluetoothAutoStartConfig) {
        if (!config.autoStopOnDisconnect) return
        if (ProjectionState.running) {
            val graceMs = config.disconnectGraceSeconds * 1_000L
            Log.i(
                TAG,
                "Matched car Bluetooth disconnected: scheduling auto-stop in ${config.disconnectGraceSeconds}s",
            )
            ProjectionService.scheduleAutoStop(graceMs)
        } else if (config.syncPilotService) {
            Log.i(TAG, "Matched car Bluetooth disconnected: stopping PilotForegroundService")
            runCatching { PilotForegroundService.stop(appContext) }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractBluetoothDevice(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }

    companion object {
        private const val TAG = "BtProjectionReceiver"
        private const val VPN_READY_TIMEOUT_MS = 3_000L
        private const val VPN_POLL_INTERVAL_MS = 150L
        private val executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "Navipilot-bt-autostart").apply { isDaemon = true }
        }
    }
}
