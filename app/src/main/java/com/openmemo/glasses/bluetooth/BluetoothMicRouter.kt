package com.openmemo.glasses.bluetooth

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * Routes Android voice recognition input to the MemoMind One Bluetooth HFP/SCO microphone
 * when connected, and cleanly restores normal audio routing when listening stops.
 */
object BluetoothMicRouter {

    private const val TAG = "OpenMemoAudio"

    @Volatile
    private var scoActive = false

    fun acquireGlassesMic(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val scoDevice = am.availableCommunicationDevices.firstOrNull { dev ->
                    dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
                if (scoDevice != null) {
                    am.mode = AudioManager.MODE_IN_COMMUNICATION
                    val ok = am.setCommunicationDevice(scoDevice)
                    scoActive = ok
                    Log.i(TAG, "setCommunicationDevice(${scoDevice.productName}, type=${scoDevice.type}) -> $ok")
                    return@runCatching ok
                }
                Log.i(TAG, "No Bluetooth SCO mic available; using phone microphone")
                false
            } else {
                @Suppress("DEPRECATION")
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                @Suppress("DEPRECATION")
                am.startBluetoothSco()
                @Suppress("DEPRECATION")
                am.isBluetoothScoOn = true
                scoActive = true
                true
            }
        }.getOrElse { e ->
            Log.w(TAG, "Failed to acquire Bluetooth mic: ${e.message}")
            false
        }
    }

    fun releaseGlassesMic(context: Context) {
        if (!scoActive) return
        scoActive = false
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                am.isBluetoothScoOn = false
                @Suppress("DEPRECATION")
                am.stopBluetoothSco()
            }
            am.mode = AudioManager.MODE_NORMAL
            Log.i(TAG, "Released Bluetooth SCO mic")
        }
    }
}
