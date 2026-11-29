package com.eddyizm.tempus.helper

import com.eddyizm.tempus.App
import com.google.gson.JsonParser
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Suggestions under the search field: recent searches, then what you already have (library or server),
 * then the online catalog for what you don't. Recent searches stay on the phone.
 */
object SearchSuggest {
    enum class Kind { RECENT, LOCAL, ONLINE }
    enum class What { QUERY, ARTIST, SONG, ALBUM }

    /** [query] is what goes in the field when picked; [label]/[artist] are what the row shows. */
    data class S(val label: String, val artist: String?, val what: What, val kind: Kind) {
        val query: String get() = if (what == What.SONG || what == What.ALBUM) listOfNotNull(label, artist).joinToString(" ") else label
        val key: String get() = TextMatch.norm(query)
    }

    private const val PREF = "search_history"
    private const val MAX_HISTORY = 30
    private val http by lazy { OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build() }

    private val prefs get() = App.getInstance().preferences

    fun recent(): List<String> = prefs.getString(PREF, null)?.split('\n')?.filter { it.isNotBlank() }.orEmpty()

    fun remember(q: String) {
        val t = q.trim().replace('\n', ' ')
        if (t.length < 2) return
        val k = TextMatch.norm(t)
        val list = listOf(t) + recent().filter { TextMatch.norm(it) != k }
        prefs.edit().putString(PREF, list.take(MAX_HISTORY).joinToString("\n")).apply()
    }

    fun forget(q: String) {
        val k = TextMatch.norm(q)
        prefs.edit().putString(PREF, recent().filter { TextMatch.norm(it) != k }.joinToString("\n")).apply()
    }

    /** Every word typed starts a word of [text] (the last one may still be half typed). */
    fun matches(q: String, text: String): Boolean {
        val words = TextMatch.norm(text).split(' ')
        val typed = TextMatch.norm(q).split(' ').filter { it.isNotEmpty() }
        return typed.isNotEmpty() && typed.all { t -> words.any { it.startsWith(t) } }
    }

    /** Recent searches matching [q]; all of them (newest first) when [q] is empty. */
    fun recentFor(q: String, max: Int = 3): List<S> =
        (if (q.isBlank()) recent() else recent().filter { matches(q, it) && TextMatch.norm(it) != TextMatch.norm(q) })
            .take(max).map { S(it, null, What.QUERY, Kind.RECENT) }

    /** Deezer's public search: artists, songs and albums close to what was typed. Empty when offline. */
    fun online(q: String, max: Int = 6): List<S> = runCatching {
        val url = "https://api.deezer.com/search".toHttpUrl().newBuilder().addQueryParameter("q", q).addQueryParameter("limit", "15").build()
        val body = http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { if (it.isSuccessful) it.body.string() else null }
            ?: return emptyList()
        val data = JsonParser.parseString(body).asJsonObject.getAsJsonArray("data") ?: return emptyList()
        val out = mutableListOf<S>()
        data.map { it.asJsonObject }.forEach { o ->
            val title = o["title"]?.asString ?: return@forEach
            val artist = o.getAsJsonObject("artist")?.get("name")?.asString
            val album = o.getAsJsonObject("album")?.get("title")?.asString
            if (artist != null && matches(q, artist)) out += S(artist, null, What.ARTIST, Kind.ONLINE)
            if (album != null && album != title && matches(q, album)) out += S(album, artist, What.ALBUM, Kind.ONLINE)
            if (matches(q, title + " " + artist.orEmpty())) out += S(title, artist, What.SONG, Kind.ONLINE)
        }
        // artists first, like a search box would complete a name
        out.sortedBy { if (it.what == What.ARTIST) 0 else 1 }.distinctBy { it.key }.take(max)
    }.getOrDefault(emptyList())

    /** Recent first, then [local] (library/server), then [online] for what isn't there already. */
    fun merge(recent: List<S>, local: List<S>, online: List<S>, max: Int = 8, maxLocal: Int = 5, typed: String = ""): List<S> {
        // what is already in the field is not a suggestion
        val seen = hashSetOf(TextMatch.norm(typed))
        val out = mutableListOf<S>()
        // a song is "already there" when its title+artist is local, whatever the album
        val localSongs = local.filter { it.what == What.SONG }.map { TextMatch.norm(it.label) + "|" + TextMatch.norm(it.artist.orEmpty()) }.toSet()
        for (s in recent + local.take(maxLocal) + online) {
            if (out.size >= max) break
            if (s.kind == Kind.ONLINE && s.what == What.SONG && TextMatch.norm(s.label) + "|" + TextMatch.norm(s.artist.orEmpty()) in localSongs) continue
            if (seen.add(s.key)) out += s
        }
        return out
    }
}
