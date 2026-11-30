package com.openmemo.glasses.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.openmemo.glasses.OpenMemoApp
import com.openmemo.glasses.bluetooth.GlassesTransport
import com.openmemo.glasses.protocol.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.robolectric.util.ReflectionHelpers
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import com.openmemo.glasses.data.SettingsStore
import com.openmemo.glasses.protocol.DashboardCard.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [ShadowEncryptedPreferences::class, ShadowMasterKeyBuilder::class],
    instrumentedPackages = ["androidx.security.crypto"])
class NativeSettingsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun editAnOfflineDraftWithoutSendingAndKeepItAcrossSettingsReload() {
        val app = ApplicationProvider.getApplicationContext<OpenMemoApp>()
        compose.setContent { OpenMemoTheme { SettingsPageScreen(app, SettingsPage.GLASSES, {}, {}) } }
        compose.onNodeWithText("Read from glasses").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Wake card").performScrollTo().performClick()
        compose.onNode(hasText("Calendar") and hasClickAction()).performClick()
        repeat(3) { compose.onNodeWithContentDescription("Move News up").performScrollTo().performClick() }
        compose.onNodeWithText("Apply to glasses").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle {
            val saved = SettingsStore(app).settings.value.dashboardDraft
            assertEquals(CALENDAR, saved.selected)
            assertEquals(listOf(NEWS, NOTIFICATIONS, CALENDAR, STOCKS), saved.order)
            assertTrue(app.transport.packetLogs.value.none { it.direction == "TX" })
        }
    }

    @Test fun quickMenuWaitsForDataAfterReceiptsAndDropsStaleSlotsOnAWrite() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<OpenMemoApp>()
        val transport = GlassesTransport(app, SettingsStore(app))
        val input = PipedInputStream(4096)
        val received = mutableListOf<Int>()
        val fixture = javaClass.getResource("/native-settings/stock-status.json")!!.readText()
        var slots = "[1,4,3]"
        PipedOutputStream(input).use { peer ->
            val output = object : OutputStream() {
                override fun write(b: Int) = error("Expected a complete frame")
                override fun write(bytes: ByteArray) {
                    val frame = requireNotNull(TlvCodec.parseFrame(bytes))
                    received += frame.commandId
                    fun reply(vararg fields: TlvField) {
                        val pkg = DataPackage(1, frame.commandId, fields.toList())
                        TlvCodec.encodePackage(pkg, frame.eventId, mtu = 512).forEach(peer::write)
                    }
                    when (frame.commandId) {
                        0x06 -> {
                            reply() // Transport receipt, then STATUS 0, then the actual settings.
                            reply(TlvField.status(0))
                            reply(TlvField.string(fixture.replace("[1,4,3]", slots)))
                        }
                        0x37 -> { slots = TlvCodec.decodeTlvBody(frame.bodySlice).single().asUtf8(); reply(TlvField.status(0)) }
                        else -> error("Unexpected settings request")
                    }
                }
            }
            ReflectionHelpers.setField(transport, "input", input)
            ReflectionHelpers.setField(transport, "output", output)
            ReflectionHelpers.callInstanceMethod<Unit>(transport, "startReaderLoop")
            val query = MemoProtocol.queryDeviceStatus()
            assertEquals(listOf(1,4,3), transport.sendAckTracked(query)?.reportedShortcutSlots())
            assertEquals(listOf(1,4,3), transport.status.value.shortcutSlots)
            transport.sendAckTracked(MemoProtocol.setShortcutsPanel(6,4,3))
            assertNull(transport.status.value.shortcutSlots)
            assertEquals(listOf(6,4,3), transport.sendAckTracked(query)?.reportedShortcutSlots())
            assertEquals(listOf(6,4,3), transport.status.value.shortcutSlots)
            assertEquals(listOf(0x06,0x37,0x06), received)
        }
    }
}
