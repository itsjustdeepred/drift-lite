package com.eddyizm.tempus.helper


import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * YouTube Music from the phone, no server (NewPipeExtractor): Drift Lite plays everything from it, Drift the songs
 * you do not have yet. Looks the song up among YouTube
 * Music "songs" and returns the audio stream URL. All blocking: never on the main thread.
 */
object YouTubeMusic {
    private const val TAG = "YouTubeMusic"
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

    val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    private object Dl : Downloader() {
        override fun execute(r: Request): Response {
            val b = okhttp3.Request.Builder().url(r.url()).method(r.httpMethod(), r.dataToSend()?.toRequestBody())
            r.headers().forEach { (k, v) -> v.forEach { b.addHeader(k, it) } }
            b.header("User-Agent", UA)
            http.newCall(b.build()).execute().use { resp ->
                if (resp.code == 429) throw ReCaptchaException("reCaptcha", r.url())
                return Response(resp.code, resp.message, resp.headers.toMultimap(), resp.body.string(), resp.request.url.toString())
            }
        }
    }

    @Volatile private var ready = false
    private fun init() {
        if (ready) return
        synchronized(this) {
            if (ready) return
            val c = com.eddyizm.tempus.helper.DriftCountry.get()
            NewPipe.init(Dl, Localization(java.util.Locale.getDefault().language.ifEmpty { "en" }, c), ContentCountry(c))
            ready = true
        }
    }

    data class Audio(val url: String, val ext: String, val mime: String, val bitrate: Int, val itag: Int = 0)

    /** Addresses tried for one song before giving up (each new one fails about one time in five). */
    const val ATTEMPTS = 6

    /** YouTube refuses the address itself: another one for the same song may work. */
    fun isRefusal(code: Int) = code == 403 || code == 404 || code == 410

    /** Videos YouTube will not give us (made for kids, removed, blocked here) in this run: another one is searched. */
    private val unavailable = ConcurrentHashMap.newKeySet<String>()
    fun isUnavailable(videoId: String) = videoId in unavailable

    /** Stream of a song, moving on to the next matching video when one is not available. [videoFor] skips those. */
    fun audioOf(videoFor: () -> String?, fresh: Boolean, preferAac: Boolean, itag: Int = 0): Audio? {
        repeat(3) {
            val v = videoFor() ?: return null
            audio(v, fresh, preferAac, itag)?.let { return it }
            if (!isUnavailable(v)) return null
        }
        return null
    }

    /**
     * Checks the address and asks for another while YouTube refuses it, for prefetching. The whole song is
     * requested and dropped at once: a refused address still gives its first megabyte, so a small request passes.
     */
    fun working(get: (fresh: Boolean) -> Audio?): Audio? {
        for (attempt in 0 until ATTEMPTS) {
            val a = get(attempt > 0) ?: return null
            val code = http.newCall(okhttp3.Request.Builder().url(a.url).header("User-Agent", UA).header("Range", "bytes=0-").build())
                .execute().use { it.code }
            if (!isRefusal(code)) return a
        }
        return null
    }

    /** A piece of a song: small enough that YouTube sends it at full speed. */
    private const val PIECE = 512 * 1024L

    /**
     * Saves a song to [file] piece by piece. Asked for the whole song at once, YouTube sends it slowly and often
     * cuts the connection; and some addresses stop after the first megabyte. After a failure it goes on from
     * where it was with a new address for the same format. Returns the stream saved, or null if it gave up.
     */
    fun save(file: java.io.File, cancelled: () -> Boolean, progress: (Float) -> Unit, get: (fresh: Boolean, itag: Int) -> Audio?): Audio? {
        var audio = get(false, 0) ?: return null
        var done = 0L
        var total = -1L
        var failures = 0
        java.io.RandomAccessFile(file, "rw").use { out ->
            out.setLength(0)
            while (total < 0 || done < total) {
                if (cancelled()) return null
                try {
                    val req = okhttp3.Request.Builder().url(audio.url).header("User-Agent", UA)
                        .header("Range", "bytes=$done-${done + PIECE - 1}").build()
                    http.newCall(req).execute().use { r ->
                        // another video, shorter than what is saved already: from the start
                        if (r.code == 416 && done > 0) {
                            done = 0
                            total = -1
                            out.setLength(0)
                            return@use
                        }
                        if (r.code != 206) throw java.io.IOException("HTTP ${r.code}")
                        val size = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: throw java.io.IOException("no size")
                        if (total >= 0 && size != total) done = 0L.also { total = -1 } // not the same file any more: from the start
                        else {
                            total = size
                            out.seek(done)
                            val buf = ByteArray(64 * 1024)
                            r.body.byteStream().use { input ->
                                while (true) {
                                    if (cancelled()) return null
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    done += n
                                    failures = 0
                                }
                            }
                            progress(done * 100f / total)
                        }
                    }
                } catch (e: java.io.IOException) {
                    if (++failures >= ATTEMPTS) { Log.w(TAG, "save: gave up at $done of $total", e); return null }
                    Log.w(TAG, "save: $e at $done of $total, going on with another address")
                    // a moment without network must not lose the song: each try waits a little longer
                    if (!pause(1000L shl (failures - 1).coerceAtMost(3), cancelled)) return null
                    get(true, audio.itag)?.let { audio = it }
                }
            }
        }
        return audio
    }

