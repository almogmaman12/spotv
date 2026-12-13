package com.almog.spotv.radio

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class RadioQuery(
    val name: String = "",
    val countryCode: String = "",
    val language: String = "",
    val genre: String = "",
) {
    internal fun normalized() = RadioQuery(
        name.trim().take(96),
        countryCode.trim().uppercase(Locale.ROOT).takeIf { it.matches(Regex("[A-Z]{2}")) }.orEmpty(),
        language.trim().take(64),
        genre.trim().take(64),
    )
}

data class RadioStation(
    val id: String,
    val name: String,
    val streamUrl: String,
    val alternateUrl: String? = null,
    val country: String = "",
    val countryCode: String = "",
    val language: String = "",
    val tags: List<String> = emptyList(),
    val logoUrl: String? = null,
    val codec: String = "",
    val bitrateKbps: Int? = null,
    val available: Boolean = true,
) {
    companion object {
        fun custom(name: String, streamUrl: String): RadioStation? {
            val url = validRadioUrl(streamUrl) ?: return null
            val id = UUID.nameUUIDFromBytes(url.toString().toByteArray(Charsets.UTF_8))
            return RadioStation("custom:$id", name.trim().take(96).ifEmpty { url.host }, url.toString())
        }
    }
}

data class RadioPage(
    val stations: List<RadioStation>,
    val nextOffset: Int?,
    val stale: Boolean = false,
)

