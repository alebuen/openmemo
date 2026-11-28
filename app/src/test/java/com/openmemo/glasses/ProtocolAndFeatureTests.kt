package com.openmemo.glasses.protocol

import com.openmemo.glasses.ai.TeleprompterVoiceFollower
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolAndFeatureTests {

    @Test
    fun mainChannelProbe_matchesExactWireBytesFromLibapp() {
        // Verified from the official MemoMind app: 0x01/0x01 empty TLV, eventId=1 -> FA 00 00 09 01 01 01 01 06
        val frames = TlvCodec.encodePackage(MemoProtocol.mainChannelProbe(), eventId = 1)
        assertEquals(1, frames.size)
        val expected = byteArrayOf(
            0xFA.toByte(), 0x00, 0x00, 0x09,
            0x01, 0x01, 0x01,
            0x01, 0x06
        )
        assertArrayEquals(expected, frames[0])

        val parsed = TlvCodec.parseFrame(frames[0])
        assertNotNull(parsed)
        assertEquals(0xFA, parsed!!.header)
        assertEquals(9, parsed.pkgLength)
        assertEquals(1, parsed.eventId)
        assertEquals(0x01, parsed.serviceId)
        assertEquals(0x01, parsed.commandId)
        assertTrue(parsed.isAckOnly)
    }

    @Test
    fun multiChunkEncodingAndStreamReassembly_roundTripsCleanly() {
        val largePayload = "A".repeat(1500) // forces 3 chunks at default 642B slice
        val pkg = DataPackage(
            serviceId = MemoProtocol.SVC_TELEPROMPTER,
            commandId = 0x05,
            bodyFields = listOf(TlvField.int8(2), TlvField.string(largePayload))
        )
        val frames = TlvCodec.encodePackage(pkg, eventId = 7)
        assertEquals(3, frames.size)
        assertEquals(0xFA, frames[0][0].toInt() and 0xFF)
        assertEquals(0x01, frames[1][0].toInt() and 0xFF)
        assertEquals(0x02, frames[2][0].toInt() and 0xFF)

        val assembler = PacketStreamAssembler(maxSingleFrameBytes = TlvCodec.DEFAULT_MTU)
        var assembled: DataPackage? = null
        for (f in frames) {
            val events = assembler.feed(f)
            events.forEach { if (it.fullPackage != null) assembled = it.fullPackage }
        }
        assertNotNull(assembled)
        assertEquals(MemoProtocol.SVC_TELEPROMPTER, assembled!!.serviceId)
        assertEquals(0x05, assembled!!.commandId)
        assertEquals(2, assembled!!.bodyFields.size)
        assertEquals(2, assembled!!.bodyFields[0].asUint8())
        assertEquals(largePayload, assembled!!.bodyFields[1].asUtf8())
    }

    @Test
    fun notificationPacket_matchesLibappSchema() {
        val pkg = MemoProtocol.sendNotification(
            id = 42,
            appName = "WhatsApp",
            title = "Dana",
            content = "שלום!",
            packageName = "com.whatsapp",
            timestampSeconds = 1700000000L
        )
        assertEquals(0x05, pkg.serviceId)
        assertEquals(0x01, pkg.commandId)
        assertEquals(2, pkg.bodyFields.size)
        assertEquals(TlvType.INT8.code, pkg.bodyFields[0].type)
        assertEquals(1, pkg.bodyFields[0].asUint8())
        assertEquals(TlvType.JSON.code, pkg.bodyFields[1].type)
        val json = pkg.bodyFields[1].asUtf8()
        assertTrue(json.contains("\"ti\":\"Dana\""))
        assertTrue(json.contains("\"pkg_name\":\"com.whatsapp\""))
        assertTrue(json.contains("\"c\":\"שלום!\""))
    }

    @Test
    fun hebrewBidiVisualShaping_reordersHebrewWhileKeepingEnglishLtr() {
        val shaped = HebrewGlyphEngine.shapeForGlasses("שלום", enableVisualRtl = true)
        assertEquals("םולש", shaped)

        val mixed = HebrewGlyphEngine.shapeForGlasses("שלום 123", enableVisualRtl = true)
        assertTrue(mixed.contains("123"))
        assertTrue(mixed.contains("םולש"))

        // Plain English stays untouched
        assertEquals("Hello World", HebrewGlyphEngine.shapeForGlasses("Hello World", enableVisualRtl = true))
    }

    @Test
    fun packAlpha1bpp_matchesLiblvFontContinuousBitPackingAndBufferSize() {
        // 9x2 glyph: stride = (9+7)/8 = 2, buffer = 2*2 = 4 bytes, bits packed continuously across rows!
        // Row 0: 111000000 (9 bits), Row 1: 111000000 (9 bits) -> total 18 bits:
        // byte 0 = 11100000 (0xE0), byte 1 = 01110000 (0x70), byte 2 = 00000000 (0x00), byte 3 = 0x00
        val alphas = intArrayOf(
            255, 255, 255, 0, 0, 0, 0, 0, 0,
            255, 255, 255, 0, 0, 0, 0, 0, 0
        )
        val packed = HebrewGlyphEngine.packAlpha1bpp(alphas, width = 9, height = 2)
        assertEquals(4, packed.size)
        assertEquals(0xE0.toByte(), packed[0])
        assertEquals(0x70.toByte(), packed[1])
        assertEquals(0x00.toByte(), packed[2])
        assertEquals(0x00.toByte(), packed[3])
    }

    @Test
    fun voiceAiAndCalendarPackets_matchLibappWireSpec() {
        val closePkg = MemoProtocol.voiceAiClose()
        assertEquals(0x0C, closePkg.serviceId)
        assertEquals(0x28, closePkg.commandId)
        assertTrue(closePkg.bodyFields.isEmpty())

        val answerPkg = MemoProtocol.voiceAiShowAnswer("Done", isFinal = true, messageId = 7)
        assertEquals(0x0C, answerPkg.serviceId)
        assertEquals(0x27, answerPkg.commandId)
        assertEquals(3, answerPkg.bodyFields.size)
        assertEquals(TlvType.INT32.code, answerPkg.bodyFields[0].type)
        assertEquals(TlvType.INT8.code, answerPkg.bodyFields[1].type)
        assertEquals(1, answerPkg.bodyFields[1].asUint8())
        assertEquals("Done", answerPkg.bodyFields[2].asUtf8())

        val calPkg = MemoProtocol.pushCalendarEvents(
            listOf(CalendarEventPayload(1, "Standup", 1732788000L, "10:00-10:30"))
        )
        assertEquals(0x02, calPkg.serviceId)
        assertEquals(0x08, calPkg.commandId)
        assertEquals(10, calPkg.bodyFields[0].asUint8())
        assertTrue(calPkg.bodyFields[1].asUtf8().contains("\"ti\":\"Standup\""))


        val clearAllPkg = MemoProtocol.clearAllNotifications()
        assertEquals(0x02, clearAllPkg.serviceId)
        assertEquals(0x08, clearAllPkg.commandId)
        assertEquals(2, clearAllPkg.bodyFields[0].asUint8())
        assertEquals("[]", clearAllPkg.bodyFields[1].asUtf8())

        val teleStart = MemoProtocol.teleprompterStart(fontSize = 28, lineSpace = 6, mode = 1, scrollSpeed = 50, brightness = 80, position = 50)
        assertEquals(0x04, teleStart.serviceId)
        assertEquals(0x01, teleStart.commandId)
        assertEquals("[2, 2, 1, 3, 80, 50, 1, 2]", teleStart.bodyFields[0].asUtf8())

        val telePage = MemoProtocol.teleprompterSendPage(1, listOf("> [D/F# *...] G:4", "I see bad"))
        assertEquals(0x04, telePage.serviceId)
        assertEquals(0x05, telePage.commandId)
        assertEquals(1, telePage.bodyFields[0].asUint8())
        // Slashes must NOT be escaped as \/
        assertEquals("[\"> [D/F# *...] G:4\\nI see bad\"]", telePage.bodyFields[1].asUtf8())

        val teleResume = MemoProtocol.teleprompterResume()
        assertEquals(0x04, teleResume.serviceId)
        assertEquals(0x0B, teleResume.commandId)
        assertTrue(teleResume.bodyFields.isEmpty())

        val telePause = MemoProtocol.teleprompterPause()
        assertEquals(0x04, telePause.serviceId)
        assertEquals(0x0A, telePause.commandId)
        assertTrue(telePause.bodyFields.isEmpty())

        val snapReq = MemoProtocol.requestGlassesScreenshot()
        assertEquals(0x01, snapReq.serviceId)
        assertEquals(0x65, snapReq.commandId)
        assertTrue(snapReq.bodyFields.isEmpty())
    }

    @Test
    fun teleprompterVoiceFollower_cleansControlCharsAndAdvancesForward() {
        assertEquals("", TeleprompterVoiceFollower.cleanSpeechText(" - "))
        assertEquals("hello world", TeleprompterVoiceFollower.cleanSpeechText("\u200fhello world"))

        val scriptEn = TeleprompterVoiceFollower.tokenize("Welcome to OpenMemo your smart glasses are now completely free")
        val nextEn = TeleprompterVoiceFollower.matchForwardWordIndex(scriptEn, 0, TeleprompterVoiceFollower.tokenize("smart glasses"))
        assertEquals(5, nextEn)

        val scriptHe = TeleprompterVoiceFollower.tokenize("שלום וברוכים הבאים למשקפיים החכמים שלנו")
        val nextHe = TeleprompterVoiceFollower.matchForwardWordIndex(scriptHe, 0, TeleprompterVoiceFollower.tokenize("הבאים למשקפיים"))
        assertEquals(3, nextHe)

        // Format control chars like U+200F must not be queued for glyph upload
        HebrewGlyphEngine.clearUploadedCache()
        assertTrue(HebrewGlyphEngine.missingGlyphCodepoints("\u200fhello").isEmpty())
    }

    @Test
    fun glassesScreenshotManager_decodesLz4LiteralAndMatchBlock() {
        // LZ4 block: token=0x40 (4 literals "ABCD", matchLen=4), offset=4 (copies "ABCD") -> "ABCDABCD"
        val lz4 = byteArrayOf(0x40, 'A'.code.toByte(), 'B'.code.toByte(), 'C'.code.toByte(), 'D'.code.toByte(), 0x04, 0x00)
        val decoded = com.openmemo.glasses.service.GlassesScreenshotManager.decodeLz4Block(lz4, 0, lz4.size, 8)
        assertEquals("ABCDABCD", String(decoded, Charsets.US_ASCII))
    }

    @Test
    fun playServicesNotifications_neverReachGlasses() {
        // Google Play Protect must be blocked from spamming glasses
        assertTrue("com.google.android.gms" in com.openmemo.glasses.service.MemoNotificationListener.IGNORED_SYSTEM_PACKAGES)
    }
}
