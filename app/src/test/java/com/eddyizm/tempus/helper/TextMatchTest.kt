package com.eddyizm.tempus.helper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextMatchTest {
    @Test
    fun sameSongAcrossCatalogs() {
        assertEquals("numb", TextMatch.norm("Numb (Remastered 2019)"))
        assertEquals("numb", TextMatch.norm("Numb - 2019 Remaster"))
        assertEquals("get lucky", TextMatch.norm("Get Lucky (feat. Pharrell Williams)"))
        assertEquals("perche no", TextMatch.norm("Perché no"))
    }

    @Test
    fun everyScriptKeepsItsLetters() {
        assertEquals("космос", TextMatch.norm("Космос"))
        assertNotEquals(TextMatch.norm("脊髄"), TextMatch.norm("呼吸"))
        assertNotEquals(TextMatch.norm("カキ"), TextMatch.norm("ガギ"))
        assertNotEquals("", TextMatch.norm("ילדה מטורפת"))
        assertEquals("+", TextMatch.norm("+"))
        assertEquals("", TextMatch.norm("  "))
    }

    @Test
    fun wordsInsideOtherWordsAreNotNotes() {
        assertEquals("hello i m alive", TextMatch.norm("Hello (I'm Alive)"))
        assertEquals("without you", TextMatch.norm("(Without You)"))
    }

    @Test
    fun versions() {
        assertTrue(TextMatch.isLive("About A Girl (Live)"))
        assertTrue(TextMatch.isLive("Creep - Live at Wembley"))
        assertFalse(TextMatch.isLive("Live and Let Die"))
        assertFalse(TextMatch.isLive("Song (feat. Live)"))
        assertEquals("", TextMatch.variant("Song - Radio Edit"))
        assertEquals("", TextMatch.variant("Song (Album Version)"))
        assertEquals("", TextMatch.variant("Song (Original Mix)"))
        assertEquals("taylor s version", TextMatch.variant("Style (Taylor's Version)"))
        assertEquals("david guetta remix", TextMatch.variant("Song - David Guetta Remix"))
    }
}
