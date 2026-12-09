package com.openmemo.glasses.ai

import kotlin.math.sqrt

/**
 * Example phrases per command, and the nearest-example rule used with EmbeddingGemma.
 */
object CommandExamples {
    data class Command(val command: VoiceCommand, val examples: List<String>)

    val COMMANDS = listOf(
        Command(VoiceCommand.NEXT_SONG, listOf("next song", "skip this song", "next track", "skip", "play the next song", "change the song",
            "skip to the next one", "I don't like this song",
            "siguiente canción", "pon la siguiente", "salta esta canción", "cambia de canción", "no me gusta esta canción", "שיר הבא", "תעביר שיר", "דלג על השיר")),
        Command(VoiceCommand.PREVIOUS_SONG, listOf("previous song", "go back one song", "previous track", "play the last song again",
            "back to the previous track",
            "canción anterior", "regresa a la canción anterior", "pon la anterior otra vez", "השיר הקודם", "שיר קודם", "תחזור לשיר הקודם")),
        Command(VoiceCommand.PAUSE_MUSIC, listOf("pause the music", "stop the music", "pause", "mute the music", "stop playing",
            "pausa la música", "detén la música", "quita la música", "pausa",
            "תעצור את המוזיקה", "השהה")),
        Command(VoiceCommand.PLAY_MUSIC, listOf("play music", "resume the music", "resume", "unpause", "continue playing", "start the music",
            "pon música", "reanuda la música", "sigue reproduciendo", "reproduce música",
            "תמשיך לנגן", "תנגן מוזיקה")),
        Command(VoiceCommand.START_MEETING, listOf("record the meeting", "start recording", "record meeting", "start a meeting recording",
            "graba la reunión", "empieza a grabar", "graba la junta", "inicia la grabación",
            "תקליט את הפגישה", "תתחיל להקליט", "הקלט פגישה")),
        Command(VoiceCommand.STOP_MEETING, listOf("stop recording", "stop the meeting recording", "end recording", "finish the recording",
            "deja de grabar", "detén la grabación", "termina la grabación", "termina la junta",
            "תפסיק להקליט", "עצור הקלטה", "סיים הקלטה"))
    )

    /** Below this cosine similarity the sentence is treated as a question for the AI. Tuned on the phone with EmbeddingGemma (seq256): commands scored 0.73+, questions 0.73 or less. */
    const val THRESHOLD = 0.76f

    /** Returns the command of the closest example, or null when nothing is close enough. */
    fun <T> nearest(query: FloatArray, examples: List<Pair<T, FloatArray>>, threshold: Float = THRESHOLD): T? =
        best(query, examples).takeIf { it.second >= threshold }?.first

    /** The closest example's command and its similarity. */
    fun <T> best(query: FloatArray, examples: List<Pair<T, FloatArray>>): Pair<T, Float> =
        examples.map { it.first to cosine(query, it.second) }.maxBy { it.second }

    fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f; var na = 0f; var nb = 0f
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        return dot / sqrt(na * nb)
    }
}
