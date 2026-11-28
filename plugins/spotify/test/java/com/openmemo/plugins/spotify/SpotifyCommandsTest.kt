package com.openmemo.plugins.spotify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpotifyCommandsTest {
    @Test
    fun matchesShortPlaybackCommands() {
        assertEquals(SpotifyCommand.NEXT, SpotifyCommands.match("Next song"))
        assertEquals(SpotifyCommand.NEXT, SpotifyCommands.match("שיר הבא"))
        assertEquals(SpotifyCommand.PREVIOUS, SpotifyCommands.match("previous track please"))
        assertEquals(SpotifyCommand.PREVIOUS, SpotifyCommands.match("שיר קודם"))
        assertEquals(SpotifyCommand.PAUSE, SpotifyCommands.match("pause"))
        assertEquals(SpotifyCommand.PAUSE, SpotifyCommands.match("עצור מוזיקה"))
        assertEquals(SpotifyCommand.PLAY, SpotifyCommands.match("Play music"))
        assertEquals(SpotifyCommand.PLAY, SpotifyCommands.match("נגן"))
        // Heard on the device: English said in Hebrew letters, repeated
        assertEquals(SpotifyCommand.NEXT, SpotifyCommands.match("נקסט נקסט נקסט"))
        assertEquals(SpotifyCommand.PLAY, SpotifyCommands.match("פליי"))
    }

    @Test
    fun leavesQuestionsForTheAi() {
        assertNull(SpotifyCommands.match("what is the next meeting on my calendar"))
        assertNull(SpotifyCommands.match("play the role of a tour guide in Paris"))
        assertNull(SpotifyCommands.match("next week"))
    }
}
