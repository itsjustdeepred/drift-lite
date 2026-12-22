package com.eddyizm.tempus.helper

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class MiniProgressTest {
    @Test
    fun `the player's length wins`() = assertEquals(200, MiniProgress.seconds(200_900, 190_000, 180))

    @Test
    fun `a speaker that has not told the length yet uses the library's`() {
        assertEquals(190, MiniProgress.seconds(C.TIME_UNSET, 190_000, 180))
        assertEquals(180, MiniProgress.seconds(C.TIME_UNSET, null, 180))
        assertEquals(180, MiniProgress.seconds(0, 0, 180))
    }

    @Test
    fun `a radio has no length`() = assertEquals(0, MiniProgress.seconds(C.TIME_UNSET, null, 0))
}