/** A Radio Browser search repository. The caller owns latest-request cancellation. */
class RadioDirectory(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false)
        .build(),
    private val mirrors: List<String> = BOOTSTRAP_MIRRORS.shuffled(),
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private data class PageKey(val query: RadioQuery, val offset: Int, val limit: Int)
    private data class Cached(val page: RadioPage, val atMs: Long)

    private val cache = object : LinkedHashMap<PageKey, Cached>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<PageKey, Cached>?) = size > 40
    }
    @Volatile private var preferredMirror: String? = null
    @Volatile private var discovered: List<String> = emptyList()

    suspend fun browse(query: RadioQuery = RadioQuery(), offset: Int = 0, limit: Int = 30): RadioPage {
        currentCoroutineContext().ensureActive()
        val key = PageKey(query.normalized(), offset.coerceAtLeast(0), limit.coerceIn(1, 80))
        val cached = synchronized(cache) { cache[key] }
        val age = cached?.let { nowMillis() - it.atMs }
        if (cached != null && age != null && age in 0..FRESH_MS) return cached.page

        var failure: IOException? = null
        val candidates = (listOfNotNull(preferredMirror) + discovered + mirrors).distinct()
        for (mirror in candidates) {
            currentCoroutineContext().ensureActive()
            try {
                val response = fetch(buildUri(mirror, key.query, key.offset, key.limit))
                val page = parsePage(response, key.offset, key.limit)
                currentCoroutineContext().ensureActive()
                preferredMirror = mirror
                synchronized(cache) { cache[key] = Cached(page, nowMillis()) }
                return page
            } catch (error: IOException) {
                failure = error
            }
        }
        currentCoroutineContext().ensureActive()
        if (cached != null && age != null && age in 0..STALE_MS) return cached.page.copy(stale = true)
        throw IOException("The station directory is temporarily unavailable", failure)
    }

    /**
     * Optional mirror refresh for an idle startup task. Never blocks the first directory view.
     * API discovery returns DNS names; only Radio Browser HTTPS hosts are accepted.
     */
    suspend fun refreshMirrors() {
        for (mirror in (listOfNotNull(preferredMirror) + mirrors).distinct()) {
            currentCoroutineContext().ensureActive()
            try {
                val uri = mirror.toHttpUrl().newBuilder().encodedPath("/json/servers").build()
                val hosts = jsonRows(fetch(uri)).mapNotNull { row ->
                    val name = row.obj()?.string("name")?.lowercase(Locale.ROOT) ?: return@mapNotNull null
                    if (name.matches(Regex("[a-z0-9-]+\\.api\\.radio-browser\\.info"))) "https://$name" else null
                }.distinct().take(12).shuffled()
                currentCoroutineContext().ensureActive()
                if (hosts.isNotEmpty()) {
                    discovered = hosts
                    return
                }
            } catch (_: IOException) {
                // The curated HTTPS bootstrap list remains usable.
            }
        }
    }

    private suspend fun fetch(url: HttpUrl): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(
            Request.Builder().url(url).header("User-Agent", "SpotvRadio/0.1")
                .header("Accept", "application/json").build()
        )
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val payload = try {
                    response.use {
                        if (!it.isSuccessful) throw IOException("Directory HTTP " + it.code)
                        val body = it.body ?: throw IOException("Empty station response")
                        val source = body.source()
                        if (body.contentLength() > MAX_BYTES || source.request(MAX_BYTES + 1)) {
                            throw IOException("Oversized station response")
                        }
                        source.readUtf8()
                    }
                } catch (error: IOException) {
                    continuation.resumeWithException(error)
                    return
                }
                continuation.resume(payload)
            }
        })
    }

    companion object {
        private const val FRESH_MS = 5 * 60 * 1000L
        private const val STALE_MS = 24 * 60 * 60 * 1000L
        private const val MAX_BYTES = 1_250_000L
        private val BOOTSTRAP_MIRRORS = listOf(
            "https://de1.api.radio-browser.info",
            "https://de2.api.radio-browser.info",
            "https://fi1.api.radio-browser.info",
        )

        internal fun buildUri(mirror: String, query: RadioQuery, offset: Int, limit: Int): HttpUrl {
            val url = mirror.toHttpUrl().newBuilder().encodedPath("/json/stations/search")
                .addQueryParameter("offset", offset.toString())
                .addQueryParameter("limit", (limit + 1).toString())
                .addQueryParameter("order", "clickcount")
                .addQueryParameter("reverse", "true")
                // Expose the directory's latest availability state, not a playback guarantee.
                .addQueryParameter("hidebroken", "false")
            listOf("name" to query.name, "countrycode" to query.countryCode,
                "language" to query.language, "tag" to query.genre).forEach { (name, value) ->
                if (value.isNotEmpty()) url.addQueryParameter(name, value)
            }
            return url.build()
        }

        private fun jsonRows(json: String): List<JsonElement> = try {
            val result = JsonParser.parseString(json)
            if (!result.isJsonArray) throw IOException("Unexpected directory response")
            result.asJsonArray.toList()
        } catch (error: com.google.gson.JsonParseException) {
            throw IOException("Invalid station response", error)
        }

        internal fun parsePage(json: String, offset: Int, limit: Int): RadioPage {
            val rows = jsonRows(json)
            val stations = rows.take(limit).mapNotNull { row ->
                val station = row.obj() ?: return@mapNotNull null
                val name = station.string("name")?.trim()?.take(96)?.ifEmpty { null } ?: return@mapNotNull null
                val id = station.string("stationuuid")?.trim()?.takeIf { it.length in 1..80 } ?: return@mapNotNull null
                val origin = validRadioUrl(station.string("url").orEmpty(), publicDirectory = true)
                val resolved = validRadioUrl(station.string("url_resolved").orEmpty(), publicDirectory = true)
                val stream = resolved ?: origin ?: return@mapNotNull null
                val other = origin?.takeUnless { it == stream }
                RadioStation(
                    id = id, name = name, streamUrl = stream.toString(), alternateUrl = other?.toString(),
                    country = station.string("country").orEmpty().take(64),
                    countryCode = station.string("countrycode").orEmpty().take(2),
                    language = station.string("language").orEmpty().take(120),
                    tags = station.string("tags").orEmpty().split(',').asSequence()
                        .map { it.trim().take(48) }.filter { it.isNotEmpty() }.distinct().take(12).toList(),
                    logoUrl = validRadioUrl(station.string("favicon").orEmpty(), publicDirectory = true)?.toString(),
                    codec = station.string("codec").orEmpty().take(24),
                    bitrateKbps = station.string("bitrate")?.toIntOrNull()?.takeIf { it in 1..10000 },
                    available = station.string("lastcheckok")?.let { it == "1" || it == "true" } ?: false,
                )
            }.distinctBy(RadioStation::id)
            val next = if (rows.size > limit && offset <= Int.MAX_VALUE - limit) offset + limit else null
            return RadioPage(stations, next)
        }
    }
}

private fun JsonElement.obj(): JsonObject? = takeIf { it.isJsonObject }?.asJsonObject
private fun JsonObject.string(name: String): String? = get(name)?.takeIf { it.isJsonPrimitive }?.asString

internal fun validRadioUrl(raw: String, publicDirectory: Boolean = false): HttpUrl? {
    val value = raw.trim()
    if (value.length !in 8..2048 || value.any { it.isISOControl() || it == '\\' }) return null
    val parsed = value.toHttpUrlOrNull() ?: return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
    if (publicDirectory) {
        val host = parsed.host.trimEnd('.')
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") ||
            host.endsWith(".internal") || ('.' !in host && ':' !in host)) return null
        // Only parse literals here: never perform a DNS lookup while mapping directory results.
        if (':' in host || host.all { it in '0'..'9' || it == '.' }) {
            val addr = try { InetAddress.getByName(host) } catch (_: IOException) { return null }
            if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress || addr.isMulticastAddress ||
                (addr.address.size == 16 && addr.address[0].toInt() and 0xfe == 0xfc)) return null
        }
    }
    return parsed.newBuilder().fragment(null).build()
}
