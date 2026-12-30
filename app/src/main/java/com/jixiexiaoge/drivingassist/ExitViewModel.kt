package com.jixiexiaoge.drivingassist

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jixiexiaoge.drivingassist.pilot.PilotForegroundService
import com.navipilot.amap2tesla.network.TeslaVirtualIpService
import com.navipilot.amap2tesla.privileged.AdbWirelessActivator
import com.navipilot.amap2tesla.privileged.PrivilegedBridge
import com.navipilot.amap2tesla.projection.BluetoothProjectionReceiver
import com.navipilot.amap2tesla.projection.ProjectionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

internal class ExitViewModel(private val app: Application) : AndroidViewModel(app) {
    var exiting by mutableStateOf(false)
        private set
    var finished by mutableStateOf(false)
        private set
    var incomplete = false
        private set

    fun start() {
        if (exiting) return
        exiting = true
        viewModelScope.launch {
            BluetoothProjectionReceiver.cancelPendingActions()
            val pilot = runCatching { app.stopService(Intent(app, PilotForegroundService::class.java)) }
            val vpn = runCatching { TeslaVirtualIpService.stop(app) }
            val targets = runCatching { ProjectionService.stopForExit(app) }
            val cleanup = withContext(Dispatchers.IO) {
                val activation = runCatching { AdbWirelessActivator.stopForExit(app) }
                val remote = runCatching { PrivilegedBridge.acquireDaemonBinders(app)?.display }.getOrNull()
                val failures = closeProjectedApps(targets.getOrDefault(emptySet()), app.packageName) { pkg ->
                    remote?.forceStopPackage(pkg) == true
                }
                val stopped = runCatching { PrivilegedBridge.shutdownDaemon(app) }.getOrDefault(false)
                activation.isSuccess && failures.isEmpty() && (stopped || remote == null)
            }
            incomplete = pilot.isFailure || vpn.isFailure || targets.isFailure || !cleanup
            finished = true
        }
    }
}

internal fun closeProjectedApps(targets: Set<String>, ownPackage: String, stop: (String) -> Boolean): List<String> =
    targets.filter { it.isNotBlank() && it != ownPackage }.filterNot { pkg ->
        runCatching { stop(pkg) }.onFailure { Timber.w(it, "Could not close projected app %s", pkg) }
            .getOrDefault(false)
    }
