package com.eddyizm.tempus.lite

import com.eddyizm.tempus.util.NetworkUtil
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Drift Lite: Spotify's public pages give no cover for the single songs. When such a playlist is opened, the real ones
 * are looked up on Deezer in the background, one at a time (Deezer allows 50 requests every 5 seconds), and kept.
 */
object LiteCovers {
    private const val PAUSE_MS = 150L
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "lite-covers").apply { isDaemon = true } }
    /** Asked in this run: a song Deezer does not have is not searched again and again. */
    private val asked = ConcurrentHashMap.newKeySet<String>()

    fun fill(ids: List<String>) = ids.filter { LiteTracks.needsCover(it) && asked.add(it) }.forEach { id ->
        io.execute { runCatching { find(id) } }
    }

    private fun find(id: String) {
        if (!LiteTracks.needsCover(id)) return
        if (NetworkUtil.isOffline()) { asked.remove(id); return }
        val t = LiteTracks.get(id) ?: return
        val key = LiteIds.key(t.title, t.artist)
        val hits = LiteCatalog.searchTracks(t.artist.substringBefore(',') + " " + t.title, 5)
        // Spotify lists every artist, Deezer the first one
        val first = LiteIds.key(t.title, t.artist.substringBefore(','))
        hits.firstOrNull { h -> h.cover != null && LiteIds.key(h.title, h.artist).let { it == key || it == first } }
            ?.cover?.let { LiteTracks.setCover(id, it) }
        Thread.sleep(PAUSE_MS)
    }
}
