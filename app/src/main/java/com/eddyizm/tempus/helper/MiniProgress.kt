package com.eddyizm.tempus.helper

import androidx.media3.common.MediaMetadata

/** Length of the progress bar in the mini player. */
object MiniProgress {

    /** The player's own length; until it knows one, the length written in the library. */
    @JvmStatic
    fun seconds(playerMs: Long, metadata: MediaMetadata): Int =
        seconds(playerMs, metadata.durationMs, metadata.extras?.getInt("duration") ?: 0)

    fun seconds(playerMs: Long, metadataMs: Long?, librarySeconds: Int): Int = when {
        playerMs > 0 -> (playerMs / 1000).toInt()
        metadataMs != null && metadataMs > 0 -> (metadataMs / 1000).toInt()
        else -> librarySeconds.coerceAtLeast(0)
    }
}
