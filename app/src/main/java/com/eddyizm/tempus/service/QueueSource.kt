package com.eddyizm.tempus.service

import android.os.Bundle
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import com.eddyizm.tempus.App

/**
 * Drift: the playlist the queue was started from, so a song removed from that playlist also leaves
 * the queue. Whoever starts a playlist tags the first item; the session callback, which every new
 * queue goes through, reads the tag, so any other start (album, radio, voice...) forgets the
 * playlist. Kept in the preferences because the queue itself survives a restart.
 */
object QueueSource {
    private const val PREF = "drift_queue_playlist"
    private const val EXTRA = "drift_playlist_id"

    @JvmStatic
    fun playlistId(): String? = App.getInstance().preferences.getString(PREF, null)

    @JvmStatic
    fun set(playlistId: String?) = App.getInstance().preferences.edit {
        if (playlistId == null) remove(PREF) else putString(PREF, playlistId)
    }

    /** The items, with the first one carrying the playlist. */
    @JvmStatic
    fun tag(items: List<MediaItem>, playlistId: String?): List<MediaItem> {
        val first = items.firstOrNull() ?: return items
        if (playlistId == null) return items
        val extras = Bundle(first.mediaMetadata.extras ?: Bundle.EMPTY).apply { putString(EXTRA, playlistId) }
        val tagged = first.buildUpon().setMediaMetadata(first.mediaMetadata.buildUpon().setExtras(extras).build()).build()
        return listOf(tagged) + items.drop(1)
    }

    @JvmStatic
    fun of(item: MediaItem): String? = item.mediaMetadata.extras?.getString(EXTRA)

    /**
     * Where [id] leaves a queue playing at [current]: the next time it comes up, otherwise the last
     * time it was played. Never the current song, which plays to its end. -1 when there is none.
     */
    @JvmStatic
    fun indexToRemove(queue: List<String>, current: Int, id: String): Int {
        val at = queue.indices.filter { it != current && queue[it] == id }
        return at.firstOrNull { it > current } ?: at.lastOrNull() ?: -1
    }

    /** What [before] has and [after] has not, one entry per copy removed. */
    @JvmStatic
    fun removed(before: List<String>, after: List<String>): List<String> {
        val left = after.groupingBy { it }.eachCount().toMutableMap()
        return before.filter { id ->
            val n = left[id] ?: 0
            if (n > 0) left[id] = n - 1
            n == 0
        }
    }
}
