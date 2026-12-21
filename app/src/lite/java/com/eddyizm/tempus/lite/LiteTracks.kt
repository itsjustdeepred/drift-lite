package com.eddyizm.tempus.lite

import com.eddyizm.tempus.helper.YouTubeMusic

import com.eddyizm.tempus.helper.TextMatch

import android.net.Uri
import android.util.Log
import com.eddyizm.tempus.App
import com.eddyizm.tempus.subsonic.models.Child
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Drift Lite: songs not in the library that come from YouTube. Each song has a stable id
 * "yt:<hash of artist+title>" (see [LiteIds]); the index (title, artist, matched video, offline file) is on disk,
 * so the queue is restored even after a restart. The stream is resolved only when playback starts (ytm://).
 */
object LiteTracks {
    private const val TAG = "LiteTracks"
    const val PREFIX = "yt:"
    const val SCHEME = "ytm"

    data class T(val id: String, val title: String, val artist: String, @Volatile var duration: Int, @Volatile var cover: String?,
                 @Volatile var videoId: String? = null, @Volatile var file: String? = null, @Volatile var algo: Int = 0,
                 @Volatile var liked: Long = 0, @Volatile var plays: Int = 0, @Volatile var lastPlay: Long = 0,
                 /** Last time the entry was registered or read (0 in indexes written before this field existed). */
                 @Volatile var seen: Long = 0,
                 /** The file may hold another song (see [load]): save it again. */
                 @Volatile var resave: Boolean = false)

    private val ctx get() = App.getContext()
    private val dir get() = File(ctx.filesDir, "lite").apply { mkdirs() }
    private val indexFile get() = File(dir, "tracks.json")
    /** Folder of songs saved offline (app-private: removed on uninstall). */
    val musicDir: File get() = File(ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_MUSIC) ?: File(ctx.filesDir, "music"), "Drift").apply { mkdirs() }

    private val gson = Gson()
    // songs with a file on the phone (id -> file time): the disk is checked once at load, then kept current by
    // download/delete, so lists and rows never stat files while drawing
    private val downloadedAt = ConcurrentHashMap<String, Long>()
    private val map: ConcurrentHashMap<String, T> by lazy { ConcurrentHashMap<String, T>().also { load(it); flushOnBackground() } }

    private fun load(m: ConcurrentHashMap<String, T>) {
        runCatching {
            val list: List<T?> = gson.fromJson(indexFile.readText(), object : TypeToken<List<T?>>() {}.type)
            list.filter { valid(it) }.forEach { m[it!!.id] = it }
        }
        // up to 1.3.1 long titles could be saved over each other: which song such a file holds is unknown, so each is saved
        // again. The old file stays until then: it may be all there is without a network.
        val shared = m.values.filter { it.file != null }.groupBy { it.file }.values.filter { it.size > 1 }.flatten()
        if (shared.any { !it.resave }) { shared.forEach { it.resave = true }; persist() }
        downloadedAt.clear()
        m.values.forEach { t -> t.file?.let { File(it) }?.takeIf { it.isFile }?.let { downloadedAt[t.id] = it.lastModified() } }
        // entries from before "seen" existed start their clock now
        val now = System.currentTimeMillis()
        m.values.forEach { if (it.seen == 0L) it.seen = now }
        runCatching { writer.schedule(Runnable { prune() }, 30, TimeUnit.SECONDS) }
    }

    private const val PRUNE_ABOVE = 2000
    private const val PRUNE_AFTER_MS = 45L * 24 * 3600 * 1000

    /**
     * Every search result that was opened or played once enters the index and would stay forever. When it grows past
     * [PRUNE_ABOVE], entries not touched for 45 days go, unless they are liked, played, saved offline or in a playlist.
     */
    private fun prune() {
        if (map.size <= PRUNE_ABOVE) return
        val keep = runCatching { LitePlaylists.all().flatMap { it.tracks }.toHashSet() }.getOrNull() ?: return
        val limit = System.currentTimeMillis() - PRUNE_AFTER_MS
        val gone = map.values.filter { it.liked == 0L && it.plays == 0 && it.file == null && it.seen < limit && it.id !in keep }
        if (gone.isEmpty()) return
        gone.forEach { map.remove(it.id) }
        Log.i(TAG, "pruned ${gone.size} unused entries, ${map.size} left")
        persist()
    }

    /** Marks an entry as in use; written with the next change (not worth a write of its own more than once a day). */
    private fun touch(t: T) {
        val now = System.currentTimeMillis()
        if (now - t.seen > 24L * 3600 * 1000) { t.seen = now; persist() }
    }

    /** Index for the backup (without file paths, which are meaningless on another phone). */
    fun exportJson(): String = gson.toJson(map.values.map { it.copy(file = null) })
    fun importJson(json: String) {
        val list: List<T> = (gson.fromJson<List<T?>>(json, object : TypeToken<List<T?>>() {}.type) ?: emptyList()).filter { valid(it) }.map { it!! }
        list.forEach { t -> map[t.id] = t.copy(file = map[t.id]?.file, liked = maxOf(t.liked, map[t.id]?.liked ?: 0)) }
        persistNow()
    }

    // The index is written by one background thread, at most about once a second: callers (often the main thread)
    // only mark it dirty. A change made while a write is running marks it dirty again, so nothing is lost.
    private const val PERSIST_DELAY_MS = 1000L
    private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "lite-tracks-writer").apply { isDaemon = true } }
    private val dirty = AtomicBoolean(false)
    private val scheduled = AtomicBoolean(false)

    private fun persist() {
        dirty.set(true)
        if (scheduled.compareAndSet(false, true)) {
            runCatching { writer.schedule(Runnable { scheduled.set(false); writeIfDirty() }, PERSIST_DELAY_MS, TimeUnit.MILLISECONDS) }
                .onFailure { scheduled.set(false) }
        }
    }

    /** Writes pending changes right away, on the writer thread (app going to background, a finished download). */
    fun flush() {
        if (dirty.get()) runCatching { writer.execute { writeIfDirty() } }
    }

    /** Writes on the calling thread (restore: the caller needs the file on disk when it returns). */
    private fun persistNow() { dirty.set(true); writeIfDirty() }

    @Synchronized
    private fun writeIfDirty() {
        if (!dirty.compareAndSet(true, false)) return
        runCatching {
            val tmp = File(dir, "tracks.json.tmp")
            tmp.writeText(gson.toJson(map.values.toList()))
            if (!tmp.renameTo(indexFile)) throw java.io.IOException("rename failed")
        }.onFailure { dirty.set(true); Log.w(TAG, "persist", it) }
    }

    /** Pending changes are written as soon as the app leaves the screen, without waiting for the delay. */
    private fun flushOnBackground() {
        runCatching {
            App.getInstance().registerComponentCallbacks(object : android.content.ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) { if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) flush() }
                override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit
                @Deprecated("Deprecated in Java") override fun onLowMemory() = Unit
            })
        }
    }

    @Suppress("SENSELESS_COMPARISON")
    private fun valid(t: T?) = t != null && t.id != null && t.title != null && t.artist != null && t.id.startsWith(PREFIX)

    @JvmStatic fun isLite(id: String?) = id != null && id.startsWith(PREFIX)

    /** Covers read from Spotify belong to the playlist, not to the song: a stand-in until the song's own is found. */
    private fun isStandIn(cover: String?) = cover == null || "scdn.co" in cover || "spotifycdn.com" in cover

    fun needsCover(id: String): Boolean = map[id]?.let { isStandIn(it.cover) } == true

    fun setCover(id: String, cover: String) {
        val t = map[id] ?: return
        t.cover = cover
        persist()
    }

    /** Registers (or finds) the song and returns its id. */
    @JvmOverloads
    @Synchronized
    fun register(title: String, artist: String, duration: Int, cover: String?, videoId: String? = null): String {
        val id = LiteIds.resolve(title, artist) { i -> map[i]?.let { it.title to it.artist } }
        val old = map[id]
        if (old == null) {
            map[id] = T(id, title, artist, maxOf(duration, 0), cover, videoId, algo = if (videoId != null) YouTubeMusic.FIND_VERSION else 0,
                seen = System.currentTimeMillis())
            persist()
            return id
        }
        // changed in place: a search or a download of this song may be holding the entry
        var changed = false
        if (cover != null && cover != old.cover && isStandIn(old.cover) && (old.cover == null || !isStandIn(cover))) { old.cover = cover; changed = true }
        if (old.duration <= 0 && duration > 0) { old.duration = duration; changed = true }
        if (old.videoId == null && videoId != null) { old.videoId = videoId; old.algo = YouTubeMusic.FIND_VERSION; changed = true }
        if (changed) persist()
        touch(old)
        return id
    }

    /** Heart: liked songs stay on the phone ("Liked" list). */
    @JvmStatic
    fun setLiked(id: String, liked: Boolean) {
        val t = map[id] ?: return
        t.liked = if (liked) System.currentTimeMillis() else 0
        persist()
    }

    @JvmStatic fun isLiked(id: String) = (map[id]?.liked ?: 0) > 0

    /** A play that counted (past half the song): feeds "Most played" on Home. */
    @JvmStatic
    fun countPlay(id: String?) {
        val t = map[id ?: return] ?: return
        t.plays += 1; t.lastPlay = System.currentTimeMillis(); persist()
    }

    /** Most played songs, most recent first among equals. */
    fun mostPlayed(limit: Int = 20): List<T> = map.values.filter { it.plays > 0 }
        .sortedWith(compareByDescending<T> { it.plays }.thenByDescending { it.lastPlay }).take(limit)

    fun liked(): List<T> = map.values.filter { it.liked > 0 }.sortedByDescending { it.liked }

    /** Songs saved on the phone, most recent first (from memory: no disk access). */
    fun downloaded(): List<T> = map.values.mapNotNull { t -> downloadedAt[t.id]?.let { at -> t to at } }
        .sortedByDescending { it.second }.map { it.first }

    fun get(id: String): T? = map[id]?.also { touch(it) }

    /** From memory: cheap enough for list rows. */
    fun isDownloaded(id: String): Boolean = map.containsKey(id) && downloadedAt.containsKey(id)

    /** The song as a Child, to queue like any other. */
    @JvmStatic
    fun child(id: String): Child? {
        val t = map[id] ?: return null
        val file = t.file?.takeIf { downloadedAt.containsKey(id) }
        return Child(id).apply {
            title = t.title; artist = t.artist; album = "YouTube"; duration = t.duration.takeIf { it > 0 }
            coverArtId = t.cover; path = file; suffix = file?.substringAfterLast('.')
            starred = if (t.liked > 0) java.util.Date(t.liked) else null
            isVideo = false
        }
    }

    /** Offline file if present, otherwise ytm://id ([resolve] resolves it when the player opens the stream). */
    @JvmStatic
    fun uri(id: String): Uri {
        map[id]?.file?.let {
            val f = File(it)
            if (f.isFile) return Uri.fromFile(f)
            downloadedAt.remove(id)  // removed from outside the app: stream it again
        }
        return Uri.Builder().scheme(SCHEME).authority(id.removePrefix(PREFIX)).build()
    }

    /** From ytm://hash to the real stream (blocking, on the player thread). */
    fun resolve(uri: Uri, fresh: Boolean, itag: Int): YouTubeMusic.Audio? = audioFor(PREFIX + uri.authority, fresh, itag = itag)

    private fun videoFor(t: T): String? {
        // already saved offline: keep that file; otherwise search again if the rule changed
        t.videoId?.let { if (!YouTubeMusic.isUnavailable(it) && (t.algo >= YouTubeMusic.FIND_VERSION || t.file != null)) return it }
        val v = YouTubeMusic.find(t.title, t.artist, t.duration) ?: return null
        t.videoId = v
        t.algo = YouTubeMusic.FIND_VERSION
        persist()
        return v
    }

    fun audioFor(id: String, fresh: Boolean = false, preferAac: Boolean = false, itag: Int = 0): YouTubeMusic.Audio? {
        val t = map[id] ?: return null
        return YouTubeMusic.audioOf({ videoFor(t) }, fresh, preferAac, itag)
    }

    private val prefetcher = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val prefetched = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    /**
     * Resolves the next songs in the queue (video + stream address) in the background, so a skip or a tap
     * on them plays at once. Offline songs and songs resolved in the last hours are left alone.
     */
    fun prefetchNext(player: androidx.media3.common.Player, count: Int = 3) {
        val start = player.currentMediaItemIndex
        if (start < 0) return
        val ids = (start until minOf(start + 1 + count, player.mediaItemCount))
            .map { player.getMediaItemAt(it).mediaId }
            .filter { isLite(it) && !isDownloaded(it) && prefetched.add(it) }
        if (prefetched.size > 200) synchronized(prefetched) { prefetched.clear() }
        ids.forEach { id -> prefetcher.execute {
            // not found or no network: tried again at the next song change
            if (runCatching { YouTubeMusic.working { fresh -> audioFor(id, fresh) } }.getOrNull() == null) prefetched.remove(id)
        } }
    }

    /** true if the song has a matching video (searches for it if needed). */
    fun findVideo(id: String): Boolean = map[id]?.let { videoFor(it) } != null

    private fun safe(s: String) = s.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), " ").replace(Regex("\\s+"), " ").trim().take(60)

    /** The end of the id keeps apart songs whose long names start the same (movements, acts). */
    private fun fileName(t: T) = safe("${t.artist} - ${t.title}") + " [" + t.id.takeLast(8) + "]"

    private var swept = false

    /** Leftovers of downloads cut short (app killed): removed once, before the first download of this run starts. */
    @Synchronized
    fun sweepPartFiles() {
        if (swept) return
        swept = true
        runCatching { musicDir.listFiles { f -> f.isFile && f.name.endsWith(".part") }?.forEach { it.delete() } }
            .onFailure { Log.w(TAG, "sweep", it) }
    }

    /** Downloaded, but the file may hold another song: to be saved again. */
    fun toResave(): List<String> = map.values.filter { it.resave && it.file != null }.map { it.id }

    /** False if the song is on the phone and its file is the right one. */
    fun needsDownload(id: String): Boolean = !isDownloaded(id) || map[id]?.resave == true

    /** Deletes a file no song uses any more. */
    private fun discard(path: String) { if (map.values.none { it.file == path }) File(path).delete() }

    /** Saves the song to the phone. [progress] 0..100. */
    fun download(id: String, cancelled: () -> Boolean = { false }, progress: (Float) -> Unit): Boolean {
        if (!needsDownload(id)) return true
        val t = map[id] ?: return false
        val part = File(musicDir, safe(id) + ".part")
        try {
            val a = YouTubeMusic.save(part, cancelled, progress) { fresh, itag -> audioFor(id, fresh, itag = itag) }
            val out = File(musicDir, fileName(t) + "." + (a?.ext ?: ""))
            if (a == null || !part.renameTo(out)) { part.delete(); return false }
            val entry = map[id] ?: t  // a restore may have replaced it meanwhile
            val before = entry.file
            entry.file = out.path
            entry.resave = false
            if (before != null && before != out.path) discard(before)
            downloadedAt[id] = out.lastModified()
            persist(); flush()
            progress(100f)
            return true
        } catch (e: Exception) {
            Log.w(TAG, "download $id", e)
            part.delete()
            return false
        }
    }

    fun delete(id: String) {
        val t = map[id] ?: return
        downloadedAt.remove(id)
        val path = t.file
        t.file = null
        t.resave = false
        persist()
        // the file is removed off the calling (main) thread
        if (path != null) runCatching { writer.execute { discard(path) } }
    }
}
