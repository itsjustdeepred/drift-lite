package com.eddyizm.tempus.lite

import com.eddyizm.tempus.ui.components.edgeStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LiteIdsTest {
    private val index = HashMap<String, Pair<String, String>>()
    private fun register(title: String, artist: String): String =
        LiteIds.resolve(title, artist) { index[it] }.also { index.putIfAbsent(it, title to artist) }

    /** Ids computed with the rule of 1.3.1 by an independent script: they must never change. */
    @Test
    fun idsOfEarlierVersionsAreKept() {
        assertEquals("yt:bbce06e6fe23d4f5791a", LiteIds.legacy("Numb (Remastered)", "Linkin Park"))
        assertEquals("yt:bbce06e6fe23d4f5791a", LiteIds.of("Numb", "Linkin Park"))
        assertEquals("yt:3eb416223e9e69e6bb8e", LiteIds.legacy("Космос", "Скриптонит"))
    }

    @Test
    fun aSongSavedUnderAnOldIdKeepsIt() {
        val old = LiteIds.legacy("Космос", "Скриптонит")
        index[old] = "Космос" to "Скриптонит"
        assertEquals(old, register("Космос", "Скриптонит"))
        // the other song that used to share that id gets its own, always the same
        val other = register("Снегири", "Моя Мишель")
        assertNotEquals(old, other)
        assertEquals(other, register("Снегири", "Моя Мишель"))
    }

    @Test
    fun aLiveSongSavedEarlierDoesNotTakeTheStudioOne() {
        val old = LiteIds.legacy("Come As You Are (Live)", "Nirvana")
        index[old] = "Come As You Are (Live)" to "Nirvana"
        val studio = register("Come As You Are", "Nirvana")
        assertNotEquals(old, studio)
        assertEquals(studio, register("Come As You Are - Remastered 2021", "Nirvana"))
        assertEquals(old, register("Come As You Are (Live)", "Nirvana"))
    }

    /** A song saved under a plain-letters id is still found by it, whatever spelling the catalog uses now. */
    @Test
    fun plainSongsKeepTheSameIdAsBefore() {
        for ((t, a) in listOf("Perché no" to "Lucio Battisti", "Get Lucky (feat. Pharrell Williams)" to "Daft Punk",
                "Song 2 - 2012 Remaster" to "Blur", "Rock & Roll" to "Led Zeppelin", "Creep - Radio Edit" to "Radiohead"))
            assertEquals(t, LiteIds.legacy(t, a), LiteIds.of(t, a))
    }

    @Test
    fun edgesScroll() {
        assertEquals(0f, edgeStep(400f, 500f, 0f, 1000f, 100f, 10f), 0f)
        assertEquals(-5f, edgeStep(50f, 150f, 0f, 1000f, 100f, 10f), 0.01f)
        assertEquals(10f, edgeStep(950f, 1050f, 0f, 1000f, 100f, 10f), 0.01f)
    }
}
