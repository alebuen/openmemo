package com.openmemo.glasses.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import com.openmemo.glasses.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The glasses' other Bluetooth links, the ones Android itself manages: calls (HFP) and media audio (A2DP).
 * OpenMemo only owns the data link. This class watches the others, writes every change to the activity log,
 * tells [GlassesTransport] when the glasses have connected on their own (so it opens the data link then instead
 * of paging the glasses while they reconnect their calls link), and reports whether calls reach the glasses.
 */
@SuppressLint("MissingPermission")
class GlassesAudioLink(
    private val context: Context,
    private val transport: GlassesTransport,
    private val settingsStore: SettingsStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _callsLinked = MutableStateFlow<Boolean?>(null)
    /** true: calls go to the glasses; false: the calls link is down; null: unknown (no permission yet). */
    val callsLinked: StateFlow<Boolean?> = _callsLinked.asStateFlow()

    @Volatile private var headset: BluetoothHeadset? = null
    private var started = false

    fun start() {
        if (started) return
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        val ok = runCatching {
            adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    if (profile == BluetoothProfile.HEADSET) {
                        headset = proxy as BluetoothHeadset
                        refresh("start")
                    }
                }

                override fun onServiceDisconnected(profile: Int) {
                    if (profile == BluetoothProfile.HEADSET) headset = null
                }
            }, BluetoothProfile.HEADSET)
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
                addAction(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED)
                addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            }
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            true
        }.getOrDefault(false)
        if (!ok) return
        started = true
        // Each time our data link comes up, check (and log) where the calls link stands.
        scope.launch {
            var last: ConnectionState? = null
            transport.status.collect { st ->
                if (st.state == ConnectionState.CONNECTED && last != ConnectionState.CONNECTED) refresh("data link up")
                last = st.state
            }
        }
    }

    private fun glasses(): BluetoothDevice? {
        val address = settingsStore.settings.value.lastDeviceAddress
        if (address.isEmpty()) return null
        return runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(address) }.getOrNull()
    }

    /** Reads the calls link state now. */
    fun refresh(reason: String) {
        val h = headset ?: return
        val device = glasses() ?: return
        val state = runCatching { h.getConnectionState(device) }.getOrNull() ?: return
        _callsLinked.value = state == BluetoothProfile.STATE_CONNECTED
        transport.note("System: calls link ${stateName(state)} ($reason)")
    }

    /** Ends Bluetooth voice recognition on the glasses (closes the assistant's audio path). */
    fun stopVoiceRecognition(): Boolean {
        val h = headset ?: return false
        val device = glasses() ?: return false
        return runCatching { h.stopVoiceRecognition(device) }.getOrDefault(false)
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            intent ?: return
            val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }
            val address = settingsStore.settings.value.lastDeviceAddress
            if (device == null || address.isEmpty() || !device.address.equals(address, ignoreCase = true)) return
            val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    transport.note("System: glasses in range (ACL connected)")
                    glassesAppeared(4_000L)
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> transport.note("System: glasses out of range (ACL disconnected)")
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    transport.note("System: calls link ${stateName(state)}")
                    when (state) {
                        BluetoothProfile.STATE_CONNECTED -> {
                            _callsLinked.value = true
                            glassesAppeared(1_500L)
                        }
                        BluetoothProfile.STATE_DISCONNECTED -> _callsLinked.value = false
                    }
                }
                BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED -> transport.note(
                    "System: call audio " + when (state) {
                        BluetoothHeadset.STATE_AUDIO_CONNECTED -> "on the glasses"
                        BluetoothHeadset.STATE_AUDIO_CONNECTING -> "connecting"
                        BluetoothHeadset.STATE_AUDIO_DISCONNECTED -> "off the glasses"
                        else -> "state $state"
                    }
                )
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> transport.note("System: media audio ${stateName(state)}")
            }
        }
    }

    /** The glasses connected by themselves: give their links a moment, then open the data link. */
    private fun glassesAppeared(afterMs: Long) {
        scope.launch {
            delay(afterMs)
            transport.onGlassesLinkedBySystem()
        }
    }

    private fun stateName(state: Int) = when (state) {
        BluetoothProfile.STATE_CONNECTED -> "connected"
        BluetoothProfile.STATE_CONNECTING -> "connecting"
        BluetoothProfile.STATE_DISCONNECTING -> "disconnecting"
        BluetoothProfile.STATE_DISCONNECTED -> "disconnected"
        else -> "state $state"
    }
}
