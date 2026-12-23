package com.eddyizm.tempus.lite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiteArtistNameTest {
    private var id = 0L
    private fun hit(name: String, fans: Int) = LiteCatalog.ArtistHit(++id, name, null, fans)

    private fun find(name: String?, vararg answers: Pair<String, List<LiteCatalog.ArtistHit>>): String? =
        LiteCatalog.artistByName(name) { answers.toMap()[it].orEmpty() }?.name

    @Test
    fun aNameWithACommaOrAnAmpersandIsOneArtist() {
        val single = hit("Maple, The Painter", 9000)
        assertEquals("Maple, The Painter", find("Maple, The Painter",
            "Maple" to listOf(hit("Maple Road", 9999), hit("Maple", 3)), "Maple, The Painter" to listOf(single)))
        assertEquals("Oak & Elm", find("Oak & Elm", "Oak" to listOf(hit("Oak", 10)), "Oak & Elm" to listOf(hit("Oak & Elm", 500))))
    }

    @Test
    fun aDuetOpensTheFirstArtist() {
        assertEquals("Maple", find("Maple, Birch", "Maple" to listOf(hit("Maple", 5000)), "Maple, Birch" to listOf(hit("Maple, Birch", 12))))
        assertEquals("Maple", find("Maple feat. Birch", "Maple" to listOf(hit("Maple", 5000))))
        assertEquals("Maple", find("Maple", "Maple" to listOf(hit("Maple", 5000))))
    }

    @Test
    fun noNameNoArtist() {
        assertNull(find(null))
        assertNull(find(" "))
        assertNull(find("Maple"))
    }
}
