package com.openmemo.glasses.ui

import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.protocol.DataPackage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Sends device-level display commands while a slider moves. The glasses apply each value immediately,
 * which is the live preview. Throttled so dragging doesn't flood the Bluetooth link; the last value always goes out.
 */
class DeviceDisplayControl(private val app: OpenMemoApp, private val scope: CoroutineScope) {
    private val latest = LinkedHashMap<Int, DataPackage>()
    private var sender: Job? = null

    fun send(pkg: DataPackage) {
        synchronized(latest) { latest[pkg.commandId] = pkg }
        app.transport.lastDisplayEditMs = System.currentTimeMillis()
        if (sender?.isActive != true) sender = scope.launch { drain() }
    }

    private suspend fun drain() {
        while (true) {
            val batch = synchronized(latest) { latest.values.toList().also { latest.clear() } }
            if (batch.isEmpty()) return
            batch.forEach { app.transport.sendAckTracked(it, waitAck = false) }
            delay(THROTTLE_MS)
        }
    }

    private companion object {
        const val THROTTLE_MS = 120L
    }
}
