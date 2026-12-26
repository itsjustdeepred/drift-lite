package com.eddyizm.tempus.service

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueSourceTest {
    @Test
    fun theUpcomingCopyGoesFirst() {
        assertEquals(3, QueueSource.indexToRemove(listOf("a", "b", "c", "a"), 1, "a"))
        assertEquals(0, QueueSource.indexToRemove(listOf("a", "b", "c"), 1, "a"))
    }

    @Test
    fun theSongPlayingStays() {
        assertEquals(-1, QueueSource.indexToRemove(listOf("a", "b"), 0, "a"))
        assertEquals(2, QueueSource.indexToRemove(listOf("a", "b", "a"), 0, "a"))
    }

    @Test
    fun aSongNotInTheQueueChangesNothing() {
        assertEquals(-1, QueueSource.indexToRemove(listOf("a", "b"), 0, "z"))
        assertEquals(-1, QueueSource.indexToRemove(emptyList(), 0, "a"))
    }

    @Test
    fun removedCountsCopiesAndIgnoresTheOrder() {
        assertEquals(listOf("a"), QueueSource.removed(listOf("a", "b", "a"), listOf("b", "a")))
        assertEquals(emptyList<String>(), QueueSource.removed(listOf("a", "b"), listOf("b", "a", "c")))
        assertEquals(listOf("a", "b"), QueueSource.removed(listOf("a", "b"), emptyList()))
    }
}
