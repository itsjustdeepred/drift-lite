package com.eddyizm.tempus.upnp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class UpnpPlayerTest {

    @Test
    fun aReportedPositionBecomesMilliseconds() {
        assertEquals(118_000L, UpnpPlayer.asMillis("00:01:58"))
        assertEquals(431_000L, UpnpPlayer.asMillis("00:07:11"))
        assertEquals(3_661_000L, UpnpPlayer.asMillis("01:01:01"))
        assertEquals(0L, UpnpPlayer.asMillis("00:00:00"))
    }

    @Test
    fun theFractionalAndSingleDigitHourFormsAreBothRead() {
        // Both appear in the wild, and neither is worth a second code path.
        assertEquals(90_000L, UpnpPlayer.asMillis("0:01:30.000"))
        assertEquals(90_000L, UpnpPlayer.asMillis(" 00:01:30 "))
    }

    @Test
    fun somethingThatIsNotAClockIsNotGuessedAt() {
        // NOT_IMPLEMENTED is a real answer, not a failure. Reading it as zero drags the bar to the start.
        assertNull(UpnpPlayer.asMillis("NOT_IMPLEMENTED"))
        assertNull(UpnpPlayer.asMillis(null))
        assertNull(UpnpPlayer.asMillis(""))
        assertNull(UpnpPlayer.asMillis("01:30"))
        assertNull(UpnpPlayer.asMillis("aa:bb:cc"))
        assertNull(UpnpPlayer.asMillis("00:99:00"))
        assertNull(UpnpPlayer.asMillis("00:00:99"))
    }

    @Test
    fun aSeekTargetIsWrittenAsTheClockARendererExpects() {
        assertEquals("00:01:30", UpnpPlayer.asClock(90_000))
        assertEquals("00:00:00", UpnpPlayer.asClock(0))
        assertEquals("01:01:01", UpnpPlayer.asClock(3_661_000))
        assertEquals("10:00:00", UpnpPlayer.asClock(36_000_000))
    }

    @Test
    fun aSeekTargetKeepsLatinDigitsWhateverThePhonesLanguage() {
        val before = Locale.getDefault()
        try {
            for (tag in listOf("ar-EG", "fa-IR", "mr-IN")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                assertEquals(tag, "00:01:30", UpnpPlayer.asClock(90_000))
            }
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun aPositionBeforeTheStartIsClampedInsteadOfWrittenNegative() {
        assertEquals("00:00:00", UpnpPlayer.asClock(-5_000))
    }

    @Test
    fun aPositionSurvivesTheRoundTrip() {
        for (seconds in listOf(0L, 1L, 59L, 60L, 3599L, 3600L, 7_231L)) {
            assertEquals(seconds * 1000, UpnpPlayer.asMillis(UpnpPlayer.asClock(seconds * 1000)))
        }
    }

    @Test
    fun aBarCloseToTheReadingIsEasedIntoItsSecond() {
        assertEquals(10_400L, UpnpPlayer.easedTowards(10_400, 10_000))
        assertEquals(10_000L, UpnpPlayer.easedTowards(9_700, 10_000))
        assertEquals(10_999L, UpnpPlayer.easedTowards(11_300, 10_000))
        assertEquals(11_300L, UpnpPlayer.easedTowards(11_800, 10_000))
    }

    private val raw = "http://server/rest/stream?u=a&maxBitRate=0&format=raw&estimateContentLength=true&id=42"

    @Test
    fun aSonosGetsMp3InPlaceOfOpusAndHiRes() {
        assertTrue(UpnpPlayer.needsMp3(raw, "opus", 48_000, 48_000))
        assertTrue(UpnpPlayer.needsMp3(raw, "OPUS", 0, 48_000))
        assertTrue(UpnpPlayer.needsMp3(raw, "flac", 96_000, 48_000))
        assertFalse(UpnpPlayer.needsMp3(raw, "flac", 48_000, 48_000))
        assertFalse(UpnpPlayer.needsMp3(raw, null, 0, 48_000))
    }

    @Test
    fun aStreamTheServerConvertsIsJudgedByWhatItBecomes() {
        assertFalse(UpnpPlayer.needsMp3(raw.replace("raw", "mp3"), "opus", 96_000, 48_000))
        assertTrue(UpnpPlayer.needsMp3(raw.replace("raw", "opus"), "flac", 44_100, 48_000))
        // the server decides: no format in the address
        assertTrue(UpnpPlayer.needsMp3("http://server/rest/stream?u=a&id=42", "opus", 0, 48_000))
    }

    @Test
    fun theFallbackAsksForMp3Once() {
        val mp3 = "http://server/rest/stream?u=a&estimateContentLength=true&maxBitRate=320&format=mp3&id=42"
        assertEquals(mp3, UpnpPlayer.mp3Fallback(raw))
        assertEquals(mp3, UpnpPlayer.mp3Fallback(raw.replace("maxBitRate=0&format=raw", "maxBitRate=128&format=opus")))
    }

    @Test
    fun aTrackThatNeverStartsIsTriedAsMp3OnlyOnce() {
        val mp3 = UpnpPlayer.mp3Instead(raw)
        assertEquals(UpnpPlayer.mp3Fallback(raw), mp3)
        assertNull("the mp3 has no further fallback", UpnpPlayer.mp3Instead(mp3!!))
        assertNull("not a stream of the server", UpnpPlayer.mp3Instead("http://radio.example/live"))
    }

    @Test
    fun aSongDownloadedAsMp3IsStillAnnouncedAsTheServersFile() {
        assertEquals("audio/flac", UpnpPlayer.serverMime("audio/mpeg", "mp3", "flac"))
        assertEquals("audio/flac", UpnpPlayer.serverMime("audio/flac", "flac", "FLAC"))
        assertEquals("the server's own type is kept", "audio/x-aiff", UpnpPlayer.serverMime("audio/x-aiff", "aiff", "aiff"))
        assertEquals("audio/mpeg", UpnpPlayer.serverMime(null, null, "mp3"))
        assertEquals("*", UpnpPlayer.serverMime(null, null, null))
    }
}
