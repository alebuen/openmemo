package com.openmemo.glasses

import com.openmemo.glasses.ai.AiProtocol
import com.openmemo.glasses.ai.ServiceEvent
import com.openmemo.glasses.ai.VoiceCommand
import com.openmemo.glasses.ai.VoiceCommands
import com.openmemo.glasses.protocol.MemoProtocol
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiServiceAndGlassesTests {

    @Test
    fun parsesTextVoiceAndBothReplies() {
        val both = AiProtocol.parseEvent(JSONObject(
            """{"type":"event","event":"reply","seq":43,"payload":{"replyId":"a-1","requestId":"q-9","final":true,
               "priority":"urgent","display":{"title":"Tomorrow","text":"09:00 Standup"},
               "speech":{"audioUrl":"https://x/a.mp3","transcript":"You have a standup"},"expiresAt":"2026-11-28T19:00:00Z"}}"""
        )) as ServiceEvent.Reply
        assertEquals(43L, both.seq)
        assertEquals("q-9", both.reply.requestId)
        assertTrue(both.reply.urgent)
        assertTrue(both.reply.hasText && both.reply.hasVoice)
        assertEquals("Tomorrow", both.reply.title)
        assertEquals(1795892400000L, both.reply.expiresAtMs)

        val voiceOnly = (AiProtocol.parseEvent(JSONObject(
            """{"type":"event","event":"reply","seq":44,"payload":{"replyId":"a-2","requestId":null,"speech":{"audioUrl":"https://x/b.wav"}}}"""
        )) as ServiceEvent.Reply).reply
        assertFalse(voiceOnly.hasText)
        assertTrue(voiceOnly.hasVoice)
        assertNull(voiceOnly.requestId)

        val textOnly = (AiProtocol.parseEvent(JSONObject(
            """{"type":"event","event":"reply","seq":45,"payload":{"replyId":"a-3","display":{"text":"מחר: 09:00 סטנדאפ"}}}"""
        )) as ServiceEvent.Reply).reply
        assertTrue(textOnly.hasText)
        assertFalse(textOnly.hasVoice)
        assertTrue(textOnly.final)
    }

    @Test
    fun parsesProgressFailureAndSkipsEventsWithoutSeq() {
        val progress = AiProtocol.parseEvent(JSONObject(
            """{"type":"event","event":"request.progress","seq":5,"payload":{"requestId":"q-1","text":"Searching…"}}"""
        )) as ServiceEvent.Progress
        assertEquals("Searching…", progress.text)
        val failed = AiProtocol.parseEvent(JSONObject(
            """{"type":"event","event":"request.failed","seq":6,"payload":{"requestId":"q-1","message":"Calendar unavailable"}}"""
        )) as ServiceEvent.Failed
        assertEquals("Calendar unavailable", failed.message)
        assertNull(AiProtocol.parseEvent(JSONObject("""{"type":"event","event":"pong","payload":{}}""")))
    }

    @Test
    fun buildsRequestAndAckFrames() {
        val req = JSONObject(AiProtocol.request("r-1", "message.send", JSONObject().put("text", "hi")))
        assertEquals("req", req.getString("type"))
        assertEquals("message.send", req.getString("method"))
        assertEquals("hi", req.getJSONObject("params").getString("text"))
        val ack = JSONObject(AiProtocol.ackEvent(42))
        assertEquals("ack", ack.getString("event"))
        assertEquals(42, ack.getJSONObject("payload").getInt("seq"))
        val connect = AiProtocol.connectParams(41, "1.0", "Pixel", "he-IL", "Asia/Jerusalem")
        assertEquals(1, connect.getInt("protocol"))
        assertEquals(41, connect.getInt("lastSeq"))
    }

    @Test
    fun voiceCommandsMatchShortPhrasesOnly() {
        assertEquals(VoiceCommand.START_MEETING, VoiceCommands.match("Record meeting"))
        assertEquals(VoiceCommand.START_MEETING, VoiceCommands.match("הקלט פגישה"))
        assertEquals(VoiceCommand.STOP_MEETING, VoiceCommands.match("stop recording."))
        assertEquals(VoiceCommand.STOP_MEETING, VoiceCommands.match("עצור הקלטה"))
        assertNull(VoiceCommands.match("what's the weather tomorrow"))
        // A question about a recording must go to the AI, not stop anything.
        assertNull(VoiceCommands.match("summarize what we said before I hit stop recording yesterday"))
    }

    @Test
    fun glassesCommandsUseVerifiedIds() {
        val panel = MemoProtocol.setShortcutsPanel(0, 1, 4)
        assertEquals(0x01, panel.serviceId)
        assertEquals(0x37, panel.commandId)
        assertEquals("[0,1,4]", panel.bodyFields[0].asUtf8())
        assertEquals(0x33, MemoProtocol.setHeadUpWake(true).commandId)
        assertEquals(0x10, MemoProtocol.setWearDetection(true).commandId)
    }

    @Test
    fun deviceDisplayCommandsUseOfficialIdsAndRanges() {
        val b = MemoProtocol.setDeviceBrightness(15)
        assertEquals(0x01, b.serviceId)
        assertEquals(0x0E, b.commandId)
        assertEquals(10, b.bodyFields[0].asUint8())
        assertEquals(0x0F, MemoProtocol.setAutoBrightness(true).commandId)
        assertEquals(0x0A, MemoProtocol.setScreenHeight(3).commandId)
        assertEquals(8, MemoProtocol.setScreenDistance(12).bodyFields[0].asUint8())
        assertEquals(5, MemoProtocol.setScreenOnTime(1).bodyFields[0].asUint8())
    }
}
