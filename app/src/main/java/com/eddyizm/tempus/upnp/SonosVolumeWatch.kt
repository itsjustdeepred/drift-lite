package com.eddyizm.tempus.upnp

import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Drift: the speakers tell us when their volume moves (our sliders, the phone's volume keys, the Sonos app,
 * the buttons on the speaker), so the sheet follows without asking every few seconds.
 * One event subscription per speaker while the sheet is open; [close] drops them all.
 */
class SonosVolumeWatch(ids: Collection<String>, private val onVolume: (String, Int) -> Unit) : AutoCloseable {
    private class Sub(val id: String, val url: String, val events: UpnpEvents) {
        @Volatile var sid: String? = null
    }

    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val subs = mutableListOf<Sub>()
    private var renewal: ScheduledFuture<*>? = null
    @Volatile private var closed = false

    init {
        worker.execute {
            val cp = SonosGroups.controlPoint ?: return@execute
            for (id in ids) {
                if (closed) return@execute
                val d = SonosGroups.devices[id] ?: continue
                val url = d.eventUrls[UpnpDevice.RENDERING_CONTROL] ?: continue
                try {
                    val events = UpnpEvents.open(url) { v -> if (!closed) onVolume(id, v) }
                    val sub = Sub(id, url, events)
                    subs += sub
                    sub.sid = cp.subscribe(url, events.callbackUrl).first
                } catch (e: Exception) {
                    Log.d(TAG, "no volume events from ${d.roomName}", e)
                }
            }
            // a sheet left open longer than the subscription keeps hearing
            renewal = worker.scheduleWithFixedDelay({ renew(cp) }, RENEW_S, RENEW_S, TimeUnit.SECONDS)
        }
    }

    private fun renew(cp: UpnpControlPoint) {
        for (s in subs) {
            if (closed) return
            try {
                s.sid = s.sid?.let { cp.renew(s.url, it).first } ?: cp.subscribe(s.url, s.events.callbackUrl).first
            } catch (e: Exception) {
                s.sid = null
                Log.d(TAG, "volume events renewal refused for ${s.id}", e)
            }
        }
    }

    override fun close() {
        closed = true
        worker.execute {
            renewal?.cancel(false)
            val cp = SonosGroups.controlPoint
            for (s in subs) {
                s.sid?.let { sid -> runCatching { cp?.unsubscribe(s.url, sid) } }
                s.events.close()
            }
            subs.clear()
        }
        worker.shutdown()
    }

    private companion object {
        const val TAG = "SonosVolumeWatch"
        // the speakers grant 300 s
        const val RENEW_S = 120L
    }
}
