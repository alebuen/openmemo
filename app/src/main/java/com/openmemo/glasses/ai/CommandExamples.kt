package com.openmemo.glasses.ai

import kotlin.math.sqrt

/**
 * Example phrases per command, and the nearest-example rule used with EmbeddingGemma.
 * Each command maps to a [canonical] phrase that the existing keyword matchers already understand.
 */
object CommandExamples {
    data class Command(val canonical: String, val examples: List<String>)

    val COMMANDS = listOf(
        Command("next song", listOf("next song", "skip this song", "next track", "skip", "play the next song", "change the song",
            "skip to the next one", "שיר הבא", "תעביר שיר", "דלג על השיר")),
        Command("previous song", listOf("previous song", "go back one song", "previous track", "play the last song again",
            "back to the previous track", "השיר הקודם", "שיר קודם", "תחזור לשיר הקודם")),
        Command("pause music", listOf("pause the music", "stop the music", "pause", "mute the music", "stop playing",
            "תעצור את המוזיקה", "השהה")),
        Command("play music", listOf("play music", "resume the music", "resume", "unpause", "continue playing", "start the music",
            "תמשיך לנגן", "תנגן מוזיקה")),
        Command("record meeting", listOf("record the meeting", "start recording", "record meeting", "start a meeting recording",
            "תקליט את הפגישה", "תתחיל להקליט", "הקלט פגישה")),
        Command("stop recording", listOf("stop recording", "stop the meeting recording", "end recording", "finish the recording",
            "תפסיק להקליט", "עצור הקלטה", "סיים הקלטה"))
    )

    /** Below this cosine similarity the sentence is treated as a question for the AI. Tuned on EmbeddingGemma. */
    const val THRESHOLD = 0.72f

    /** Returns the canonical phrase of the closest example, or null when nothing is close enough. */
    fun nearest(query: FloatArray, examples: List<Pair<String, FloatArray>>, threshold: Float = THRESHOLD): String? {
        val best = examples.maxByOrNull { cosine(query, it.second) } ?: return null
        return best.first.takeIf { cosine(query, best.second) >= threshold }
    }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f; var na = 0f; var nb = 0f
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        return dot / sqrt(na * nb)
    }
}
