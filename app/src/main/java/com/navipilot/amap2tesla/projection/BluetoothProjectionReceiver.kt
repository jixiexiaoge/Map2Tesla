package com.navipilot.amap2tesla.projection

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.jixiexiaoge.drivingassist.pilot.PilotForegroundService
import com.navipilot.amap2tesla.ConnectionMode
import com.navipilot.amap2tesla.MapProjectionTarget
import com.navipilot.amap2tesla.ProjectionState
import com.navipilot.amap2tesla.network.TeslaVirtualIpService
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

internal class BluetoothSession {
    private val generation = AtomicLong()
    fun advance(): Long = generation.incrementAndGet()
    fun isCurrent(id: Long): Boolean = generation.get() == id
}

class BluetoothProjectionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != BluetoothDevice.ACTION_ACL_CONNECTED &&
            action != BluetoothDevice.ACTION_ACL_DISCONNECTED
        ) {
            return
        }
        val config = BluetoothAutoStartPrefs.load(context)
        val device = extractBluetoothDevice(intent) ?: return
        val address = runCatching { device.address }.getOrNull()
        if (!BluetoothAutoStartPrefs.matchesConfiguredDevice(config, address)) {
            return
        }

        val id = session.advance()
        main.removeCallbacksAndMessages(stopToken)
        when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> handleConnected(context.applicationContext, config, id)
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> handleDisconnected(context.applicationContext, config, id)
        }
    }

    private fun handleConnected(appContext: Context, config: BluetoothAutoStartConfig, id: Long) {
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
        } else if (VpnService.prepare(appContext) != null) {
            Log.w(TAG, "Tesla VPN permission not yet granted; cannot auto-start in Tesla mode")
            ProjectionState.status = "蓝牙已连接，但尚未授权 Tesla VPN，请先打开 App 授权"
        } else {
            prepareTesla(appContext, config, id)
        }
    }

    private fun prepareTesla(appContext: Context, config: BluetoothAutoStartConfig, id: Long) {
        val pendingResult = goAsync()
        thread(name = "Navipilot-bt-autostart", isDaemon = true) {
            try {
                if (!session.isCurrent(id)) return@thread
                if (!TeslaVirtualIpService.isReady()) {
                    TeslaVirtualIpService.start(appContext)
                    val deadline = android.os.SystemClock.elapsedRealtime() + VPN_READY_TIMEOUT_MS
                    while (session.isCurrent(id) && !TeslaVirtualIpService.isReady() &&
                        android.os.SystemClock.elapsedRealtime() < deadline
                    ) {
                        Thread.sleep(VPN_POLL_INTERVAL_MS)
                    }
                }
            } catch (error: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (error: IllegalStateException) {
                Log.e(TAG, "Bluetooth VPN preparation failed", error)
            } catch (error: SecurityException) {
                Log.e(TAG, "Bluetooth VPN permission denied", error)
            } finally {
                main.post {
                    try {
                        startIfCurrent(appContext, config, id)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }

    private fun startIfCurrent(context: Context, config: BluetoothAutoStartConfig, id: Long) {
        if (!session.isCurrent(id) || ProjectionState.running) return
        val current = BluetoothAutoStartPrefs.load(context)
        if (BluetoothAutoStartPrefs.matchesConfiguredDevice(current, config.deviceAddress) &&
            ConnectionMode.load(context) == ConnectionMode.TESLA && TeslaVirtualIpService.isReady()
        ) {
            runCatching { ProjectionService.start(context, mode = ConnectionMode.TESLA) }
                .onFailure { Log.e(TAG, "Bluetooth projection start rejected", it) }
        }
    }

    private fun handleDisconnected(appContext: Context, config: BluetoothAutoStartConfig, id: Long) {
        if (!config.autoStopOnDisconnect) return
        val graceMs = config.disconnectGraceSeconds * 1_000L
        if (ProjectionState.running) {
            Log.i(
                TAG,
                "Matched car Bluetooth disconnected: scheduling auto-stop in ${config.disconnectGraceSeconds}s",
            )
            if (!ProjectionService.scheduleAutoStop(graceMs)) {
                main.postDelayed({
                    if (session.isCurrent(id) && ProjectionState.running) ProjectionService.stop(appContext)
                }, stopToken, graceMs)
            }
        }
        if (config.syncPilotService) {
            main.postDelayed({
                val current = BluetoothAutoStartPrefs.load(appContext)
                val stillBound = BluetoothAutoStartPrefs.matchesConfiguredDevice(current, config.deviceAddress)
                val syncStop = current.syncPilotService && current.autoStopOnDisconnect
                if (session.isCurrent(id) && syncStop && stillBound) {
                    appContext.stopService(Intent(appContext, PilotForegroundService::class.java))
                }
            }, stopToken, graceMs)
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
        private val session = BluetoothSession()
        private val stopToken = Any()
        private val main by lazy { Handler(Looper.getMainLooper()) }
    }
}
