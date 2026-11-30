package com.openmemo.glasses.service

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat

/** A calendar event of one day, with the people invited (names, or emails when there is no name). */
data class DayEvent(val key: String, val title: String, val startMs: Long, val endMs: Long, val people: List<String>)

/** Reads one day's events from the Android calendar, for the My day timeline. */
object DayCalendar {
    fun events(context: Context, dayStartMs: Long, dayEndMs: Long): List<DayEvent> {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .also { ContentUris.appendId(it, dayStartMs); ContentUris.appendId(it, dayEndMs) }.build()
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.SELF_ATTENDEE_STATUS
        )
        val events = mutableListOf<DayEvent>()
        context.contentResolver.query(uri, projection, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
            while (c.moveToNext()) {
                if (c.getInt(4) == 1) continue // all-day events aren't moments of the day
                if (c.getInt(5) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                val eventId = c.getLong(0)
                val title = c.getString(1)?.trim().orEmpty().ifEmpty { "(no title)" }
                events += DayEvent("cal-$eventId-${c.getLong(2)}", title, c.getLong(2), c.getLong(3), attendees(context, eventId))
            }
        }
        return events
    }

    private fun attendees(context: Context, eventId: Long): List<String> {
        val projection = arrayOf(CalendarContract.Attendees.ATTENDEE_NAME, CalendarContract.Attendees.ATTENDEE_EMAIL)
        val people = mutableListOf<String>()
        context.contentResolver.query(
            CalendarContract.Attendees.CONTENT_URI, projection,
            "${CalendarContract.Attendees.EVENT_ID} = ?", arrayOf(eventId.toString()), null
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0)?.trim().orEmpty().ifEmpty { c.getString(1)?.trim().orEmpty() }
                if (name.isNotEmpty()) people += name
            }
        }
        return people.distinct()
    }
}
