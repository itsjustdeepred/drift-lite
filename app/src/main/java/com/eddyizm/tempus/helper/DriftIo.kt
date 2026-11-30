package com.eddyizm.tempus.helper

import android.util.Log
import com.google.gson.Gson
import java.io.File
import java.lang.reflect.Type
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * One place for short background work started from the screens (a lookup, a save): threads are reused and named,
 * instead of a bare `Thread { }` at every call site.
 */
object DriftIo {
    private val count = AtomicInteger()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "drift-io-${count.incrementAndGet()}").apply { isDaemon = true } }

    /** Runs [block] off the main thread; an exception is logged, never thrown into the pool. */
    @JvmStatic
    fun run(block: () -> Unit) {
        pool.execute { try { block() } catch (e: Throwable) { Log.w("DriftIo", "background work failed", e) } }
    }
}

/**
 * A JSON file read and written as a whole (playlists, queues, caches). Reads tolerate a missing or damaged file,
 * writes are atomic (see [writeTextAtomic]) and serialized, and a failure is logged instead of passing unseen.
 * The [type] comes from the caller's own `object : TypeToken<...>() {}`: built here it would be erased by R8.
 */
class JsonFile<T>(private val file: () -> File, private val type: Type, private val gson: Gson = Gson()) {
    @Synchronized
    fun read(): T? = try {
        val f = file()
        if (f.isFile) gson.fromJson<T>(f.readText(), type) else null
    } catch (e: Exception) { Log.w(TAG, "read ${file().name}", e); null }

    @Synchronized
    fun write(value: T) {
        try { file().writeTextAtomic(gson.toJson(value)) } catch (e: Exception) { Log.w(TAG, "write ${file().name}", e) }
    }

    @Synchronized
    fun delete() { runCatching { file().delete() } }

    private companion object { const val TAG = "JsonFile" }
}
