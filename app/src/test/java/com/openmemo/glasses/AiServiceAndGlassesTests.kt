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

class SpeechToTextTests {
    private val wav = com.openmemo.glasses.ai.GlassesMicRecorder.toWav(ByteArray(3200))

    @org.junit.Test
    fun customUrlAcceptsBaseOrFullEndpoint() {
        org.junit.Assert.assertEquals("https://h:8448/v1/audio/transcriptions", com.openmemo.glasses.ai.CloudSpeechToText.transcriptionsUrl("https://h:8448/"))
        org.junit.Assert.assertEquals("https://h/x/audio/transcriptions", com.openmemo.glasses.ai.CloudSpeechToText.transcriptionsUrl("https://h/x/audio/transcriptions"))
    }

    @org.junit.Test
    fun providersUseTheirOwnEndpointAndAuth() {
        val eleven = com.openmemo.glasses.ai.CloudSpeechToText.buildRequest(com.openmemo.glasses.data.SpeechProvider.ELEVENLABS, "", "k", "en-US", wav)
        org.junit.Assert.assertEquals("https://api.elevenlabs.io/v1/speech-to-text", eleven.url.toString())
        org.junit.Assert.assertEquals("k", eleven.header("xi-api-key"))
        val openai = com.openmemo.glasses.ai.CloudSpeechToText.buildRequest(com.openmemo.glasses.data.SpeechProvider.OPENAI, "", "k", "en-US", wav)
        org.junit.Assert.assertEquals("Bearer k", openai.header("Authorization"))
        val custom = com.openmemo.glasses.ai.CloudSpeechToText.buildRequest(com.openmemo.glasses.data.SpeechProvider.CUSTOM, "https://h:8448", "", "auto", wav)
        org.junit.Assert.assertNull(custom.header("Authorization"))
    }

    @org.junit.Test
    fun wavHeaderDescribes16kMono() {
        org.junit.Assert.assertEquals(44 + 3200, wav.size)
        org.junit.Assert.assertEquals("RIFF", String(wav, 0, 4))
        org.junit.Assert.assertEquals(16000, java.nio.ByteBuffer.wrap(wav, 24, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int)
    }

    @org.junit.Test
    fun endOfSpeechStopsAfterPauseOrSilenceOrMax() {
        val d = com.openmemo.glasses.ai.EndOfSpeechDetector()
        repeat(25) { org.junit.Assert.assertFalse(d.onFrame(2000.0)) } // 0.5 s of speech
        repeat(59) { org.junit.Assert.assertFalse(d.onFrame(100.0)) }
        org.junit.Assert.assertTrue(d.onFrame(100.0)) // 1.2 s pause
        val silent = com.openmemo.glasses.ai.EndOfSpeechDetector()
        org.junit.Assert.assertEquals(250, (1..300).first { silent.onFrame(0.0) }) // 5 s with no speech
        val talker = com.openmemo.glasses.ai.EndOfSpeechDetector()
        org.junit.Assert.assertEquals(500, (1..600).first { talker.onFrame(5000.0) }) // 10 s cap
    }
}

class CommandExamplesTest {
    private val examples = listOf("next song" to floatArrayOf(1f, 0f), "pause music" to floatArrayOf(0f, 1f))

    @org.junit.Test
    fun musicAndMeetingPhrasesMatchWithoutClashing() {
        val vc = com.openmemo.glasses.ai.VoiceCommands
        org.junit.Assert.assertEquals(com.openmemo.glasses.ai.VoiceCommand.NEXT_SONG, vc.match("נקסט נקסט"))
        org.junit.Assert.assertEquals(com.openmemo.glasses.ai.VoiceCommand.PAUSE_MUSIC, vc.match("stop"))
        org.junit.Assert.assertEquals(com.openmemo.glasses.ai.VoiceCommand.STOP_MEETING, vc.match("stop recording"))
        org.junit.Assert.assertNull(vc.match("what's next week"))
    }

    @org.junit.Test
    fun picksTheClosestCommandAboveTheThreshold() {
        org.junit.Assert.assertEquals("next song", com.openmemo.glasses.ai.CommandExamples.nearest(floatArrayOf(0.9f, 0.2f), examples))
    }

    @org.junit.Test
    fun returnsNullWhenNothingIsCloseEnough() {
        org.junit.Assert.assertNull(com.openmemo.glasses.ai.CommandExamples.nearest(floatArrayOf(1f, 1f), examples))
    }

    @org.junit.Test
    fun everyCanonicalPhraseMatchesItsOwnCommand() {
        com.openmemo.glasses.ai.VoiceCommand.entries.forEach {
            org.junit.Assert.assertEquals(it, com.openmemo.glasses.ai.VoiceCommands.match(it.canonical))
        }
    }

    @org.junit.Test
    fun modelDecidesBetweenCommandAndAi() {
        val vc = com.openmemo.glasses.ai.VoiceCommands
        val next = com.openmemo.glasses.ai.VoiceCommand.NEXT_SONG
        val asked = mutableListOf<String>()
        val model = { text: String -> asked.add(text); if (text.startsWith("I don't like")) next else null }

        // A bare command phrase runs without the model, in both languages.
        org.junit.Assert.assertEquals(next, vc.decide("Next!", model))
        org.junit.Assert.assertEquals(next, vc.decide("נקסט נקסט", model))
        org.junit.Assert.assertTrue(asked.isEmpty())

        org.junit.Assert.assertEquals(next, vc.decide("I don't like this song", model))
        // The model's "not a command" is final, although the phrases would have matched "stop recording".
        val question = "why did it stop recording"
        org.junit.Assert.assertNotNull(vc.match(question))
        org.junit.Assert.assertNull(vc.decide(question, model))
        // Without a model the phrases decide.
        org.junit.Assert.assertNotNull(vc.decide(question, null))
    }
}

class TranscriptionTests {
    @org.junit.Test
    fun stereo48kBecomesMono16k() {
        val frames = 4800 // 0.1 s at 48 kHz
        val stereo = ShortArray(frames * 2) { i -> if (i % 2 == 0) 16384 else 0 }
        val out = com.openmemo.glasses.transcription.AudioDecoder.toMono16k(stereo, 2, 48_000)
        org.junit.Assert.assertEquals(1600, out.size)
        org.junit.Assert.assertEquals(0.25f, out[100], 0.001f)
    }

    @org.junit.Test
    fun recordingsAreSentWithTheirOwnFileNameAndType() {
        val req = com.openmemo.glasses.ai.CloudSpeechToText.buildRequest(
            com.openmemo.glasses.data.SpeechProvider.OPENAI, "", "k", "he", ByteArray(10),
            fileName = "part001.m4a", mime = "audio/mp4", openAiModel = "gpt-4o-transcribe"
        )
        val buf = okio.Buffer().also { req.body!!.writeTo(it) }.readUtf8()
        org.junit.Assert.assertTrue(buf.contains("filename=\"part001.m4a\""))
        org.junit.Assert.assertTrue(buf.contains("gpt-4o-transcribe"))
        org.junit.Assert.assertTrue(buf.contains("audio/mp4"))
    }
}
