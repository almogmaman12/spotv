package com.almog.spotv.radio

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import com.almog.spotv.BuildConfig
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class RadioPlayback(
    val stationId: String = "",
    val stationName: String = "",
    val status: String = "Off air",
    val playing: Boolean = false,
    val wantsPlayback: Boolean = false,
    val song: RadioTrackIdentity? = null,
)

@OptIn(UnstableApi::class)
class RadioPlaybackService : MediaSessionService() {
    private lateinit var player: ExoPlayer
    private var session: MediaSession? = null
    private val handler = Handler(Looper.getMainLooper())
    private var retries = 0
    private var retryStation: String? = null
    private var identity: RadioTrackIdentity? = null
    private var currentStation = ""

    override fun onCreate() {
        super.onCreate()
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("Spotv Radio/0.1")
            .setConnectTimeoutMs(10_000).setReadTimeoutMs(15_000)
        val builder = if (BuildConfig.DEBUG) ExoPlayer.Builder(this, RadioClockProbeRenderers(this)) else ExoPlayer.Builder(this)
        player = builder
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true).build()
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                val station = player.currentMediaItem?.mediaId.orEmpty()
                if (station != currentStation) {
                    currentStation = station
                    identity = null
                    retries = 0
                    retryStation = null
                    handler.removeCallbacksAndMessages(null)
                }
                if (!player.playWhenReady) {
                    handler.removeCallbacksAndMessages(null)
                    retryStation = null
                    retries = 0
                    identity = null
                }
                publish()
            }

            override fun onMetadata(metadata: Metadata) {
                val stationName = player.currentMediaItem?.mediaMetadata?.title?.toString()
                val entries = (0 until metadata.length()).map(metadata::get)
                val icy = entries.filterIsInstance<IcyInfo>().lastOrNull()
                val tags = entries.filterIsInstance<TextInformationFrame>()
                val artist = tags.firstOrNull { it.id == "TPE1" }?.values?.firstOrNull()
                val title = tags.firstOrNull { it.id == "TIT2" }?.values?.firstOrNull()
                if (icy != null || (artist != null && title != null)) {
                    identity = RadioRecognition.fromIcy(icy?.title ?: "$artist - $title", stationName)
                    publish()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                identity = null
                val item = player.currentMediaItem ?: return
                if (!player.playWhenReady || retries >= 3) {
                    retryStation = null
                    publish()
                    return
                }
                retryStation = item.mediaId
                val attempt = ++retries
                handler.postDelayed({
                    if (player.currentMediaItem?.mediaId != item.mediaId || !player.playWhenReady) return@postDelayed
                    val alternative = item.mediaMetadata.extras?.getString("alternate")
                    if (attempt == 1 && !alternative.isNullOrBlank()) {
                        player.setMediaItem(resolve(item, Uri.parse(alternative)))
                    }
                    player.prepare()
                }, 1_250L * attempt)
                publish()
            }
        })
        val open = PendingIntent.getActivity(this, 0, Intent(this, RadioActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open)
            .setCallback(object : MediaSession.Callback {
                override fun onAddMediaItems(
                    mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>,
                ): ListenableFuture<List<MediaItem>> {
                    return Futures.immediateFuture(mediaItems.take(1).mapNotNull { item ->
                        val uri = item.requestMetadata.mediaUri ?: item.localConfiguration?.uri
                        if (uri?.scheme !in setOf("http", "https") || uri?.host.isNullOrEmpty()) null
                        else resolve(item, checkNotNull(uri))
                    })
                }
            }).build()
    }

    private fun publish() {
        val item = player.currentMediaItem
        val state = when {
            player.isPlaying -> "Live"
            player.playerError != null && retryStation != null -> "Reconnecting"
            player.playerError != null -> "Stream unavailable"
            player.playbackState == Player.STATE_BUFFERING -> "Tuning"
            item == null -> "Off air"
            else -> "Paused"
        }
        if (player.isPlaying) retryStation = null
        val name = item?.mediaMetadata?.title?.toString().orEmpty()
        _state.value = RadioPlayback(item?.mediaId.orEmpty(), name, state, player.isPlaying,
            player.playWhenReady, identity)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        session?.release()
        session = null
        player.release()
        _state.value = RadioPlayback()
        super.onDestroy()
    }

    companion object {
        private val _state = MutableStateFlow(RadioPlayback())
        internal val state = _state.asStateFlow()
        internal fun item(station: RadioStation): MediaItem {
            val uri = Uri.parse(station.streamUrl)
            return MediaItem.Builder().setMediaId(station.id).setUri(uri)
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
                .setMediaMetadata(MediaMetadata.Builder().setTitle(station.name)
                    .setExtras(Bundle().apply { putString("alternate", station.alternateUrl) }).build()).build()
        }
        private fun resolve(item: MediaItem, uri: Uri): MediaItem = item.buildUpon().setUri(uri)
            .setMimeType(if (uri.path?.endsWith(".m3u8", ignoreCase = true) == true) MimeTypes.APPLICATION_M3U8 else null)
            .build()
    }
}
