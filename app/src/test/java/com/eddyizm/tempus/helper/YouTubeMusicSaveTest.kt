package com.eddyizm.tempus.helper

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.InetSocketAddress

/** [YouTubeMusic.save] against a local server that hands out a song piece by piece, as YouTube does. */
class YouTubeMusicSaveTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var server: HttpServer
    private val long = ByteArray(1_300_000) { 1 }
    private val short = ByteArray(700_000) { 2 }

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        serve("/short", short, short.size)
        serve("/long", long, long.size)
        // refused after the first megabyte, as some addresses are
        serve("/cut", long, 1024 * 1024)
        server.start()
    }

    @After fun stop() = server.stop(0)

    private fun serve(path: String, song: ByteArray, until: Int) = server.createContext(path) { x ->
        val (from, to) = x.requestHeaders.getFirst("Range").removePrefix("bytes=").split('-').map { it.toInt() }
        if (from >= song.size) x.sendResponseHeaders(416, -1)
        else if (from >= until) x.sendResponseHeaders(403, -1)
        else {
            val piece = song.copyOfRange(from, minOf(to + 1, song.size))
            x.responseHeaders.add("Content-Range", "bytes $from-${from + piece.size - 1}/${song.size}")
            x.sendResponseHeaders(206, piece.size.toLong())
            x.responseBody.write(piece)
        }
        x.close()
    }

    private fun audio(path: String) = YouTubeMusic.Audio("http://127.0.0.1:${server.address.port}$path", "webm", "audio/webm", 160, 251)

    @Test
    fun aRefusedAddressGoesOnWhereItWas() {
        val file = tmp.newFile()
        assertEquals(audio("/long"), YouTubeMusic.save(file, { false }, {}) { fresh, _ -> audio(if (fresh) "/long" else "/cut") })
        assertArrayEquals(long, file.readBytes())
    }

    @Test
    fun aShorterVideoStartsFromTheBeginning() {
        val file = tmp.newFile()
        assertEquals(audio("/short"), YouTubeMusic.save(file, { false }, {}) { fresh, _ -> audio(if (fresh) "/short" else "/cut") })
        assertArrayEquals(short, file.readBytes())
    }
}
