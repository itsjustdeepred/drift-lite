package com.eddyizm.tempus.helper

import com.eddyizm.tempus.helper.SearchSuggest.Kind
import com.eddyizm.tempus.helper.SearchSuggest.S
import com.eddyizm.tempus.helper.SearchSuggest.What
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSuggestTest {
    @Test
    fun everyTypedWordStartsAWord() {
        assertTrue(SearchSuggest.matches("radio", "Radiohead"))
        assertTrue(SearchSuggest.matches("the cr", "Creep The Bends"))
        assertTrue(SearchSuggest.matches("bjo", "Björk"))
        assertFalse(SearchSuggest.matches("head", "Radiohead"))
        assertFalse(SearchSuggest.matches("", "Radiohead"))
    }

    @Test
    fun libraryComesFirstAndOnlineSkipsWhatIsThere() {
        val recent = listOf(S("radiohead live", null, What.QUERY, Kind.RECENT))
        val local = listOf(S("Radiohead", null, What.ARTIST, Kind.LOCAL), S("Creep", "Radiohead", What.SONG, Kind.LOCAL))
        val online = listOf(
            S("Radiohead", null, What.ARTIST, Kind.ONLINE),
            S("Creep (Remastered)", "Radiohead", What.SONG, Kind.ONLINE),
            S("Karma Police", "Radiohead", What.SONG, Kind.ONLINE),
        )
        val out = SearchSuggest.merge(recent, local, online)
        assertEquals(listOf("radiohead live", "Radiohead", "Creep", "Karma Police"), out.map { it.label })
        assertEquals(listOf(Kind.RECENT, Kind.LOCAL, Kind.LOCAL, Kind.ONLINE), out.map { it.kind })
    }

    @Test
    fun songsSearchWithTheirArtist() {
        assertEquals("Creep Radiohead", S("Creep", "Radiohead", What.SONG, Kind.ONLINE).query)
        assertEquals("Radiohead", S("Radiohead", null, What.ARTIST, Kind.ONLINE).query)
    }
}
