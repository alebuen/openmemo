package com.openmemo.plugins.spotify

enum class SpotifyCommand { NEXT, PREVIOUS, PAUSE, PLAY }

/** Short spoken playback commands (English, Hebrew, and English said in Hebrew letters). Longer sentences go to the AI. */
object SpotifyCommands {
    private val PHRASES = listOf(
        SpotifyCommand.NEXT to listOf("next song", "next track", "skip song", "skip", "next", "שיר הבא", "הבא", "דלג", "נקסט", "סקיפ"),
        SpotifyCommand.PREVIOUS to listOf("previous song", "previous track", "last song", "go back", "previous", "back", "שיר קודם", "הקודם", "אחורה", "פרוויוס", "בק"),
        SpotifyCommand.PAUSE to listOf("pause music", "stop music", "pause", "stop", "השהה", "עצור מוזיקה", "עצור שיר", "עצור", "פוז", "סטופ"),
        SpotifyCommand.PLAY to listOf("play music", "resume music", "play", "resume", "continue", "נגן", "המשך לנגן", "המשך", "פליי", "ריזיום")
    )

    fun match(utterance: String): SpotifyCommand? {
        // "נקסט נקסט נקסט" -> "נקסט": people repeat the command word.
        val text = utterance.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").trim()
            .split(Regex("\\s+")).fold(listOf<String>()) { acc, w -> if (acc.lastOrNull() == w) acc else acc + w }
            .joinToString(" ")
        if (text.isEmpty() || text.split(" ").size > 4) return null
        return PHRASES.firstOrNull { (_, phrases) -> phrases.any { matches(text, it) } }?.first
    }

    /** One-word commands ("next", "play") must be the whole utterance; phrases may have words around them. */
    private fun matches(text: String, phrase: String): Boolean {
        if (text == phrase) return true
        if (!phrase.contains(' ')) return false
        return text.startsWith("$phrase ") || text.endsWith(" $phrase")
    }
}
