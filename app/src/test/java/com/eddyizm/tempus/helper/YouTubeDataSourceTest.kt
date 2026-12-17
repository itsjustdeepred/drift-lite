package com.eddyizm.tempus.helper

import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.IOException

class YouTubeDataSourceTest {
    private val asked = mutableListOf<Pair<Boolean, Int>>()

    /** Opens once per entry of [answers] (an HTTP code), returning the song's length for 200. */
    private fun source(vararg answers: Int): YouTubeDataSource {
        val upstream = mock<DataSource>()
        val left = ArrayDeque(answers.toList())
        whenever(upstream.open(any())).thenAnswer {
            val code = left.removeFirst()
            if (code == 200) 1000L
            else throw HttpDataSource.InvalidResponseCodeException(code, null, null, emptyMap(), it.getArgument(0), ByteArray(0))
        }
        return YouTubeDataSource(upstream) { _, fresh, itag ->
            asked += fresh to itag
            YouTubeMusic.Audio("https://example.invalid/${asked.size}", "webm", "audio/webm", 160, 251)
        }
    }

    private fun withUris(body: (DataSpec) -> Unit) = mockStatic(Uri::class.java).use { uri ->
        uri.`when`<Uri> { Uri.parse(any()) }.thenReturn(mock<Uri>())
        body(DataSpec(mock<Uri>()))
    }

    @Test
    fun aRefusedAddressIsReplacedWithANewOne() = withUris { spec ->
        assertEquals(1000L, source(403, 403, 200).open(spec))
        assertEquals(listOf(false to 0, true to 0, true to 0), asked)
    }

    @Test
    fun aSongAlreadyStartedKeepsItsFormat() = withUris { spec ->
        val s = source(200, 403, 200)
        s.open(spec)
        s.open(spec)
        assertEquals(listOf(false to 0, false to 251, true to 251), asked)
    }

    @Test
    fun itGivesUpAfterAFewAddresses() = withUris { spec ->
        assertThrows(IOException::class.java) { source(*IntArray(YouTubeMusic.ATTEMPTS) { 403 }).open(spec) }
        assertEquals(YouTubeMusic.ATTEMPTS, asked.size)
    }

    @Test
    fun aServerErrorIsNotAskedAgain() = withUris { spec ->
        assertThrows(IOException::class.java) { source(503).open(spec) }
        assertEquals(1, asked.size)
    }
}
