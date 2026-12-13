package com.almog.spotv.radio

import com.almog.spotv.lyrics.model.LyricAttribution
import com.almog.spotv.lyrics.model.LyricTrack
import com.almog.spotv.lyrics.parser.EnhancedLrcParser
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.text.Normalizer
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToLong

sealed interface RadioLyricResult {
    data class Found(
        val plainText: String,
        /** Validated against an independently supplied recording duration; not a live playback position. */
        val timedTrack: LyricTrack?,
        val versionConfirmed: Boolean,
        /** Candidate for a listener-aligned clock only. No automatic timing may be inferred. */
        val manualTimedTrack: LyricTrack?,
    ) : RadioLyricResult

    data object NotFound : RadioLyricResult
    data object Ambiguous : RadioLyricResult
    data object Unavailable : RadioLyricResult
}

/** Exact artist/title lookup against LRCLIB. No Spotify IDs, credentials, or audio are sent. */
class RadioLyrics(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
    private val searchEndpoint: HttpUrl = "https://lrclib.net/api/search".toHttpUrl(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class Key(val artist: String, val title: String, val durationMs: Long?)
    private data class Entry(val untilMs: Long, val result: RadioLyricResult)
    private val lock = Any()
    private val cache = LinkedHashMap<Key, Entry>(16, 0.75f, true)
    private var retryAfterMs = Long.MIN_VALUE

    suspend fun lookup(artist: String, title: String, durationMs: Long? = null): RadioLyricResult {
        val artistText = artist.trim()
        val titleText = title.trim()
        if (artistText.length !in 1..200 || titleText.length !in 1..200) return RadioLyricResult.NotFound
        val duration = durationMs?.takeIf { it in 1L..3_600_000L }
        val key = Key(radioIdentityKey(artistText), radioIdentityKey(titleText), duration)
        if (key.artist.isEmpty() || key.title.isEmpty()) return RadioLyricResult.NotFound
        val now = clock()
        synchronized(lock) {
            cache[key]?.let { cached ->
                if (now < cached.untilMs) return cached.result
                cache.remove(key)
            }
            if (now < retryAfterMs) return RadioLyricResult.Unavailable
        }
        val request = Request.Builder()
            .url(searchEndpoint.newBuilder().addQueryParameter("artist_name", artistText)
                .addQueryParameter("track_name", titleText).build())
            .header("Accept", "application/json")
            .header("User-Agent", "Spotv Radio/0.1 (https://github.com/almogmaman12/spotv)")
            .build()
        val result = fetch(request, key)
        if (result !is RadioLyricResult.Unavailable) synchronized(lock) {
            val ttl = if (result is RadioLyricResult.Found) 15 * 60_000L else 2 * 60_000L
            cache[key] = Entry(clock() + ttl, result)
            if (cache.size > 24) cache.remove(cache.keys.first())
        }
        return result
    }

    private suspend fun fetch(request: Request, key: Key): RadioLyricResult =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(RadioLyricResult.Unavailable)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = response.use {
                        if (!continuation.isActive) return
                        try {
                            decodeResponse(response, key)
                        } catch (_: IOException) {
                            RadioLyricResult.Unavailable
                        } catch (_: JSONException) {
                            RadioLyricResult.Unavailable
                        }
                    }
                    if (continuation.isActive) continuation.resume(result)
                }
            })
        }

    private fun decodeResponse(response: Response, key: Key): RadioLyricResult {
        if (response.code == 429 || response.code == 503) {
            val now = clock()
            val until = now + radioRetryDelay(response.header("Retry-After"), now)
            synchronized(lock) { retryAfterMs = maxOf(retryAfterMs, until) }
            return RadioLyricResult.Unavailable
        }
        if (response.code == 404) return RadioLyricResult.NotFound
        val body = response.body ?: return RadioLyricResult.Unavailable
        if (!response.isSuccessful || body.contentType()?.subtype?.contains("json") != true) {
            return RadioLyricResult.Unavailable
        }
        // Count decompressed bytes, not just the optional Content-Length of the HTTP body.
        val bytes = body.source()
        if (bytes.request(1_200_001L)) return RadioLyricResult.Unavailable
        return selectRadioLyrics(JSONArray(bytes.readUtf8()), key.artist, key.title, key.durationMs)
    }
}

private val identitySpacing = Regex("[\\s\\p{Z}]+")
internal fun radioIdentityKey(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFC)
        .replace('\u2019', '\'')
        .trim()
        .replace(identitySpacing, " ")
        .lowercase(Locale.ROOT)

