package com.almog.spotv.radio

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RadioLyricsTest {
    private fun result(vararg songs: JSONObject, duration: Long? = null): RadioLyricResult =
        selectRadioLyrics(JSONArray(songs.toList()), "Ella", "L’été", duration)

    private fun track(
        title: String = "L'été", artist: String = "Ella", seconds: Double = 211.0,
        text: String? = "Breathe in\nAnd let go",
        synced: String? = "[00:04.12] Breathe in\n[00:12.50] And let go",
        instrumental: Boolean = false,
    ) = JSONObject().put("trackName", title).put("artistName", artist).put("duration", seconds)
        .put("instrumental", instrumental).put("plainLyrics", text ?: JSONObject.NULL)
        .put("syncedLyrics", synced ?: JSONObject.NULL)

    @Test
    fun exactNormalizedLookupDoesNotInferPositionOrWordTiming() {
        val match = result(track(artist = " ELLA ")) as RadioLyricResult.Found
        assertEquals("Breathe in\nAnd let go", match.plainText)
        assertNull(match.timedTrack)
        assertFalse(match.versionConfirmed)
        val manual = match.manualTimedTrack!!
        assertFalse(manual.isWordSynced)
        assertEquals(listOf(4120L, 12500L), manual.lines.map { it.startTimeMs })
        assertTrue(manual.lines.all { it.words.isEmpty() })
        assertEquals("LRCLIB", manual.attribution?.provider)
    }

    @Test
    fun neverWeakensTrackOrArtistNames() {
        assertSame(RadioLyricResult.NotFound, result(track(title = "L'été (Radio Edit)")))
        assertSame(RadioLyricResult.NotFound, result(track(artist = "Ella & Henry")))
        assertSame(RadioLyricResult.NotFound, result(track(title = "L'ete")))
    }

    @Test
    fun versionConflictsDoNotChooseAnArbitraryClock() {
        val conflicting = track(seconds = 238.0, synced = "[00:15.00] Breathe in\n[00:20.00] And let go")
        val uncertain = result(track(), conflicting) as RadioLyricResult.Found
        assertNull(uncertain.manualTimedTrack)
        assertFalse(uncertain.versionConfirmed)
        val resolved = result(track(), conflicting, duration = 212_000) as RadioLyricResult.Found
        assertTrue(resolved.versionConfirmed)
        assertEquals(4120L, resolved.timedTrack!!.lines.first().startTimeMs)
        assertSame(RadioLyricResult.Ambiguous, result(track(), conflicting, duration = 219_000))
    }

    @Test
    fun lyricsDisagreementOrInstrumentalConflictNeverShowsLyrics() {
        assertSame(RadioLyricResult.Ambiguous, result(track(), track(text = "Different words")))
        assertSame(RadioLyricResult.Ambiguous, result(track(), track(instrumental = true)))
        assertSame(RadioLyricResult.NotFound, result(track(instrumental = true)))
    }

    @Test
    fun canShowUntimedLyricsAndReadTheSyncedRecordTextWithoutPromotingTokens() {
        val plain = result(track(synced = null)) as RadioLyricResult.Found
        assertNull(plain.manualTimedTrack)
        assertEquals("Breathe in\nAnd let go", plain.plainText)
        val enhancedLrc = "[00:04.12]<00:04.12> And <00:04.68> let <00:05.15> go"
        val timedOnly = result(track(text = null, synced = enhancedLrc)) as RadioLyricResult.Found
        assertEquals("And  let  go", timedOnly.plainText)
        assertTrue(timedOnly.manualTimedTrack!!.lines.single().words.isEmpty())
    }

    @Test
    fun encodesOnlyTheExactIdentityAndReusesPositiveLookups() = runBlocking {
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            val request = chain.request()
            assertEquals(setOf("artist_name", "track_name"), request.url.queryParameterNames)
            assertEquals("Ella & Henry", request.url.queryParameter("artist_name"))
            assertEquals("L'été?", request.url.queryParameter("track_name"))
            assertTrue(request.header("User-Agent").orEmpty().startsWith("Spotv Radio/"))
            reply(request, 200, JSONArray(listOf(track(artist = "Ella & Henry", title = "L'été?"))).toString())
        }.build()
        val lyrics = RadioLyrics(client)
        val first = lyrics.lookup("Ella & Henry", "L'été?")
        assertTrue(first is RadioLyricResult.Found)
        assertSame(first, lyrics.lookup("ella & henry", "L'été?"))
        assertEquals(1, requests)
    }

    @Test
    fun rateLimitBacksOffAcrossTracksAndThenAllowsAnotherQuery() = runBlocking {
        var now = 10_000L
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            if (requests == 1) {
                reply(chain.request(), 429, "{}").newBuilder().header("Retry-After", "10").build()
            } else reply(chain.request(), 200, "[]")
        }.build()
        val lyrics = RadioLyrics(client = client, clock = { now })
        assertSame(RadioLyricResult.Unavailable, lyrics.lookup("Ella", "L'été"))
        now += 9_999L
        assertSame(RadioLyricResult.Unavailable, lyrics.lookup("Ella", "Another track"))
        assertEquals(1, requests)
        now += 1L
        assertSame(RadioLyricResult.NotFound, lyrics.lookup("Ella", "Another track"))
        assertEquals(2, requests)
    }

    private fun reply(request: okhttp3.Request, code: Int, value: String): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(code).message("fixture")
            .body(value.toResponseBody("application/json".toMediaType())).build()

    @Test
    fun retryAfterAcceptsSecondsAndHttpDate() {
        assertEquals(30_000, radioRetryDelay("30", 0))
        assertEquals(1_000, radioRetryDelay("0", 0))
        assertEquals(15_000, radioRetryDelay("invalid", 0))
        assertEquals(20_000, radioRetryDelay("Thu, 01 Jan 1970 00:00:20 GMT", 0))
    }
}
