package com.eddyizm.tempus.helper

import java.text.Normalizer

/** Normalization to compare titles and artists across Spotify/Deezer, YouTube and Navidrome. */
object TextMatch {
    private const val NOTE = """feat|featuring|ft|with|remaster\w*|versione?|edit|live|mono|stereo|from|prod"""
    private val BRACKETS = Regex("""\s*[(\[][^)\]]*\b($NOTE)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val DASH_SUFFIX = Regex("""\s+-\s+.*\b(remaster\w*|versione?|edit|live|(re)?mix|from|radio)\b.*$""", RegexOption.IGNORE_CASE)
    private val FEAT = Regex("""\s+(feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)
    // accents of Latin, Greek and Cyrillic only: in other scripts (Japanese, Thai, Hindi) marks make different letters
    private val ACCENTS = Regex("[\\u0300-\\u036f]+")
    private val SEPARATORS = Regex("[^\\p{L}\\p{N}\\p{M}]+")

    /** Letters and digits of any script, no accents, no "(feat. ...)" or "(Remastered)". Never empty for a visible text. */
    fun norm(s: String): String {
        val x = FEAT.replace(DASH_SUFFIX.replace(BRACKETS.replace(s, ""), ""), "")
        return Normalizer.normalize(x.lowercase(), Normalizer.Form.NFD).replace(ACCENTS, "")
            .replace("&", " and ").replace(SEPARATORS, " ").trim()
            .ifEmpty { s.trim().lowercase() }  // titles made of symbols only ("+", "?")
    }

    private val LIVE = Regex("""\blive\b""", RegexOption.IGNORE_CASE)
    private val CREDIT = Regex("""^\W*(feat|featuring|ft|with|from|prod)\b""", RegexOption.IGNORE_CASE)

    /** What [norm] leaves out of a title, except credits ("feat. ...", "from ..."). */
    private fun notes(title: String): List<String> {
        val out = BRACKETS.findAll(title).map { it.value }.toMutableList()
        DASH_SUFFIX.find(BRACKETS.replace(title, ""))?.let { out += it.value }
        return out.filterNot { CREDIT.containsMatchIn(it) }
    }

    /** True for a concert recording ("... (Live)", "... - Live at Wembley"), not for a title that has the word in it. */
    fun isLive(title: String): Boolean = notes(title).any { LIVE.containsMatchIn(it) }

    private val OTHER_TAKE = Regex("""\b(re)?mix\b|\bversione?\b""", RegexOption.IGNORE_CASE)
    private val SAME_TAKE = Regex("""\b(original|album|single|radio|remaster\w*|mono|stereo)\b""", RegexOption.IGNORE_CASE)

    /** "" for the usual recording; otherwise which one it is: "live", or the text of a remix or another version. */
    fun variant(title: String): String {
        if (isLive(title)) return "live"
        return notes(title).filter { OTHER_TAKE.containsMatchIn(it) && !SAME_TAKE.containsMatchIn(it) }
            .joinToString(" ") { it.lowercase().replace(SEPARATORS, " ").trim() }
    }

    private val ARTISTS = Regex(""",|&| x | e | and | feat\.? | ft\.? """, RegexOption.IGNORE_CASE)
    fun artists(s: String): List<String> = s.split(ARTISTS).map { norm(it) }.filter { it.isNotEmpty() }
}
