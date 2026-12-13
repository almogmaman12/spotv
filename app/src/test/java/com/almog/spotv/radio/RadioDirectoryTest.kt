package com.almog.spotv.radio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call

class RadioDirectoryTest {
    private val row = """{"stationuuid":"one","name":"Actual Radio","url_resolved":"https://listen.example/live","url":"http://origin.example/live","country":"Israel","countrycode":"IL","language":"hebrew","tags":"pop,news,pop","bitrate":128,"codec":"MP3","lastcheckok":1}"""

    @Test fun validatesUrlsButKeepsTheFallbackAndRawPageOffset() {
        val invalid = """{"stationuuid":"bad","name":"Bad","url":"file:///private"}"""
        val local = """{"stationuuid":"local","name":"Local","url":"http://127.0.0.1:9000/live"}"""
        val page = RadioDirectory.parsePage("[$invalid,$local,$row,$row]", 17, 3)
        val station = page.stations.single()
        assertEquals("one", station.id)
        assertEquals("https://listen.example/live", station.streamUrl)
        assertEquals("http://origin.example/live", station.alternateUrl)
        assertEquals(listOf("pop", "news"), station.tags)
        assertEquals(Integer.valueOf(128), station.bitrateKbps)
        assertTrue(station.available)
        assertEquals(Integer.valueOf(20), page.nextOffset)
        assertNull(RadioDirectory.parsePage("[$row]", 20, 3).nextOffset)
    }

    @Test fun providesTypedCombinableFiltersAndUnfilteredPopularity() {
        val mirror = "https://radio.example/"
        val url = RadioDirectory.buildUri(mirror, RadioQuery("חדשות & talk", " il ", "hebrew", "rock").normalized(), 60, 30)
        assertEquals("/json/stations/search", url.encodedPath)
        assertEquals("חדשות & talk", url.queryParameter("name"))
        assertEquals("IL", url.queryParameter("countrycode"))
        assertEquals("hebrew", url.queryParameter("language"))
        assertEquals("rock", url.queryParameter("tag"))
        assertEquals("60", url.queryParameter("offset"))
        assertEquals("31", url.queryParameter("limit"))
        val popular = RadioDirectory.buildUri(mirror, RadioQuery(), 0, 30)
        assertEquals("clickcount", popular.queryParameter("order"))
        assertNull(popular.queryParameter("name"))
    }

    @Test fun customStationRequiresHttpWithoutCredentialsAndKeepsStableId() {
        assertNull(RadioStation.custom("Fake", "rtsp://radio.example/live"))
        assertNull(RadioStation.custom("Fake", "https://user:password@radio.example/live"))
        val original = RadioStation.custom("First", "https://radio.example/live#x")!!
        assertEquals("https://radio.example/live", original.streamUrl)
        assertEquals(original.id, RadioStation.custom("Renamed", "https://radio.example/live")!!.id)
    }

    @Test fun failedMirrorFallsThroughAndOfflineCacheIsNotAnEmptySuccess() = runBlocking {
        var now = 1_000L
        var offline = false
        val calls = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor {
            val host = it.request().url.host
            calls += host
            val success = host == "two.example" && !offline
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1)
                .code(if (success) 200 else 503).message("fixture")
                .body((if (success) "[$row]" else "offline").toResponseBody()).build()
        }.build()
        val directory = RadioDirectory(client, listOf("https://one.example", "https://two.example"), { now })
        assertEquals("one", directory.browse().stations.single().id)
        assertEquals(listOf("one.example", "two.example"), calls)
        assertFalse(directory.browse().stale)
        assertEquals(2, calls.size)
        offline = true
        now += 301_000
        assertTrue(directory.browse().stale)
        assertEquals(listOf("one.example", "two.example", "two.example", "one.example"), calls)
        val bad = runCatching { directory.browse(RadioQuery(name = "uncached")) }.exceptionOrNull()
        assertTrue(bad is IOException)
    }

    @Test fun cancellationCancelsTheUnderlyingCallWithoutTryingTheNextMirror() = runBlocking {
        val entered = CountDownLatch(1)
        val allowResponse = CountDownLatch(1)
        val observed = AtomicReference<Call>()
        val client = OkHttpClient.Builder().addInterceptor {
            observed.set(it.call())
            entered.countDown()
            allowResponse.await(4, TimeUnit.SECONDS)
            throw IOException("cancelled")
        }.build()
        val directory = RadioDirectory(client, listOf("https://one.example", "https://two.example"))
        val result = launch(Dispatchers.Default) { directory.browse() }
        try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(4, TimeUnit.SECONDS) })
            result.cancelAndJoin()
            assertTrue(observed.get().isCanceled())
            assertEquals("one.example", observed.get().request().url.host)
        } finally { allowResponse.countDown() }
    }
}
