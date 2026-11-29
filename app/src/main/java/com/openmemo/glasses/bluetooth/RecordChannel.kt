package com.openmemo.glasses.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import java.io.IOException
import java.util.UUID

/**
 * One of the glasses' extra RFCOMM data channels (docs/LONG_RECORDING.md, docs/OFFLINE_AND_CALLS.md):
 * [LIVE_AUDIO] (0x2024) streams long-recording and call audio while recording; [STORED_RECORDINGS]
 * (0x2026) carries recordings the glasses stored while the phone wasn't collecting them.
 */
class RecordChannel(private val context: Context, private val uuid: UUID) {
    @Volatile
    private var socket: BluetoothSocket? = null

    val isOpen: Boolean get() = socket != null

    /**
     * Connects and blocks, passing raw bytes to [onData] until the channel closes (glasses gone, or
     * [close]). [onConnected] runs once the channel is open. Returns false if it could not connect.
     */
    @SuppressLint("MissingPermission")
    fun run(address: String, onConnected: () -> Unit, onData: (ByteArray, Int) -> Unit): Boolean {
        val device = context.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(address)
        val s = device.createRfcommSocketToServiceRecord(uuid)
        try {
            s.connect()
        } catch (e: IOException) {
            Log.w(TAG, "${name()} connect failed: ${e.message}")
            runCatching { s.close() }
            return false
        }
        socket = s
        Log.i(TAG, "${name()} connected")
        onConnected()
        val buf = ByteArray(8192)
        var bytes = 0L
        try {
            while (true) {
                val n = s.inputStream.read(buf)
                if (n < 0) break
                bytes += n
                onData(buf, n)
            }
        } catch (e: IOException) {
            Log.i(TAG, "${name()} closed: ${e.message}")
        } finally {
            socket = null
            runCatching { s.close() }
        }
        Log.i(TAG, "${name()} done after $bytes bytes")
        return true
    }

    fun close() {
        runCatching { socket?.close() }
    }

    private fun name() = if (uuid == LIVE_AUDIO) "audio channel" else "stored-recordings channel"

    companion object {
        const val TAG = "OpenMemoRecordCh"
        val LIVE_AUDIO: UUID = UUID.fromString("00002024-0000-1000-8000-00805F9B34FB")
        val STORED_RECORDINGS: UUID = UUID.fromString("00002026-0000-1000-8000-00805F9B34FB")
    }
}
