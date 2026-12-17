package com.eddyizm.tempus.helper

import android.net.Uri
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException

/**
 * Opens a YouTube song from its internal address, asking for a new stream address when YouTube refuses one.
 *
 * About one new address in five only gives the first megabyte and answers 403 to a request for the whole song;
 * the next one for the same song usually works. An address also stops working when the phone changes network, as it is tied to the IP that asked.
 */
@UnstableApi
class YouTubeDataSource(
    private val upstream: DataSource,
    private val resolve: (uri: Uri, fresh: Boolean, itag: Int) -> YouTubeMusic.Audio?,
) : DataSource {

    /** Stream format in use: a new address mid-song must be for the same one, or the bytes do not match. */
    private var itag = 0

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        var refused: IOException? = null
        for (attempt in 0 until YouTubeMusic.ATTEMPTS) {
            val audio = resolve(dataSpec.uri, attempt > 0, itag)
                ?: throw refused ?: IOException("Track not found on YouTube")
            try {
                return upstream.open(dataSpec.withUri(Uri.parse(audio.url))).also { itag = audio.itag }
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                runCatching { upstream.close() }
                if (!YouTubeMusic.isRefusal(e.responseCode)) throw e
                Log.w(TAG, "address refused (${e.responseCode}), asking for another")
                refused = e
            }
        }
        throw refused ?: IOException("Track not found on YouTube")
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = upstream.read(buffer, offset, length)
    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
    override fun close() = upstream.close()

    class Factory(private val resolve: (Uri, Boolean, Int) -> YouTubeMusic.Audio?) : DataSource.Factory {
        private val http = DefaultHttpDataSource.Factory().setUserAgent(YouTubeMusic.UA).setAllowCrossProtocolRedirects(true)
        override fun createDataSource(): DataSource = YouTubeDataSource(http.createDataSource(), resolve)
    }

    private companion object { const val TAG = "YouTubeDataSource" }
}
