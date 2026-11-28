package com.openmemo.glasses.ai

enum class VoiceCommand { START_MEETING, STOP_MEETING }

/** Local commands spoken after a glasses trigger; everything else goes to the AI service. */
object VoiceCommands {
    private val START = listOf(
        "record meeting", "record the meeting", "start recording", "start meeting", "record a meeting",
        "הקלט פגישה", "תקליט פגישה", "התחל הקלטה", "תתחיל הקלטה", "תתחיל להקליט", "הקלטת פגישה"
    )
    private val STOP = listOf(
        "stop recording", "stop meeting", "end meeting", "end recording", "finish recording",
        "עצור הקלטה", "תעצור הקלטה", "סיים הקלטה", "תסיים הקלטה", "הפסק הקלטה", "סיום פגישה", "סיים פגישה"
    )

    /** Only short utterances count, so questions *about* recordings still reach the AI. */
    fun match(utterance: String): VoiceCommand? {
        val text = utterance.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()
        if (text.split(" ").size > 5) return null
        return when {
            STOP.any { text.contains(it) } -> VoiceCommand.STOP_MEETING
            START.any { text.contains(it) } -> VoiceCommand.START_MEETING
            else -> null
        }
    }
}
