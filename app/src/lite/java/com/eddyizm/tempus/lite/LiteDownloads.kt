package com.eddyizm.tempus.lite

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.eddyizm.tempus.App
import com.eddyizm.tempus.R
import com.eddyizm.tempus.util.NetworkUtil
import com.eddyizm.tempus.util.Preferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Drift Lite: a single queue for songs to save on the phone (playlists, ⋮, followed). Two downloads at a time;
 * each song can be cancelled, failed ones can be retried. [items] changes at every step (the Offline tab observes it).
 */
object LiteDownloads {
    /** WAITING: on mobile data with "Download only on Wi-Fi" on; it goes on by itself. */
    enum class S { WAITING, QUEUED, SEARCHING, DOWNLOADING, DONE, NOT_FOUND, FAILED, CANCELLED }
    data class Item(val id: String, val state: S, val progress: Float = 0f, val order: Long = System.nanoTime()) {
        val pending get() = state == S.WAITING || active
        /** Has work to do right now. */
        val active get() = state == S.QUEUED || state == S.SEARCHING || state == S.DOWNLOADING
    }

    private val pool = Executors.newFixedThreadPool(2)
    private val map = ConcurrentHashMap<String, Item>()
    private val cancelled = ConcurrentHashMap.newKeySet<String>()
    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items

    // one lock for "change an item + post the list": two pool threads can no longer post their snapshots out of order
    private val publishLock = Any()

    private fun set(id: String, s: S, p: Float = 0f, force: Boolean = true) = synchronized(publishLock) {
        map[id] = Item(id, s, p, map[id]?.order ?: System.nanoTime())
        publish(force)
    }

    private var lastPublish = 0L
    private fun publish(force: Boolean = true) = synchronized(publishLock) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPublish < 250) return@synchronized
        lastPublish = now
        _items.value = map.values.sortedBy { it.order }
    }

    fun state(id: String): Item? = map[id]

    // which request of a song is the current one: a cancelled request still in the pool must not run next to its retry
    private val requests = ConcurrentHashMap<String, Long>()
    private val counter = java.util.concurrent.atomic.AtomicLong()

    private val prefs get() = App.getInstance().preferences
    private const val KEY_WAITING = "lite_downloads_waiting"

    /** True while downloads must wait for Wi-Fi. */
    fun mustWait(): Boolean = Preferences.isDownloadWifiOnly() && connectivity().isActiveNetworkMetered
    private fun connectivity() = App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    /** What to tell the user after queueing songs. */
    fun startedMessage(): Int = if (mustWait()) R.string.lite_download_waiting_wifi else R.string.lite_download_started

    /** Queues the songs not yet on the phone; returns how many were added. */
    @JvmStatic
    fun enqueue(ids: List<String>): Int {
        val new = ids.distinct().filter { LiteTracks.needsDownload(it) && map[it]?.pending != true }
        new.forEach { submit(it) }
        // keeps the app alive until the queue is empty, also with the screen off
        if (new.isNotEmpty() && !mustWait()) LiteDownloadService.start(App.getContext())
        return new.size
    }

    private fun submit(id: String) {
        val request = counter.incrementAndGet()
        requests[id] = request
        cancelled.remove(id)
        set(id, S.QUEUED)
        pool.execute { if (requests[id] == request) run(id) }
    }

    private fun run(id: String) {
        LiteTracks.sweepPartFiles()
        if (id in cancelled) { set(id, S.CANCELLED); return }
        if (mustWait()) { park(id); return }
        set(id, S.SEARCHING)
        if (!LiteTracks.findVideo(id)) { set(id, if (id in cancelled) S.CANCELLED else S.NOT_FOUND); return }
        if (id in cancelled) { set(id, S.CANCELLED); return }
        set(id, S.DOWNLOADING)
        var parked = false
        var checked = 0L
        val ok = LiteTracks.download(id, cancelled = {
            // Wi-Fi lost half-way: stop here and start again when it is back
            val now = System.currentTimeMillis()
            if (!parked && now - checked > 1000) { checked = now; parked = mustWait() }
            parked || id in cancelled
        }) { p -> set(id, S.DOWNLOADING, p, force = false) }
        when {
            ok -> set(id, S.DONE, 100f)
            id in cancelled -> set(id, S.CANCELLED)
            parked -> park(id)
            else -> set(id, S.FAILED)
        }
    }

    // ------------------------------------------------------------------ waiting for Wi-Fi

    private var watching = false

    private fun park(id: String) {
        set(id, S.WAITING)
        saveWaiting()
        watch()
        // Wi-Fi may have come back between the check and the watch
        if (!mustWait()) resumeWaiting()
    }

    /** Waiting songs are remembered: the app may be closed before Wi-Fi is back. */
    private fun saveWaiting() = synchronized(publishLock) {
        prefs.edit().putStringSet(KEY_WAITING, map.values.filter { it.state == S.WAITING }.map { it.id }.toSet()).apply()
    }

    @Synchronized
    private fun watch() {
        if (watching) return
        watching = runCatching {
            connectivity().registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) resumeWaiting()
                }
            })
        }.isSuccess
    }

    /** Goes on with the waiting songs, if they may be downloaded now (Wi-Fi back, or the setting turned off). */
    fun resumeWaiting() {
        if (mustWait()) return
        val ids = synchronized(publishLock) {
            map.values.filter { it.state == S.WAITING }.sortedBy { it.order }.map { it.id }.onEach { submit(it) }
        }
        if (ids.isEmpty()) return
        saveWaiting()
        LiteDownloadService.start(App.getContext())
    }

    /** App start: songs left waiting for Wi-Fi in an earlier run, and files to save again. */
    fun restore() {
        val ids = prefs.getStringSet(KEY_WAITING, null).orEmpty() + LiteTracks.toResave()
        if (ids.isEmpty() || (!mustWait() && NetworkUtil.isOffline())) return
        enqueue(ids.toList())
        saveWaiting()
    }

    fun cancel(id: String) {
        cancelled.add(id)
        val state = map[id]?.state
        if (state == S.QUEUED || state == S.WAITING) { requests.remove(id); set(id, S.CANCELLED) }
        if (state == S.WAITING) saveWaiting()
    }

    fun cancelAll() = map.values.filter { it.pending }.forEach { cancel(it.id) }

    fun retryFailed() = enqueue(map.values.filter { it.state == S.FAILED || it.state == S.NOT_FOUND || it.state == S.CANCELLED }.map { it.id })

    /** Removes finished items from the list (done, failed, cancelled). */
    fun clearFinished() = synchronized(publishLock) { map.values.filter { !it.pending }.forEach { map.remove(it.id) }; publish() }
}
