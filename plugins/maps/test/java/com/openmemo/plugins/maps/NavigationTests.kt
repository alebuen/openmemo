package com.openmemo.plugins.maps

import com.openmemo.glasses.protocol.MemoProtocol
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class NavigationTests {
    private fun at(hour: Int, minute: Int) = Calendar.getInstance().apply {
        set(2026, Calendar.NOVEMBER, 28, hour, minute, 0); set(Calendar.MILLISECOND, 0)
    }

    @Test
    fun parsesRealGoogleMapsNotification() {
        // Captured from Google Maps on the Pixel 9a (2026-11-28)
        val hud = MapsNavigationParser.parse(
            title = "Exit the parking lot toward ‫רחוב האנפה‬‎",
            subText = "Arrive 4:18 pm", shortCriticalText = "", progress = 0, progressMax = 84612,
            now = at(15, 0)
        )
        assertEquals(1, hud.picId)
        assertEquals("84.6km", hud.remainingDistance)
        assertEquals(100, hud.remainingPercent)
        assertEquals("78min", hud.remainingTime)
        assertEquals("Exit the parking lot toward רחוב האנפה", hud.instruction)
    }

    @Test
    fun mapsManeuversAndArrivalTimes() {
        assertEquals(2, MapsNavigationParser.maneuverId("Turn left onto Herzl St"))
        assertEquals(15, MapsNavigationParser.maneuverId("פנה ימינה לרחוב דיזנגוף"))
        assertEquals(19, MapsNavigationParser.maneuverId("Slight right toward Route 2"))
        assertEquals(30, MapsNavigationParser.maneuverId("Keep right at the fork"))
        assertEquals(32, MapsNavigationParser.maneuverId("Make a U-turn"))
        assertEquals(46, MapsNavigationParser.maneuverId("Arrive at Dizengoff Center"))
        assertEquals(10, MapsNavigationParser.minutesUntil("הגעה ב-16:18", at(16, 8)))
        // Arrival time already passed today = tomorrow
        assertEquals(24 * 60 - 10, MapsNavigationParser.minutesUntil("Arrive 4:00 pm", at(16, 10)))
        assertEquals("350m", MapsNavigationParser.formatDistance(350))
        assertEquals("1.2km", MapsNavigationParser.formatDistance(1200))
    }

    @Test
    fun buildsOfficialNavigationPackets() {
        assertEquals(0x06, MemoProtocol.naviStart().serviceId)
        assertEquals("[0,1,216,0,168,102,0,176,600,160,1]", MemoProtocol.naviStart().bodyFields[0].asUtf8())
        val state = MemoProtocol.naviState(2, "120m", 63, "2.4km", "9min", "Herzl St", iconChanged = true)
        assertEquals(0x06, state.commandId)
        val json = JSONObject(state.bodyFields[0].asUtf8())
        assertEquals(2, json.getInt("id"))
        assertEquals("120m", json.getString("dtn"))
        assertEquals(1, json.getInt("ik"))
        assertEquals(3, json.getInt("type"))
        assertEquals(0x02, MemoProtocol.naviStop().commandId)
    }

    @Test
    fun navImagesEncodeAndLz4RoundTrip() {
        val w = com.openmemo.plugins.maps.NaviBitmapEncoder.SMALL_W
        val h = com.openmemo.plugins.maps.NaviBitmapEncoder.SMALL_H
        // Green levels: pure green = 15, black = 0, mid grey (0x88) = 8; a stripe pattern plus noise
        val px = IntArray(w * h) { i -> if ((i / 7) % 3 == 0) 0xFF00FF00.toInt() else if (i % 11 == 0) 0xFF888888.toInt() else 0xFF000000.toInt() }
        val packed = com.openmemo.plugins.maps.NaviBitmapEncoder.pack4bit(px)
        assertEquals(w * h / 2, packed.size)
        assertEquals(0xFF, packed[0].toInt() and 0xFF) // pixels 0 and 1 are both pure green (15)
        val compressed = com.openmemo.plugins.maps.Lz4Block.compress(packed)
        val decoded = com.openmemo.glasses.service.GlassesScreenshotManager.decodeLz4Block(compressed, 0, compressed.size, packed.size)
        org.junit.Assert.assertArrayEquals(packed, decoded)
        org.junit.Assert.assertTrue(compressed.size < packed.size)
    }

    @Test
    fun extractsRoadNameForGlassesEnterLabel() {
        assertEquals("Herzl St", MapsNavigationParser.roadName("Turn left onto Herzl St"))
        assertEquals("רחוב דיזנגוף", MapsNavigationParser.roadName("פנה שמאלה לרחוב דיזנגוף"))
        assertEquals("Make a U-turn", MapsNavigationParser.roadName("Make a U-turn"))
    }
}
