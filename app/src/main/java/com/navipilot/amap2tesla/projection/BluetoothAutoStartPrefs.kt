package com.navipilot.amap2tesla.projection

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

data class BluetoothAutoStartConfig(
    val enabled: Boolean = false,
    val deviceAddress: String? = null,
    val deviceName: String? = null,
    val autoStopOnDisconnect: Boolean = true,
    val disconnectGraceSeconds: Int = DEFAULT_DISCONNECT_GRACE_SECONDS,
    val syncPilotService: Boolean = false,
) {
    companion object {
        const val DEFAULT_DISCONNECT_GRACE_SECONDS = 30
    }
}

data class PairedBluetoothDevice(
    val name: String,
    val address: String,
)

object BluetoothAutoStartPrefs {
    private const val PREFS_NAME = "navipilot_bluetooth_autostart"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_DEVICE_ADDRESS = "device_address"
    private const val KEY_DEVICE_NAME = "device_name"
    private const val KEY_AUTO_STOP = "auto_stop"
    private const val KEY_GRACE_SECONDS = "grace_seconds"
    private const val KEY_SYNC_PILOT = "sync_pilot_service"

    fun load(context: Context): BluetoothAutoStartConfig {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return BluetoothAutoStartConfig(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            deviceAddress = prefs.getString(KEY_DEVICE_ADDRESS, null)?.takeIf { it.isNotBlank() },
            deviceName = prefs.getString(KEY_DEVICE_NAME, null)?.takeIf { it.isNotBlank() },
            autoStopOnDisconnect = prefs.getBoolean(KEY_AUTO_STOP, true),
            disconnectGraceSeconds = prefs.getInt(
                KEY_GRACE_SECONDS,
                BluetoothAutoStartConfig.DEFAULT_DISCONNECT_GRACE_SECONDS,
            ).coerceIn(5, 300),
            syncPilotService = prefs.getBoolean(KEY_SYNC_PILOT, false),
        )
    }

    fun save(context: Context, config: BluetoothAutoStartConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, config.enabled)
            .putString(KEY_DEVICE_ADDRESS, config.deviceAddress?.trim()?.uppercase())
            .putString(KEY_DEVICE_NAME, config.deviceName?.trim())
            .putBoolean(KEY_AUTO_STOP, config.autoStopOnDisconnect)
            .putInt(KEY_GRACE_SECONDS, config.disconnectGraceSeconds.coerceIn(5, 300))
            .putBoolean(KEY_SYNC_PILOT, config.syncPilotService)
            .apply()
    }

    fun matchesConfiguredDevice(
        config: BluetoothAutoStartConfig,
        incomingAddress: String?,
    ): Boolean {
        if (!config.enabled) return false
        val expected = config.deviceAddress?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val actual = incomingAddress?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return expected.equals(actual, ignoreCase = true)
    }

    fun hasBluetoothConnectPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    fun listBondedDevices(context: Context): List<PairedBluetoothDevice> {
        if (!hasBluetoothConnectPermission(context)) return emptyList()
        val adapter = runCatching {
            context.getSystemService(BluetoothManager::class.java)?.adapter
        }.getOrNull() ?: return emptyList()
        return runCatching {
            adapter.bondedDevices
                .orEmpty()
                .mapNotNull { device ->
                    val address = device.address?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val name = device.name?.takeIf { it.isNotBlank() } ?: address
                    PairedBluetoothDevice(name = name, address = address.uppercase())
                }
                .sortedWith(
                    compareByDescending<PairedBluetoothDevice> {
                        it.name.contains("tesla", ignoreCase = true) ||
                            it.name.contains("model", ignoreCase = true) ||
                            it.name.contains("car", ignoreCase = true)
                    }.thenBy { it.name.lowercase() },
                )
        }.getOrDefault(emptyList())
    }
}
