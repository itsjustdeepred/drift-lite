package com.eddyizm.tempus.helper

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * A tiny HTTP server on the local network, so speakers (Sonos, DLNA) can play YouTube songs.
 * The speaker asks for http://<phone>:<port>/t/<key>?format=m4a; the phone resolves the AAC stream
 * (Sonos does not play Opus) and relays it, forwarding Range requests so seeking works.
 */
object SpeakerRelay {
    private const val TAG = "SpeakerRelay"
    @Volatile private var socket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()
    private val KEY = Regex("[0-9A-Za-z_-]{1,40}")

    /** Finds the AAC stream for a key (blocking); each app sets it before the first [urlFor]. */
    @Volatile var resolver: (key: String, fresh: Boolean) -> YouTubeMusic.Audio? = { _, _ -> null }

    /** Address a renderer on the LAN can fetch for the song [key], or null without a LAN address. */
    @JvmStatic
    fun urlFor(key: String): String? {
        if (!key.matches(KEY)) return null
        val addr = lanAddress() ?: return null
        val port = ensureStarted(addr) ?: return null
        return "http://${addr.hostAddress}:$port/t/$key?format=m4a"
    }

    /** Stops listening (speaker session over, app closing). The next [urlFor] starts it again on a new port. */
    @JvmStatic
    @Synchronized
    fun stop() {
        socket?.let { s -> runCatching { s.close() } }
        socket = null
    }

    /** Listens on the LAN address only (not on mobile data or VPN interfaces); every interface if that bind fails. */
    @Synchronized
    private fun ensureStarted(addr: InetAddress): Int? {
        socket?.takeIf { !it.isClosed }?.let { s ->
            // still good if it listens everywhere or on the current address; after a network change it is rebound
            if (s.inetAddress.isAnyLocalAddress || s.inetAddress == addr) return s.localPort
            runCatching { s.close() }
        }
        return try {
            val s = runCatching { ServerSocket(0, 50, addr) }.getOrElse { Log.w(TAG, "bind $addr", it); ServerSocket(0) }
            socket = s
            Thread({ acceptLoop(s) }, "speaker-relay").apply { isDaemon = true }.start()
            s.localPort
        } catch (e: Exception) { Log.w(TAG, "start", e); null }
    }

    private fun acceptLoop(s: ServerSocket) {
        var failures = 0
        while (!s.isClosed) {
            val c = try { s.accept() } catch (e: Exception) {
                if (s.isClosed) break
                // a lasting error must not spin: back off, then give up (the next urlFor() opens a new socket)
                if (++failures >= 5) { Log.w(TAG, "accept: giving up", e); runCatching { s.close() }; break }
                if (runCatching { Thread.sleep(200L * failures) }.isFailure) break
                continue
            }
            failures = 0
            pool.execute { runCatching { handle(c) }.onFailure { Log.w(TAG, "request", it) }; runCatching { c.close() } }
        }
    }

    private fun handle(c: Socket) {
        c.soTimeout = 30_000
        val reader = BufferedReader(InputStreamReader(c.getInputStream()))
        val request = reader.readLine() ?: return
        val headers = generateSequence { reader.readLine()?.takeIf { it.isNotEmpty() } }
            .mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim() } }.toMap()
        val parts = request.split(' ')
        val method = parts.getOrNull(0) ?: return
        val path = parts.getOrNull(1)?.substringBefore('?') ?: return
        val out = c.getOutputStream()
        val key = path.removePrefix("/t/")
        // YouTube refuses some addresses from the start: another one for the same song usually works
        var audio: YouTubeMusic.Audio? = null
        var answer: okhttp3.Response? = null
        if (path.startsWith("/t/") && key.matches(KEY)) for (attempt in 0 until YouTubeMusic.ATTEMPTS) {
            audio = resolver(key, attempt > 0) ?: break
            answer?.close()
            answer = YouTubeMusic.http.newCall(okhttp3.Request.Builder().url(audio.url).header("User-Agent", YouTubeMusic.UA)
                .apply { headers["range"]?.let { header("Range", it) } }.build()).execute()
            if (!YouTubeMusic.isRefusal(answer.code)) break
        }
        if (audio == null || answer == null) {
            answer?.close()
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); out.flush(); return
        }
        answer.use { r ->
            val sb = StringBuilder("HTTP/1.1 ${r.code} ${if (r.code == 206) "Partial Content" else "OK"}\r\n")
            sb.append("Content-Type: ").append(audio.mime).append("\r\n")
            sb.append("Accept-Ranges: bytes\r\n")
            r.header("Content-Length")?.let { sb.append("Content-Length: ").append(it).append("\r\n") }
            r.header("Content-Range")?.let { sb.append("Content-Range: ").append(it).append("\r\n") }
            sb.append("Connection: close\r\n\r\n")
            out.write(sb.toString().toByteArray())
            if (method != "HEAD") r.body.byteStream().use { it.copyTo(out, 64 * 1024) }
            out.flush()
        }
    }

    /**
     * IPv4 address of the phone on the network the speakers are on: Wi-Fi or Ethernet as Android reports them. Mobile
     * data and VPNs often have a private address too, which a speaker cannot reach.
     */
    private fun lanAddress(): Inet4Address? = wifiAddress() ?: runCatching {
        // the phone's own hotspot is not among Android's networks
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isVirtual && isLanName(it.name) }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
    }.getOrNull()

    @Suppress("DEPRECATION") // allNetworks: Wi-Fi may not be the default network (VPN, no internet)
    private fun wifiAddress(): Inet4Address? = runCatching {
        val cm = com.eddyizm.tempus.App.getContext().getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        cm.allNetworks.filter { n ->
            val caps = cm.getNetworkCapabilities(n)
            caps != null && !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) &&
                (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET))
        }.flatMap { cm.getLinkProperties(it)?.linkAddresses.orEmpty() }.map { it.address }
            .filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }
    }.getOrNull()

    private val NOT_LAN = Regex("^(rmnet|r_rmnet|ccmni|pdp|ppp|tun|tap|wg|ipsec|clat|v4-).*")
    /** False for the interfaces of mobile data and VPNs. */
    internal fun isLanName(name: String): Boolean = !NOT_LAN.matches(name)
}
