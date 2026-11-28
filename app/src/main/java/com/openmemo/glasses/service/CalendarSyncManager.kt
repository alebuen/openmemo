package com.openmemo.glasses.service

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.openmemo.glasses.bluetooth.ConnectionState
import com.openmemo.glasses.bluetooth.GlassesTransport
import com.openmemo.glasses.data.SettingsStore
import com.openmemo.glasses.protocol.CalendarEventPayload
import com.openmemo.glasses.protocol.HebrewGlyphEngine
import com.openmemo.glasses.protocol.MemoProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CalendarEventItem(
    val id: Int,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val location: String,
    val isAllDay: Boolean,
    val timeRangeLabel: String
)

data class CalendarSyncState(
    val hasPermission: Boolean = false,
    val events: List<CalendarEventItem> = emptyList(),
    val statusMessage: String = "Not synced yet"
)

/**
 * Reads upcoming Android Calendar events via CalendarContract.Instances and pushes them
 * directly to the MemoMind One dashboard using `0x02 / 0x08` (`pushCalendarEvents`).
 */
class CalendarSyncManager(
    private val context: Context,
    private val settingsStore: SettingsStore,
    private val transport: GlassesTransport
) {
    private val _state = MutableStateFlow(CalendarSyncState(hasPermission = hasCalendarPermission()))
    val state: StateFlow<CalendarSyncState> = _state.asStateFlow()

    private val hmFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dayHmFmt = SimpleDateFormat("EEE HH:mm", Locale.getDefault())

    fun hasCalendarPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    suspend fun refreshLocalEvents(): List<CalendarEventItem> = withContext(Dispatchers.IO) {
        val granted = hasCalendarPermission()
        if (!granted) {
            _state.value = CalendarSyncState(
                hasPermission = false,
                events = emptyList(),
                statusMessage = "Calendar permission needed"
            )
            return@withContext emptyList()
        }

        val now = System.currentTimeMillis()
        val lookaheadHrs = settingsStore.settings.value.calendarLookaheadHours.coerceIn(12, 168)
        val endWindow = now + lookaheadHrs * 3600_000L

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().apply {
            ContentUris.appendId(this, now)
            ContentUris.appendId(this, endWindow)
        }.build()

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS
        )

        val result = mutableListOf<CalendarEventItem>()
        runCatching {
            context.contentResolver.query(
                uri,
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { c ->
                while (c.moveToNext() && result.size < 15) {
                    val attendeeStatus = c.getInt(6)
                    if (attendeeStatus == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    val eventId = (c.getLong(0) and 0x7FFFFFFFL).toInt().coerceAtLeast(1)
                    val title = c.getString(1)?.trim().orEmpty()
                    if (title.isEmpty()) continue
                    val begin = c.getLong(2)
                    val end = c.getLong(3)
                    if (end > 0 && end < now) continue
                    val loc = c.getString(4)?.trim().orEmpty()
                    val allDay = c.getInt(5) == 1
                    val timeLabel = if (allDay) {
                        "All day"
                    } else {
                        val sameDay = (begin - now) < 20 * 3600_000L
                        val startStr = if (sameDay) hmFmt.format(Date(begin)) else dayHmFmt.format(Date(begin))
                        if (end > begin) "$startStr-${hmFmt.format(Date(end))}" else startStr
                    }
                    result.add(CalendarEventItem(eventId, title, begin, end, loc, allDay, timeLabel))
                }
            }
        }.onFailure { err ->
            _state.value = _state.value.copy(
                hasPermission = true,
                statusMessage = "Calendar read error: ${err.message}"
            )
            return@withContext emptyList()
        }

        _state.value = _state.value.copy(
            hasPermission = true,
            events = result,
            statusMessage = "Loaded ${result.size} upcoming events (next ${lookaheadHrs}h)"
        )
        result
    }

    suspend fun syncToGlasses(): Boolean {
        val events = refreshLocalEvents()
        if (!_state.value.hasPermission) return false
        if (transport.status.value.state != ConnectionState.CONNECTED) {
            _state.value = _state.value.copy(
                statusMessage = "${events.size} events ready — connect glasses to sync"
            )
            return false
        }

        val cfg = settingsStore.settings.value
        val allText = events.joinToString("\n") { "${it.title} ${it.location}" }
        transport.ensureGlyphsForText(allText)

        val payloads = events.mapIndexed { idx, ev ->
            val shapedTitle = HebrewGlyphEngine.shapeForGlasses(ev.title, cfg.visualRtlOrder)
            val rawSub = listOf(ev.timeRangeLabel, ev.location).filter { it.isNotBlank() }.joinToString(" | ")
            val shapedSub = HebrewGlyphEngine.shapeForGlasses(rawSub, cfg.visualRtlOrder)
            CalendarEventPayload(
                id = idx + 1,
                title = shapedTitle,
                startEpochSec = ev.startMs / 1000L,
                subtitle = shapedSub
            )
        }

        val resp = transport.sendAckTracked(MemoProtocol.pushCalendarEvents(payloads), waitAck = true, timeoutMs = 2000L)
        val ok = resp != null
        val stamp = hmFmt.format(Date())
        _state.value = _state.value.copy(
            statusMessage = if (ok) {
                "Synced ${events.size} calendar events at $stamp"
            } else {
                "Sent ${events.size} events at $stamp (no ACK)"
            }
        )
        return ok
    }
}
