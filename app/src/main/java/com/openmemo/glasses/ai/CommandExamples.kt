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
            "skip to the next one", "I don't like this song", "שיר הבא", "תעביר שיר", "דלג על השיר")),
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

    /** Below this cosine similarity the sentence is treated as a question for the AI. Tuned on the phone with EmbeddingGemma (seq256): commands scored 0.73+, questions 0.73 or less. */
    const val THRESHOLD = 0.76f

    /** Returns the canonical phrase of the closest example, or null when nothing is close enough. */
    fun nearest(query: FloatArray, examples: List<Pair<String, FloatArray>>, threshold: Float = THRESHOLD): String? =
        best(query, examples).takeIf { it.second >= threshold }?.first

    /** The closest example's command and its similarity. */
    fun best(query: FloatArray, examples: List<Pair<String, FloatArray>>): Pair<String, Float> =
        examples.map { it.first to cosine(query, it.second) }.maxBy { it.second }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f; var na = 0f; var nb = 0f
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        return dot / sqrt(na * nb)
    }
}