    /** False if cancelled meanwhile. */
    private fun pause(ms: Long, cancelled: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cancelled()) return false; Thread.sleep(100) }
        return true
    }

    private val VIDEO_ID = Regex("""[?&]v=([A-Za-z0-9_-]{11})""")
    private val audioCache = ConcurrentHashMap<String, Pair<Audio, Long>>()
    private const val AUDIO_TTL_MS = 3 * 3600_000L
    private const val AUDIO_CACHE_MAX = 200

    /** Stores a stream address; expired ones are dropped and the cache never grows past [AUDIO_CACHE_MAX]. */
    private fun cacheAudio(key: String, a: Audio) {
        val now = System.currentTimeMillis()
        val entries = audioCache.entries.iterator()
        while (entries.hasNext()) if (now - entries.next().value.second >= AUDIO_TTL_MS) entries.remove()
        if (audioCache.size >= AUDIO_CACHE_MAX) {
            audioCache.entries.sortedBy { e -> e.value.second }.take(audioCache.size - AUDIO_CACHE_MAX + 1).forEach { e -> audioCache.remove(e.key) }
        }
        audioCache[key] = a to now
    }

    /** Matching rule version: videos found with an older rule are searched again. */
    const val FIND_VERSION = 3

    /**
     * id of the right YouTube Music video, or null. The title alone is not enough (searching "Numb Linkin Park"
     * YouTube lists a "Numb" by another artist first): the artist must match, the duration picks between versions.
     */
    fun find(title: String, artist: String, duration: Int): String? = try {
        init()
        val t = TextMatch.norm(title)
        val a = TextMatch.artists(artist)
        fun best(q: String): Pair<Double, StreamInfoItem>? {
            val s = ServiceList.YouTube.getSearchExtractor(q, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), "")
            s.fetchPage()
            return s.initialPage.items.filterIsInstance<StreamInfoItem>().take(12).mapNotNull { i ->
                val known = VIDEO_ID.find(i.url)?.groupValues?.get(1)
                if (known != null && isUnavailable(known)) return@mapNotNull null
                val up = TextMatch.norm(i.uploaderName ?: "")
                val artistOk = up.isNotEmpty() && a.any { ar -> up == ar || up.contains(ar) || ar.contains(up) }
                if (!artistOk && a.isNotEmpty()) return@mapNotNull null
                val name = TextMatch.norm(i.name)
                var score = when { name == t -> 6.0; name.startsWith(t) || t.startsWith(name) -> 3.0; name.contains(t) || t.contains(name) -> 1.5; else -> return@mapNotNull null }
                if (duration > 0 && i.duration > 0) {
                    val d = abs(i.duration - duration)
                    score += when { d <= 2 -> 4.0; d <= 6 -> 3.0; d <= 15 -> 1.0; d <= 40 -> -1.0; else -> -4.0 }
                }
                // a concert recording only for a concert recording
                if (TextMatch.isLive(i.name) != TextMatch.isLive(title)) score -= 2.5
                score to i
            }.maxByOrNull { it.first }
        }
        // one failed request (network, YouTube hiccup) must not lose the song: each query is tried on its own,
        // and the plain title is a last try (the artist check above still applies)
        fun safe(q: String) = runCatching { best(q) }.onFailure { Log.w(TAG, "query $q", it) }.getOrNull()
        val hit = safe("$title $artist")?.takeIf { it.first >= 6 } ?: safe("$artist $title") ?: safe(title)
            ?: run { Thread.sleep(800); safe("$title $artist") }
        hit?.second?.let { VIDEO_ID.find(it.url)?.groupValues?.get(1) }
    } catch (e: Exception) { Log.w(TAG, "find $artist - $title", e); null }

    /**
     * Best audio stream (usually Opus 160 kbps); the URL expires after a few hours.
     * [preferAac]: the AAC/M4A stream instead, for speakers that do not play Opus (Sonos, most DLNA).
     * [itag]: only this format (0 = any), to go on with a song already started.
     */
    fun audio(videoId: String, fresh: Boolean = false, preferAac: Boolean = false, itag: Int = 0): Audio? {
        val key = if (preferAac) "$videoId:aac" else videoId
        audioCache[key]?.let { (a, t) -> if (!fresh && (itag == 0 || a.itag == itag) && System.currentTimeMillis() - t < AUDIO_TTL_MS) return a }
        return try {
            init()
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            val all = info.audioStreams.filter { it.content.isNotEmpty() && it.isUrl }
            val pool = if (preferAac) all.filter { it.format?.suffix == "m4a" }.ifEmpty { all } else all
            val best = (if (itag != 0) all.firstOrNull { it.itag == itag } else pool.maxByOrNull { it.averageBitrate }) ?: return null
            val f = best.format
            Audio(best.content, f?.suffix ?: "webm", f?.mimeType ?: "audio/webm", best.averageBitrate, best.itag).also { cacheAudio(key, it) }
        } catch (e: ContentNotAvailableException) {
            Log.w(TAG, "video $videoId not available", e)
            unavailable.add(videoId)
            null
        } catch (e: Exception) { Log.w(TAG, "audio $videoId", e); null }
    }
}
