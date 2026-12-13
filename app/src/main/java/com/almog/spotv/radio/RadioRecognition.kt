package com.almog.spotv.radio

import java.text.Normalizer
import java.util.Locale

/** A plausible identity from stream metadata, not a lyric match or a playback position. */
data class RadioTrackIdentity(val artist: String, val title: String)

enum class RadioPositionSource { TrustedStation, Manual }

/** Song-relative position on the same monotonic clock as observedAtMs. */
class RadioPositionAnchor internal constructor(
    val elapsedMs: Long,
    val observedAtMs: Long,
    val source: RadioPositionSource,
) {
    /** Discard this anchor on reconnect, station switch or track change. */
    fun positionAt(nowMs: Long): Long? {
        if (nowMs < observedAtMs) return null
        val age = nowMs - observedAtMs
        if (age > MAX_ANCHOR_AGE_MS || elapsedMs > Long.MAX_VALUE - age) return null
        return elapsedMs + age
    }

    private companion object {
        const val MAX_ANCHOR_AGE_MS = 30L * 60L * 1000L
    }
}

object RadioRecognition {
    private val separator = Regex("""\s+[–—-]\s+""")
    private val wrapper = Regex("""^StreamTitle\s*=\s*(['"])(.*?)\1\s*;?(?:\s*StreamUrl\s*=.*)?$""", RegexOption.IGNORE_CASE)
    private val spacing = Regex("""\s+""")
    private val nonMusic = setOf(
        "advert", "ad break", "advertisement", "advertising", "commercial", "commercial break",
        "breaking news", "news", "news update", "on air", "live now", "jingle", "station id", "station ident",
        "traffic report", "weather update", "station announcement", "announcement", "radio promo",
        "unknown", "unknown title", "unknown artist", "untitled", "n a", "none",
        "פרסומת", "פרסומות", "מבזק חדשות", "חדשות", "עכשיו בשידור",
    )

    /** ICY supports nullable/unstructured StreamTitle. Only a clean artist/title pair is actionable. */
    fun fromIcy(streamTitle: String?, stationName: String? = null): RadioTrackIdentity? {
        val raw = streamTitle?.trim() ?: return null
        if (raw.isEmpty() || raw.length > 512) return null
        val text = if (raw.startsWith("StreamTitle", ignoreCase = true)) {
            wrapper.matchEntire(raw)?.groupValues?.get(2) ?: return null
        } else raw
        if (text.any(Char::isISOControl)) return null
        val parts = separator.split(text, limit = 3)
        if (parts.size != 2) return null
        val first = parts[0].trim()
        val last = parts[1].trim()
        val knownStation = stationName?.let(::key).orEmpty().removeSuffix(" hd")
        // Some stations send "Title by Artist - Station on domain", not artist - title.
        val stationSuffix = knownStation.isNotBlank() && key(last).startsWith("$knownStation on ")
        val artist: String
        val title: String
        if (stationSuffix) {
            val authored = Regex("""\s+by\s+""", RegexOption.IGNORE_CASE).split(first, limit = 3)
            if (authored.size != 2) return null
            title = authored[0].trim()
            artist = authored[1].trim()
        } else {
            artist = first
            title = last
        }
        if (!artist.validPart() || !title.validPart()) return null
        if (!(artist + title).any(Char::isLetter)) return null
        val artistKey = key(artist)
        val titleKey = key(title)
        val stationKey = stationName?.let(::key).orEmpty()
        if (artistKey == titleKey || artistKey in nonMusic || titleKey in nonMusic) return null
        if (stationKey.isNotEmpty() && (stationKey == artistKey || stationKey == titleKey)) return null
        return RadioTrackIdentity(artist, title)
    }

    /** A listener explicitly names this song; this is neither recognition nor a time anchor. */
    fun fromManual(artist: String, title: String, stationName: String? = null): RadioTrackIdentity? {
        val who = artist.trim()
        val what = title.trim()
        if (!who.validPart() || !what.validPart() || (who + what).any(Char::isISOControl)) return null
        val station = stationName?.let(::key)
        val a = key(who)
        val t = key(what)
        if (a == t || a == station || t == station || a in nonMusic || t in nonMusic) return null
        return RadioTrackIdentity(who, what)
    }

    /**
     * Create only after independent evidence of song-relative playback (or a manual user sync).
     * A metadata transition, decoder time or stream buffer timestamp alone is not such evidence.
     */
    fun anchor(elapsedMs: Long, observedAtMs: Long, source: RadioPositionSource): RadioPositionAnchor? =
        if (elapsedMs < 0L || observedAtMs < 0L) null else RadioPositionAnchor(elapsedMs, observedAtMs, source)

    private fun String.validPart(): Boolean =
        length in 1..160 && any(Char::isLetterOrDigit) &&
            !contains("://") && none { it == '<' || it == '>' || it == '{' || it == '}' }

    private fun key(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .map { if (it.isLetterOrDigit() || Character.getType(it) == Character.NON_SPACING_MARK.toInt()) it else ' ' }
            .joinToString("").replace(spacing, " ").trim()
}
