package com.openmemo.glasses

import com.openmemo.glasses.ai.DirectAi
import com.openmemo.glasses.ai.ReplySpeaker
import com.openmemo.glasses.ai.VoiceCommand
import com.openmemo.glasses.ai.VoiceCommands
import com.openmemo.glasses.service.PhoneAssistant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpanishVoiceCommandsTest {
    @Test
    fun spanishPhrasesAreCommands() {
        assertEquals(VoiceCommand.START_MEETING, VoiceCommands.match("Graba la reunión"))
        assertEquals(VoiceCommand.START_MEETING, VoiceCommands.match("empieza a grabar"))
        assertEquals(VoiceCommand.STOP_MEETING, VoiceCommands.match("Deja de grabar."))
        assertEquals(VoiceCommand.NEXT_SONG, VoiceCommands.match("siguiente"))
        assertEquals(VoiceCommand.PREVIOUS_SONG, VoiceCommands.match("canción anterior"))
        assertEquals(VoiceCommand.PAUSE_MUSIC, VoiceCommands.match("pausa"))
        assertEquals(VoiceCommand.PLAY_MUSIC, VoiceCommands.match("pon música"))
    }

    @Test
    fun spanishQuestionsGoToTheAi() {
        assertNull(VoiceCommands.match("qué clima hace mañana"))
        assertNull(VoiceCommands.match("cuánto es 15 por ciento de 480"))
    }

    @Test
    fun sayingGeminiOpensThePhoneAssistant() {
        assertTrue(PhoneAssistant.isWakePhrase("Gemini"))
        assertTrue(PhoneAssistant.isWakePhrase("Gemini, manda un WhatsApp a Majo"))
        assertTrue(PhoneAssistant.isWakePhrase("ok Google"))
        assertFalse(PhoneAssistant.isWakePhrase("qué es gemini"))
    }
}

class RecordingsAiTest {
    @Test
    fun geminiTranscriptionRequestCarriesTheAudioAndTheKeyInAHeader() {
        val req = com.openmemo.glasses.ai.CloudSpeechToText.buildRequest(
            com.openmemo.glasses.data.SpeechProvider.GEMINI, "", "k", "auto", byteArrayOf(1, 2, 3), fileName = "a.ogg", mime = "audio/ogg"
        )
        assertEquals("generativelanguage.googleapis.com", req.url.host)
        assertTrue(req.url.encodedPath.endsWith(":generateContent"))
        assertNull(req.url.queryParameter("key"))
        assertEquals("k", req.header("x-goog-api-key"))
        val body = okio.Buffer().also { req.body!!.writeTo(it) }.readUtf8()
        val part = JSONObject(body).getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(1).getJSONObject("inline_data")
        assertEquals("audio/ogg", part.getString("mime_type"))
        assertEquals("AQID", part.getString("data"))
        assertTrue(com.openmemo.glasses.ai.CloudSpeechToText.geminiPrompt("").contains("Spanish"))
    }

    @Test
    fun summariesUseClaudeWhenTheKeyIsAClaudeKey() {
        assertTrue(com.openmemo.glasses.ai.DayAssistant.isClaudeKey("sk-ant-usr-abc"))
        assertFalse(com.openmemo.glasses.ai.DayAssistant.isClaudeKey("sk-proj-abc"))
        assertEquals("{\"a\":1}", com.openmemo.glasses.ai.DayAssistant.jsonObjectIn("Here it is:\n```json\n{\"a\":1}\n```"))
        assertEquals("no json", com.openmemo.glasses.ai.DayAssistant.jsonObjectIn("no json"))
    }
}

class CallMemoryTest {
    @Test
    fun sameContactWhateverTheSpelling() {
        assertEquals(com.openmemo.glasses.ai.CallMemory.keyOf("José  Pérez"), com.openmemo.glasses.ai.CallMemory.keyOf("jose perez"))
        assertEquals("5547133605", com.openmemo.glasses.ai.CallMemory.keyOf("+52 55 4713 3605"))
    }

    @Test
    fun callNotesAreReadFromTheAiAnswer() {
        val notes = com.openmemo.glasses.ai.DayAssistant.parseCallNotes(
            "```json\n{\"summary\":\"Quedaron de verse el jueves.\",\"pending\":[\"Mandar cotización\",\" \",\"Confirmar hora\"]}\n```"
        )
        assertEquals("Quedaron de verse el jueves.", notes.summary)
        assertEquals(listOf("Mandar cotización", "Confirmar hora"), notes.pending)
        val lens = com.openmemo.glasses.ai.CallMemory.lensText(com.openmemo.glasses.ai.CallContact("Ana", 0L, "", notes.pending))
        assertEquals("• Mandar cotización\n• Confirmar hora", lens)
    }
}

class DirectAiParsingTest {
    @Test
    fun answerWithoutDraftIsShownAsIs() {
        val (shown, draft) = DirectAi.splitDraft("  Son las 5 de la tarde.  ")
        assertEquals("Son las 5 de la tarde.", shown)
        assertNull(draft)
    }

    @Test
    fun numberedDraftIsSplitFromTheAnswer() {
        val (shown, draft) = DirectAi.splitDraft("Claro.\n[[REPLY]] 2: Llego en 10 minutos")
        assertEquals("Claro.", shown)
        assertEquals(2, draft?.number)
        assertEquals("Llego en 10 minutos", draft?.text)
    }

    @Test
    fun draftWithoutNumberKeepsItsText() {
        val (_, draft) = DirectAi.splitDraft("[[REPLY]] \"Va, gracias\"")
        assertNull(draft?.number)
        assertEquals("Va, gracias", draft?.text)
    }

