package com.openmemo.plugins.spotify

enum class SpotifyCommand { NEXT, PREVIOUS, PAUSE, PLAY }

/** Short spoken playback commands (English + Hebrew). Longer sentences go to the AI instead. */
object SpotifyCommands {
    private val PHRASES = listOf(
        SpotifyCommand.NEXT to listOf("next song", "next track", "skip song", "skip", "next", "שיר הבא", "הבא", "דלג"),
        SpotifyCommand.PREVIOUS to listOf("previous song", "previous track", "last song", "go back", "previous", "שיר קודם", "הקודם", "אחורה"),
        SpotifyCommand.PAUSE to listOf("pause music", "stop music", "pause", "השהה", "עצור מוזיקה", "עצור שיר", "עצור"),
        SpotifyCommand.PLAY to listOf("play music", "resume music", "play", "resume", "continue", "נגן", "המשך לנגן", "המשך")
    )

    fun match(utterance: String): SpotifyCommand? {
        val text = utterance.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()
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
