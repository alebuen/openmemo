package com.openmemo.glasses.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import java.io.IOException
import java.util.UUID

/**
 * The glasses' audio channel (RFCOMM UUID 0x2024, "wq_record_v2" in the official app). While it is
 * open and long recording is on, the glasses send Opus audio here in batches (docs/LONG_RECORDING.md).
 * Verified on MemoMind One: 16 kHz mono Opus (CELT), 20 ms frames, legacy 49-byte frame layout.
 */
class RecordChannel(private val context: Context) {
    @Volatile
    private var socket: BluetoothSocket? = null

    val isOpen: Boolean get() = socket != null

    /**
     * Connects and blocks, passing long-recording Opus frames to [onFrame] until the channel closes
     * (glasses gone, or [close]). [onConnected] runs once the channel is open. Returns false if it could not connect.
     */
    @SuppressLint("MissingPermission")
    fun run(address: String, onConnected: () -> Unit, onFrame: (ByteArray) -> Unit): Boolean {
        val device = context.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(address)
        val s = connect(device) ?: return false
        socket = s
        onConnected()
        val parser = RecordPacketParser()
        val buf = ByteArray(4096)
        var bytes = 0L
        try {
            while (true) {
                val n = s.inputStream.read(buf)
                if (n < 0) break
                bytes += n
                parser.feed(buf, n).forEach(onFrame)
            }
        } catch (e: IOException) {
            Log.i(TAG, "audio channel closed: ${e.message}")
        } finally {
            socket = null
            runCatching { s.close() }
        }
        Log.i(TAG, "audio channel done after $bytes bytes")
        return true
    }

    fun close() {
        runCatching { socket?.close() }
    }

    @SuppressLint("MissingPermission")
    private fun connect(device: BluetoothDevice): BluetoothSocket? {
        val s = device.createRfcommSocketToServiceRecord(RECORD_UUID)
        return try {
            s.connect()
            Log.i(TAG, "audio channel connected")
            s
        } catch (e: IOException) {
            Log.w(TAG, "audio channel connect failed: ${e.message}")
            runCatching { s.close() }
            null
        }
    }

    companion object {
        const val TAG = "OpenMemoRecordCh"
        val RECORD_UUID: UUID = UUID.fromString("00002024-0000-1000-8000-00805F9B34FB")
    }
}