internal fun radioRetryDelay(value: String?, nowMs: Long): Long {
    val number = value?.trim()?.toLongOrNull()
    if (number != null) return number.coerceIn(1L, 3_600L) * 1000L
    val date = value?.let {
        runCatching { ZonedDateTime.parse(it.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }
            .getOrNull()
    }
    return date?.let { (it - nowMs).coerceIn(1_000L, 3_600_000L) } ?: 15_000L
}

private data class RadioCandidate(
    val durationMs: Long?,
    val instrumental: Boolean,
    val text: String?,
    val timed: LyricTrack?,
)

private val lrclibTimestamp = Regex("^\\[\\d{1,2}:\\d{2}(?:\\.\\d{1,3})?\\]")
private val wordTimestamp = Regex("<\\d{1,2}:\\d{2}(?:\\.\\d{1,3})?>")
private fun JSONObject.lyricString(key: String): String? =
    (opt(key) as? String)?.trim()?.takeIf { it.length in 1..32_000 }

private fun JSONObject.radioCandidate(): RadioCandidate {
    val duration = optDouble("duration", Double.NaN).takeIf { it.isFinite() && it in 1.0..3600.0 }
        ?.let { (it * 1000).roundToLong() }
    if (optBoolean("instrumental", false)) return RadioCandidate(duration, true, null, null)
    val synced = lyricString("syncedLyrics")
        ?.takeIf { text -> text.lineSequence().any(lrclibTimestamp::containsMatchIn) }
    // The public v1 syncedLyrics field is documented as line-level LRC. We do not synthesize
    // word timing or interpret arbitrary payloads as TTML/JSON. Structured word lyricsfile
    // support will require its own schema-aware importer.
    val timed = synced?.let { EnhancedLrcParser.parse(it.replace(wordTimestamp, "")) }
        ?.takeIf { it.lines.any { line -> line.rawText.isNotBlank() } }
        ?.let { track ->
            track.copy(
                isWordSynced = false,
                lines = track.lines.map { it.copy(words = emptyList(), isSynthesized = false) },
                source = "LRCLIB",
                attribution = LyricAttribution("LRCLIB"),
            )
        }
    val text = lyricString("plainLyrics") ?: timed?.lines
        ?.filter { it.rawText.isNotBlank() }?.joinToString("\n") { it.rawText }
    return RadioCandidate(duration, false, text, timed)
}

private fun radioTextKey(value: String): String =
    radioIdentityKey(value).replace(Regex("[\\p{P}]+"), "").replace(identitySpacing, " ").trim()

internal fun selectRadioLyrics(
    payload: JSONArray,
    artist: String,
    title: String,
    durationMs: Long?,
): RadioLyricResult {
    val artistKey = radioIdentityKey(artist)
    val titleKey = radioIdentityKey(title)
    if (artistKey.isBlank() || titleKey.isBlank()) return RadioLyricResult.NotFound
    val exact = (0 until minOf(payload.length(), 20)).mapNotNull { index ->
        payload.optJSONObject(index)?.takeIf { row ->
            radioIdentityKey(row.optString("artistName")) == artistKey &&
                radioIdentityKey(row.optString("trackName")) == titleKey
        }?.radioCandidate()
    }
    if (exact.isEmpty()) return RadioLyricResult.NotFound
    val candidates = if (durationMs != null) {
        exact.filter { candidate ->
            candidate.durationMs?.let { abs(it - durationMs) <= 2_000L } == true
        }.ifEmpty { return RadioLyricResult.Ambiguous }
    } else exact
    if (candidates.all { it.instrumental }) return RadioLyricResult.NotFound
    if (candidates.any { it.instrumental }) return RadioLyricResult.Ambiguous
    val texts = candidates.mapNotNull(RadioCandidate::text)
    if (texts.isEmpty()) return RadioLyricResult.NotFound
    if (texts.map(::radioTextKey).distinct().size != 1) return RadioLyricResult.Ambiguous

    val durations = candidates.mapNotNull(RadioCandidate::durationMs)
    val comparableDurations = candidates.size == 1 ||
        (durations.size == candidates.size && durations.max() - durations.min() <= 2_000L)
    val timedTracks = candidates.mapNotNull(RadioCandidate::timed).distinct()
    val usableTiming = timedTracks.singleOrNull()?.takeIf { comparableDurations }
    val matchedDuration = durationMs != null && comparableDurations
    return RadioLyricResult.Found(
        plainText = texts.first(),
        timedTrack = usableTiming?.takeIf { matchedDuration },
        versionConfirmed = matchedDuration,
        manualTimedTrack = usableTiming,
    )
}
