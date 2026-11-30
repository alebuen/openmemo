package com.openmemo.glasses.protocol

import com.openmemo.glasses.protocol.DashboardCard.*
import com.openmemo.glasses.ui.settingReply
import org.junit.Assert.*
import org.junit.Test

class DashboardLayoutTests {
    @Test fun selectedCardAndOrderTravelSeparatelyInTheStockPacket() {
        val draft = DashboardLayout(CALENDAR, listOf(NEWS, CALENDAR, STOCKS, NOTIFICATIONS))
        val wire = TlvCodec.encodePackage(MemoProtocol.setDashboardCards(draft), eventId = 1).single()
        val hex = javaClass.getResource("/native-settings/dashboard-frame.hex")!!.readText().trim()
        assertArrayEquals(hex.split(" ").map { it.toInt(16).toByte() }.toByteArray(), wire)
        val selectedNews = MemoProtocol.setDashboardCards(draft.copy(selected = NEWS))
        assertEquals(6, selectedNews.bodyFields.first().asUint8())
        assertEquals("[6,10,4,2]", selectedNews.bodyFields.last().asUtf8())
    }

    @Test fun movingAndHidingCardsKeepsAValidIndependentSelection() {
        val start = DashboardLayout(CALENDAR, listOf(NEWS, CALENDAR, STOCKS, NOTIFICATIONS))
        val moved = start.move(STOCKS, -1)
        assertEquals(listOf(NEWS, STOCKS, CALENDAR, NOTIFICATIONS), moved.order)
        assertEquals(CALENDAR, moved.selected)
        val hidden = moved.hide(CALENDAR)
        assertEquals(NEWS, hidden.selected)
        assertEquals(listOf(NEWS, STOCKS, NOTIFICATIONS, TODO), hidden.show(TODO).order)
        assertEquals(CALENDAR, moved.hide(NEWS).selected)
        val single = DashboardLayout(NEWS, listOf(NEWS))
        assertThrows(IllegalArgumentException::class.java) { single.hide(NEWS) }
        assertThrows(IllegalArgumentException::class.java) { start.show(MEDIA) }
        assertThrows(IllegalArgumentException::class.java) { hidden.show(STOCKS) }
    }

    @Test fun aSavedPhoneDraftRoundTripsWithoutTurningBadInputIntoADeviceWrite() {
        val draft = DashboardLayout(IDEA_NOTES, listOf(NEWS, MEDIA, IDEA_NOTES, TODO))
        assertEquals(draft, DashboardLayout.fromJson(draft.toJson()))
        for (raw in listOf("{}", "not json", """{"selected":99,"order":[99]}""", """{"selected":2,"order":[]}""",
            """{"selected":2,"order":[6]}""", """{"selected":6,"order":[6,6]}""", """{"selected":6,"order":[6,10,4,2,8]}""")) {
            assertTrue(raw, runCatching { DashboardLayout.fromJson(raw) }.isFailure)
        }
    }

    @Test fun dashboardAcknowledgementIsNotEvidenceOfPersistence() {
        for (fields in listOf(emptyList(), listOf(TlvField.status(0)))) {
            assertEquals("Acknowledged by glasses", settingReply(DataPackage(2, 7, fields)))
        }
        assertTrue(settingReply(DataPackage(2, 7, listOf(TlvField.status(2)))).contains("Rejected"))
        assertTrue(settingReply(null).startsWith("Not confirmed"))
        assertTrue(settingReply(DataPackage(2, 7, listOf(TlvField.string("ok")))).startsWith("Not confirmed"))
    }
}
