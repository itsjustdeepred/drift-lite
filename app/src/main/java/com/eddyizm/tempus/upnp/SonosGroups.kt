package com.eddyizm.tempus.upnp

import android.util.Log
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Drift: what the Sonos players say about their groups, shared by the route list, the device sheet and the player.
 * Every call that reaches a speaker blocks: never on the main thread.
 */
object SonosGroups {
    private const val TAG = "SonosGroups"

    @Volatile var controlPoint: UpnpControlPoint? = null
    @Volatile var groups: List<SonosGroup> = emptyList()
        private set
    /** Sonos renderers seen on the network, by player id. */
    @Volatile var devices: Map<String, UpnpDevice> = emptyMap()
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    fun groupOf(id: String?): SonosGroup? = groups.firstOrNull { it.has(id) }
    fun groupOf(device: UpnpDevice): SonosGroup? = groupOf(device.sonosId)

    /** Speakers playing together with [device], itself included; 1 when alone or not a Sonos. */
    @JvmStatic fun sizeOf(device: UpnpDevice): Int = groupOf(device)?.size ?: 1

    /** Remembers the renderers just found and asks one of them for the groups. */
    fun update(found: Collection<UpnpDevice>) {
        val sonos = found.filter { it.sonosId != null }
        if (sonos.isEmpty()) return
        devices = devices + sonos.associateBy { it.sonosId!! }
        // a scan comes in rounds a second apart: one question per scan is enough
        if (System.currentTimeMillis() - lastRefresh < 5_000) return
        refresh()
    }

    /** Speakers that stopped answering discovery (switched off, left the network): no more calls go to them. */
    fun forget(ids: Collection<String>) {
        if (ids.isEmpty()) return
        devices = devices - ids.toSet()
    }

    @Volatile private var lastRefresh = 0L

    /** Asks the players again, the one that answers first wins. */
    fun refresh(): Boolean {
        val cp = controlPoint ?: return false
        lastRefresh = System.currentTimeMillis()
        for (d in devices.values) {
            val fresh = try { cp.zoneGroups(d) } catch (e: Exception) { Log.d(TAG, "no topology from ${d.roomName}", e); continue }
            if (fresh.isEmpty()) continue
            if (fresh != groups) { groups = fresh; listeners.forEach { it() } }
            return true
        }
        return false
    }

    /** [memberId] starts playing what the group of [coordinatorId] plays, in sync. */
    fun join(memberId: String, coordinatorId: String): Boolean = act { cp ->
        cp.joinGroup(devices[memberId] ?: error("unknown speaker"), coordinatorId)
    }

    fun leave(memberId: String): Boolean = act { cp -> cp.leaveGroup(devices[memberId] ?: error("unknown speaker")) }

    fun volume(id: String): Int? = runCatching { devices[id]?.let { controlPoint?.volume(it) } }.getOrNull()
    fun setVolume(id: String, v: Int) { runCatching { devices[id]?.let { controlPoint?.setVolume(it, v) } } }
    fun groupVolume(coordinatorId: String): Int? = runCatching { devices[coordinatorId]?.let { controlPoint?.groupVolume(it) } }.getOrNull()
    fun setGroupVolume(coordinatorId: String, v: Int) { runCatching { devices[coordinatorId]?.let { controlPoint?.setGroupVolume(it, v) } } }

    private fun act(call: (UpnpControlPoint) -> Unit): Boolean {
        val cp = controlPoint ?: return false
        return try {
            call(cp)
            // the players take a moment to agree on the new topology
            Thread.sleep(600)
            refresh()
            true
        } catch (e: Exception) {
            Log.w(TAG, "group change refused", e)
            false
        }
    }
}
