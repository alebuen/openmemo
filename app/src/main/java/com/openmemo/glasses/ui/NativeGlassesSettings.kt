package com.openmemo.glasses.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.unit.sp
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.bluetooth.ConnectionState
import com.openmemo.glasses.bluetooth.GlassesStatus
import com.openmemo.glasses.data.GlassesShortcut
import com.openmemo.glasses.protocol.*
import kotlinx.coroutines.launch

/** Receipt is not a device readback, much less proof of flash persistence. */
internal fun settingReply(reply: DataPackage?): String {
    if (reply == null) return "Not confirmed (no reply)"
    if (reply.bodyFields.isEmpty()) return "Acknowledged by glasses"
    val field = reply.bodyFields.singleOrNull()
    if (field == null || field.type != TlvType.STATUS.code || field.length != 1) return "Not confirmed (unexpected reply)"
    return if (field.asUint8() == 0) "Acknowledged by glasses" else "Rejected by glasses (code ${field.asUint8()})"
}

internal suspend fun changeQuickMenuSlot(
    current: List<Int>, slot: Int, choice: GlassesShortcut, send: suspend (DataPackage) -> DataPackage?
): String {
    val wanted = current.toMutableList().apply { this[slot] = choice.id }
    val ack = send(MemoProtocol.setShortcutsPanel(wanted[0], wanted[1], wanted[2]))
    val status = ack?.bodyFields?.singleOrNull()
    // Refresh even after rejection or timeout. Never retry the write automatically.
    val reported = send(MemoProtocol.queryDeviceStatus())?.reportedShortcutSlots()
    if (status?.type == TlvType.STATUS.code && status.length == 1 && status.asUint8() != 0) return settingReply(ack)
    return when (reported) {
        wanted -> "Slot IDs confirmed by readback"
        null -> "Not confirmed (no slot readback)"
        else -> "Not confirmed (glasses reported different slots)"
    }
}

@Composable
internal fun QuickMenuSettings(app: OpenMemoApp, link: GlassesStatus) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    val slots = link.shortcutSlots
    SectionLabel("Shortcuts panel")
    GroupCard {
        if (slots != null) listOf("Left", "Middle", "Right").forEachIndexed { index, name ->
            if (index > 0) RowDivider()
            ChoiceRow(name, GlassesShortcut.entries.map { it.id }, slots[index], GlassesShortcut::slotLabel, enabled = !busy) { id ->
                val latest = app.transport.status.value.shortcutSlots ?: return@ChoiceRow
                busy = true
                result = "Writing and reading back…"
                scope.launch {
                    result = changeQuickMenuSlot(latest, index, GlassesShortcut.entries.first { it.id == id }) { app.transport.sendAckTracked(it) }
                    busy = false
                }
            }
        } else Text("No slots read from these glasses yet.", color = TextMuted, fontSize = 13.sp)
        TextButton(enabled = !busy && link.state == ConnectionState.CONNECTED, onClick = {
            busy = true
            result = "Reading…"
            scope.launch {
                val reply = app.transport.sendAckTracked(MemoProtocol.queryDeviceStatus())
                result = if (reply?.reportedShortcutSlots() != null) "Read from glasses" else "Not confirmed (no slot readback)"
                busy = false
            }
        }) { Text("Read from glasses") }
        if (result.isNotEmpty()) Text(result, color = TextMuted, fontSize = 12.sp)
    }
}

@Composable
internal fun DashboardSettings(app: OpenMemoApp, connected: Boolean, draft: DashboardLayout) {
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    fun edit(layout: DashboardLayout) {
        result = ""
        app.settingsStore.update { it.copy(dashboardDraft = layout) }
    }
    SectionLabel("Wake dashboard")
    GroupCard {
        Text("Phone draft. Apply replaces the Home card list on the connected glasses. OpenMemo cannot read that list back.",
            color = TextMuted, fontSize = 13.sp)
        ChoiceRow("Wake card", draft.order, draft.selected, { it.label }, enabled = !sending) { edit(draft.copy(selected = it)) }
        val cards = draft.order + DashboardCard.entries.filterNot { it in draft.order }
        cards.forEach { card ->
            RowDivider()
            val index = draft.order.indexOf(card)
            SettingRow(card.label, if (index >= 0) "Position ${index + 1}" else "Hidden") {
                if (index > 0) IconButton(enabled = !sending, onClick = { edit(draft.move(card, -1)) }) {
                    Icon(Icons.Default.ArrowUpward, "Move ${card.label} up")
                }
                if (index in 0 until draft.order.lastIndex) IconButton(enabled = !sending, onClick = { edit(draft.move(card, 1)) }) {
                    Icon(Icons.Default.ArrowDownward, "Move ${card.label} down")
                }
                Switch(checked = index >= 0, enabled = !sending && (if (index >= 0) draft.order.size > 1 else draft.order.size < 4),
                    onCheckedChange = { show -> edit(if (show) draft.show(card) else draft.hide(card)) })
            }
        }
        Button(enabled = connected && !sending, onClick = {
            sending = true
            result = "Sending…"
            scope.launch {
                result = settingReply(app.transport.sendAckTracked(MemoProtocol.setDashboardCards(draft)))
                sending = false
            }
        }) { Text("Apply to glasses") }
        if (!connected || result.isNotEmpty()) Text(if (connected) result else "Connect to apply this draft.", color = TextMuted, fontSize = 12.sp)
    }
}
