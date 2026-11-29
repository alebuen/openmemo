package com.openmemo.glasses

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import com.openmemo.glasses.service.GlassesForegroundService
import com.openmemo.glasses.ui.OpenMemoRoot
import com.openmemo.glasses.ui.OpenMemoTheme
import kotlinx.coroutines.flow.MutableSharedFlow

object HardwareKeyBus {
    /** Emits +1 for Volume Down (next page) and -1 for Volume Up (prev page). */
    val pageTurnEvents = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    @Volatile
    var captureVolumeKeys: Boolean = false
}

class MainActivity : ComponentActivity() {

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        GlassesForegroundService.start(this)
    }

    override fun onResume() {
        super.onResume()
        // After an app update the service restarts in the background, where Android refuses the
        // microphone type; voice commands then can't use the glasses mic. Opening the app fixes it.
        if (!GlassesForegroundService.micAllowed) GlassesForegroundService.start(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestAppPermissions()

        val app = application as OpenMemoApp
        setContent {
            OpenMemoTheme {
                OpenMemoRoot(app = app)
            }
        }
    }

    private fun requestAppPermissions() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_CALENDAR
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (HardwareKeyBus.captureVolumeKeys) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    HardwareKeyBus.pageTurnEvents.tryEmit(1)
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    HardwareKeyBus.pageTurnEvents.tryEmit(-1)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}
