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
    fun mirrorFindsTheMicButton() {
        assertTrue(com.openmemo.glasses.service.AssistantMirror.isMicLabel("Micrófono"))
        assertTrue(com.openmemo.glasses.service.AssistantMirror.isMicLabel("Use microphone"))
        assertTrue(com.openmemo.glasses.service.AssistantMirror.isMicLabel("", "com.google.android.googlequicksearchbox:id/mic_button"))
        assertFalse(com.openmemo.glasses.service.AssistantMirror.isMicLabel("Abrir Gemini Live"))
        assertFalse(com.openmemo.glasses.service.AssistantMirror.isMicLabel("Detener micrófono"))
        assertFalse(com.openmemo.glasses.service.AssistantMirror.isMicLabel("Enviar"))
        assertFalse(com.openmemo.glasses.service.AssistantMirror.isMicLabel("Desactivar micrófono"))
        assertFalse(com.openmemo.glasses.service.AssistantMirror.isMicLabel("", "com.google.android.googlequicksearchbox:id/dynamic_color_chip"))
        assertFalse(com.openmemo.glasses.service.AssistantMirror.isMicLabel("Cómo hablar en público sin nervios y con seguridad total"))
    }

    @Test
    fun mirrorPicksDictationThenConversation() {
        val m = com.openmemo.glasses.service.AssistantMirror
        val hint = com.openmemo.glasses.service.ScreenText("", clickable = true, editable = true)
        val chrome = com.openmemo.glasses.service.ScreenText("Gemini puede cometer errores", clickable = false, editable = false)
        val answer = com.openmemo.glasses.service.ScreenText("Llamando a Majo por WhatsApp", clickable = false, editable = false)
        val button = com.openmemo.glasses.service.ScreenText("Compartir respuesta", clickable = true, editable = false)
        assertNull(m.pick(listOf(hint, chrome, button)))
        assertEquals("Llamando a Majo por WhatsApp", m.pick(listOf(hint, chrome, answer, button)))
        val typing = com.openmemo.glasses.service.ScreenText("márcale a Majo", clickable = true, editable = true)
        assertEquals("\u201Cmárcale a Majo\u201D", m.pick(listOf(typing, answer)))
        val long = "palabra ".repeat(100).trim()
        val shown = m.tail(long, 240)
        assertTrue(shown.length <= 240 && shown.startsWith("\u2026") && shown.endsWith("palabra"))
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