    @Test
    fun readsTextOfClaudeAndGeminiReplies() {
        val claude = JSONObject("""{"type":"message","content":[{"type":"text","text":"Hola"},{"type":"tool_use","id":"x"},{"type":"text","text":" Alejandro"}]}""")
        assertEquals("Hola Alejandro", DirectAi.textOfClaude(claude))
        val gemini = JSONObject("""{"candidates":[{"content":{"role":"model","parts":[{"text":"Hola"},{"text":" de nuevo"}]}}]}""")
        assertEquals("Hola de nuevo", DirectAi.textOfGemini(gemini))
        assertEquals("", DirectAi.textOfGemini(JSONObject("{}")))
    }

    @Test
    fun answersAreReadInTheirOwnLanguage() {
        assertEquals("es-MX", ReplySpeaker.languageFor("El clima está soleado", "en-US"))
        assertEquals("en-US", ReplySpeaker.languageFor("The weather is sunny and it is warm", "es-MX"))
        assertEquals("es-MX", ReplySpeaker.languageFor("Listo", "es-MX"))
        assertEquals("es-MX", ReplySpeaker.languageFor("Listo", "auto"))
        assertEquals("en-US", ReplySpeaker.languageFor("The meeting is at five and you are late", "auto"))
    }

    @Test
    fun reconnectWaitsLongerEachTime() {
        val t = com.openmemo.glasses.bluetooth.GlassesTransport
        assertEquals(15_000L, t.retryDelayMs(0))
        assertEquals(30_000L, t.retryDelayMs(1))
        assertEquals(120_000L, t.retryDelayMs(3))
        assertEquals(180_000L, t.retryDelayMs(4))
        assertEquals(180_000L, t.retryDelayMs(40))
        assertEquals(2, t.CANDIDATE_UUIDS.size)
    }
}

class NothingGetsLostTest {
    private val cloud = com.openmemo.glasses.ai.CloudSpeechToText

    @Test
    fun aBadKeyIsNotABadRecording() {
        val key = "speech service HTTP 400: INVALID_ARGUMENT API key not valid. Please pass a valid API key."
        assertTrue(cloud.refusesAccount(key))
        assertFalse(cloud.rejectsAudio(key))
        assertTrue(cloud.refusesAccount("speech service HTTP 400: FAILED_PRECONDITION User location is not supported"))
        assertTrue(cloud.refusesAccount("speech service HTTP 429: RESOURCE_EXHAUSTED"))
        val audio = "speech service HTTP 400: INVALID_ARGUMENT Request contains an invalid argument."
        assertFalse(cloud.refusesAccount(audio))
        assertTrue(cloud.rejectsAudio(audio))
        assertFalse(cloud.rejectsAudio("speech service HTTP 503"))
        assertFalse(cloud.rejectsAudio("timeout"))
    }

    @Test
    fun theBetterModelHasRoomToThink() {
        fun config(precise: Boolean): JSONObject {
            val req = cloud.buildRequest(com.openmemo.glasses.data.SpeechProvider.GEMINI, "", "k", "auto", ByteArray(20_000), "a.ogg", "audio/ogg", precise = precise)
            return JSONObject(okio.Buffer().also { req.body!!.writeTo(it) }.readUtf8()).getJSONObject("generationConfig")
        }
        assertTrue(config(true).getInt("maxOutputTokens") > 20_000)
        assertEquals("low", config(true).getJSONObject("thinkingConfig").getString("thinkingLevel"))
        assertFalse(config(false).has("thinkingConfig"))
    }

    @Test
    fun missingHoursSayWhy() {
        val c = com.openmemo.glasses.service.DayCoverage
        val min = 60_000L
        val day = java.util.Calendar.getInstance().apply { set(2026, 11, 22, 8, 0, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis
        fun part(from: Long, to: Long, audio: Long, state: String) = com.openmemo.glasses.service.DayCoverage.Stretch(day + from * min, day + to * min, audio * min, state)
        val parts = listOf(
            part(60, 70, 9, "RECORDING"), part(70, 80, 8, "RECORDING"),
            part(80, 90, 0, "WAITING"), part(90, 125, 0, "WAITING"),
            part(125, 165, 30, "RECORDING")
        )
        val text = c.parse(parts.joinToString("\n") { c.line(it) })
        assertEquals(parts, text)
        assertEquals(
            listOf("08:00–09:00: " + c.NOT_RECORDING, "09:20–10:05: lentes sin usar", "10:05–10:45: " + c.WAITING_AUDIO),
            c.gaps(text, listOf(day + 125 * min), day, day + 170 * min)
        )
    }

    @Test
    fun aCallTitleIsNotAName() {
        val m = com.openmemo.glasses.ai.CallMemory
        assertEquals("", m.realName("Llamada en curso"))
        assertEquals("", m.realName("Ongoing call"))
        assertEquals("Carla Mar", m.realName(" Carla Mar "))
        assertTrue(m.isNumber("+52 55 0000 0000"))
        assertFalse(m.isNumber("Taller 5500000000"))
    }

    @Test
    fun speechStandsOutFromTheNoise() {
        val b = com.openmemo.glasses.transcription.MemoryBudget
        assertEquals(0f, b.speechShare(FloatArray(100) { 0.002f }))
        assertEquals(0.3f, b.speechShare(FloatArray(100) { if (it < 30) 0.1f else 0.002f }), 0.001f)
    }
}
