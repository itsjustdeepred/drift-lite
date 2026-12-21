package com.eddyizm.tempus.lite

import com.eddyizm.tempus.helper.TextMatch
import java.security.MessageDigest

/**
 * Drift Lite: the stable id of a song, from its artist and title. Up to 1.3.1 ids kept only the letters a-z, so songs in
 * other scripts and live versions could share one. Ids already saved on the phone stay as they are: see [resolve].
 */
object LiteIds {
    fun key(title: String, artist: String): String {
        val variant = TextMatch.variant(title)
        return TextMatch.norm(artist) + "|" + TextMatch.norm(title) + if (variant.isEmpty()) "" else "|$variant"
    }

    /** Id for a song not seen before; the same as in earlier versions for the usual recording of a title in a-z. */
    fun of(title: String, artist: String): String = hash(key(title, artist))

    /** Id given to the song up to 1.3.1. */
    fun legacy(title: String, artist: String): String = hash(oldNorm(artist) + "|" + oldNorm(title))

    /**
     * The id to use for a song: the one it is already saved under, whichever version saved it, or a new one that no other
     * song has. [saved] gives title and artist of the song saved under an id.
     */
    fun resolve(title: String, artist: String, saved: (String) -> Pair<String, String>?): String {
        val key = key(title, artist)
        val id = hash(key)
        val other = hash("2|$key")
        for (candidate in listOf(id, legacy(title, artist), other)) {
            saved(candidate)?.let { (t, a) -> if (key(t, a) == key) return candidate }
        }
        // taken by another version of the song, saved there by an earlier release
        return if (saved(id) == null) id else other
    }

    private fun hash(s: String): String =
        LiteTracks.PREFIX + MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).take(10).joinToString("") { "%02x".format(it) }

    // Frozen: it must keep giving the ids of the songs saved by earlier versions.
    private val OLD_BRACKETS = Regex("""\s*[(\[][^)\]]*(feat|ft\.|with|remaster|version|versione|edit|live|mono|stereo|from|prod)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val OLD_DASH = Regex("""\s+-\s+.*(remaster|version|edit|live|mix|from|radio).*$""", RegexOption.IGNORE_CASE)
    private val OLD_FEAT = Regex("""\s+(feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)
    private val OLD_MARKS = Regex("\\p{M}+")
    private val OLD_SEPARATORS = Regex("[^a-z0-9]+")
    private fun oldNorm(s: String): String {
        val x = OLD_FEAT.replace(OLD_DASH.replace(OLD_BRACKETS.replace(s, ""), ""), "")
        return java.text.Normalizer.normalize(x.lowercase(), java.text.Normalizer.Form.NFD).replace(OLD_MARKS, "")
            .replace("&", " and ").replace(OLD_SEPARATORS, " ").trim()
    }
}
