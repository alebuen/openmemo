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
}
