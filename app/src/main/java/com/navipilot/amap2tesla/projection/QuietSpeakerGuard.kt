package com.navipilot.amap2tesla.projection

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log

object QuietSpeakerPrefs {
    private const val PREFS_NAME = "navipilot_quiet_speaker"
    private const val KEY_ENABLED = "enabled"

    fun isEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }
}

/**
 * Prevents audio from leaking out of the phone's built-in speaker during projection while
 * preserving audio when routed to Bluetooth (e.g. Tesla A2DP), wired headset, or USB audio.
 */
class QuietSpeakerGuard(private val context: Context) : AutoCloseable {
    private val audioManager: AudioManager? =
        context.getSystemService(AudioManager::class.java)
    private val lock = Any()
    private var started = false
    private var mutedByGuard = false
    private var savedVolume: Int = -1

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            syncVolumeState()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            syncVolumeState()
        }
    }

    fun start() {
        synchronized(lock) {
            if (started) return
            started = true
        }
        runCatching {
            audioManager?.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        }.onFailure { error ->
            Log.w(TAG, "Failed to register AudioDeviceCallback", error)
        }
        syncVolumeState()
    }

    fun syncVolumeState() {
        val manager = audioManager ?: return
        synchronized(lock) {
            if (!started) return
            val enabled = QuietSpeakerPrefs.isEnabled(context)
            val externalConnected = hasExternalAudioOutput(manager)
            val shouldMute = shouldMutePhoneSpeaker(
                guardEnabled = enabled,
                externalOutputConnected = externalConnected,
            )
            if (shouldMute && !mutedByGuard) {
                runCatching {
                    val current = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    savedVolume = current
                    if (current > 0) {
                        manager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                    }
                    mutedByGuard = true
                    Log.i(TAG, "Quiet speaker active: muted phone speaker (saved volume=$current)")
                }.onFailure { error ->
                    Log.w(TAG, "Could not mute phone speaker", error)
                }
            } else if (!shouldMute && mutedByGuard) {
                restoreVolumeLocked(manager)
            }
        }
    }

    private fun restoreVolumeLocked(manager: AudioManager) {
        val restoreTo = savedVolume
        mutedByGuard = false
        savedVolume = -1
        if (restoreTo > 0) {
            runCatching {
                val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                manager.setStreamVolume(AudioManager.STREAM_MUSIC, restoreTo.coerceAtMost(max), 0)
                Log.i(TAG, "Quiet speaker released: restored STREAM_MUSIC volume=$restoreTo")
            }.onFailure { error ->
                Log.w(TAG, "Could not restore STREAM_MUSIC volume", error)
            }
        }
    }

    override fun close() {
        val manager = audioManager
        synchronized(lock) {
            if (!started) return
            started = false
            if (mutedByGuard && manager != null) {
                restoreVolumeLocked(manager)
            }
        }
        runCatching {
            manager?.unregisterAudioDeviceCallback(deviceCallback)
        }
    }

    companion object {
        private const val TAG = "QuietSpeakerGuard"

        internal fun shouldMutePhoneSpeaker(
            guardEnabled: Boolean,
            externalOutputConnected: Boolean,
        ): Boolean = guardEnabled && !externalOutputConnected

        private fun hasExternalAudioOutput(manager: AudioManager): Boolean {
            val outputs = runCatching {
                manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            }.getOrDefault(emptyArray())
            return outputs.any { device ->
                when (device.type) {
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_BLE_SPEAKER,
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_USB_DEVICE,
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_AUX_LINE,
                    AudioDeviceInfo.TYPE_HDMI -> true
                    else -> false
                }
            }
        }
    }
}
