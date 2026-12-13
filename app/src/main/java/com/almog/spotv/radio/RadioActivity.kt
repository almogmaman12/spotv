package com.almog.spotv.radio

import android.content.ComponentName
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.almog.spotv.lyrics.kinetic.FlatBeatClock
import com.almog.spotv.lyrics.kinetic.KineticLyrics
import com.almog.spotv.lyrics.kinetic.rememberLyricsClock
import com.almog.spotv.lyrics.viewmodel.LyricsViewModel
import com.almog.spotv.ui.CoverLoader
import com.almog.spotv.ui.Cover
import com.google.common.util.concurrent.ListenableFuture
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private val Brass = Color(0xFFFFC580)
private val Sea = Color(0xFF79E4C2)
private val Night = Color(0xFF10171F)
private val Soft = Color(0xFFB9C5CB)

class RadioActivity : ComponentActivity() {
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller by mutableStateOf<MediaController?>(null)
    private val lyrics: LyricsViewModel by viewModels()
    private val directory = RadioDirectory()
    private val lyricFinder = RadioLyrics()
    private val gson = Gson()
    private val prefs by lazy { getSharedPreferences("radio_ed_v1", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        val token = SessionToken(this, ComponentName(this, RadioPlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync().also { future ->
            future.addListener({
                if (!isDestroyed) controller = runCatching { future.get() }.getOrNull()
            }, ContextCompat.getMainExecutor(this))
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Brass, secondary = Sea, surface = Night)) {
                RadioScreen()
            }
        }
    }

    override fun onDestroy() {
        controllerFuture?.let(MediaController::releaseFuture)
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event?.repeatCount == 0) when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> { toggle(); return true }
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> { controller?.pause(); return true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { controller?.play(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun tune(station: RadioStation) {
        val control = controller ?: return
        control.setMediaItem(RadioPlaybackService.item(station))
        control.prepare()
        control.play()
        prefs.edit().putString("last", gson.toJson(station)).apply()
    }

    private fun toggle() {
        val control = controller ?: return
        if (control.playWhenReady) control.pause() else {
            // A live station resumes at the edge, not from a stale buffered position.
            if (control.currentMediaItem != null) {
                control.seekToDefaultPosition()
                if (control.playbackState == Player.STATE_IDLE) control.prepare()
                control.play()
            }
        }
    }

    private fun stations(key: String): List<RadioStation> = runCatching {
        gson.fromJson(prefs.getString(key, null), Array<RadioStation>::class.java)?.toList().orEmpty()
    }.getOrDefault(emptyList())

    @Composable
    private fun RadioScreen() {
        val playback by RadioPlaybackService.state.collectAsState()
        var search by remember { mutableStateOf("") }
        var searchFilter by remember { mutableStateOf("Name") }
        var facet by remember { mutableStateOf("Discover") }
        var offset by remember { mutableIntStateOf(0) }
        var next by remember { mutableStateOf<Int?>(null) }
        var rows by remember { mutableStateOf<List<RadioStation>>(emptyList()) }
        var loading by remember { mutableStateOf(false) }
        var failure by remember { mutableStateOf(false) }
        var stale by remember { mutableStateOf(false) }
        var revision by remember { mutableIntStateOf(0) }
        var favorites by remember { mutableStateOf(stations("favorites")) }
        var recent by remember { mutableStateOf(stations("recent")) }
        var last by remember {
            mutableStateOf(runCatching { gson.fromJson(prefs.getString("last", null), RadioStation::class.java) }.getOrNull())
        }
        var reduced by remember { mutableStateOf(prefs.getBoolean("reducedMotion", false)) }
        var overlay by remember { mutableStateOf("") }
        var customName by remember { mutableStateOf("") }
        var customUrl by remember { mutableStateOf("") }
        var showLyrics by remember { mutableStateOf(false) }
        var stage by remember { mutableStateOf(false) }
        val homeFocus = remember { FocusRequester() }

        fun rememberStation(station: RadioStation) {
            if (controller == null) return
            tune(station)
            last = station
            recent = (listOf(station) + recent.filterNot { it.id == station.id }).take(40)
            prefs.edit().putString("recent", gson.toJson(recent)).apply()
        }
        fun favorite(station: RadioStation) {
            favorites = if (favorites.any { it.id == station.id }) favorites.filterNot { it.id == station.id }
                else listOf(station) + favorites
            prefs.edit().putString("favorites", gson.toJson(favorites)).apply()
        }

        LaunchedEffect(Unit) { directory.refreshMirrors() }

        LaunchedEffect(facet, search, searchFilter, offset, revision) {
            if (facet == "Favorites" || facet == "Recent") return@LaunchedEffect
            loading = true
            failure = false
            if (offset == 0) { rows = emptyList(); next = null; stale = false }
            try {
                if (search.isNotBlank() && offset == 0) delay(330)
                val query = when {
                    search.isNotBlank() && searchFilter == "Language" -> RadioQuery(language = search.trim())
                    search.isNotBlank() && searchFilter == "Genre" -> RadioQuery(genre = search.trim())
                    search.isNotBlank() && searchFilter == "Country" -> RadioQuery(countryCode = search.trim().uppercase())
                    search.isNotBlank() -> RadioQuery(name = search.trim())
                    facet == "Israel" -> RadioQuery(countryCode = "IL")
                    facet == "Music" -> RadioQuery(genre = "music")
                    facet == "Talk" -> RadioQuery(genre = "talk")
                    else -> RadioQuery()
                }
                val page = directory.browse(query, offset)
                rows = (rows + page.stations).distinctBy { it.id }
                next = page.nextOffset
                stale = page.stale
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                failure = true
            } finally { loading = false }
        }

        var enteredSong by remember(playback.stationId, playback.song) { mutableStateOf<RadioTrackIdentity?>(null) }
        var enteredArtist by remember { mutableStateOf("") }
        var enteredTitle by remember { mutableStateOf("") }
        var lookupTry by remember { mutableIntStateOf(0) }
        val song = playback.song ?: enteredSong
        val suppliedByListener = playback.song == null && enteredSong != null
        var lyricResult by remember(song, playback.stationId) { mutableStateOf<RadioLyricResult?>(null) }
        var anchoring by remember(song, playback.stationId) { mutableStateOf(false) }
        var manual by remember(song, playback.stationId) { mutableStateOf<RadioPositionAnchor?>(null) }
        val found = lyricResult as? RadioLyricResult.Found
        val clock = rememberLyricsClock(lyrics)
        val beat = remember { FlatBeatClock() }

        LaunchedEffect(song, playback.stationId) {
            lyrics.clearLyrics()
            lyrics.setPlaybackAnchor(0, false)
        }
        LaunchedEffect(song, playback.stationId, showLyrics, stage, lookupTry) {
            if (song != null && (showLyrics || stage) && lyricResult == null) {
                lyricResult = lyricFinder.lookup(song.artist, song.title)
            }
        }
        LaunchedEffect(playback.status, playback.wantsPlayback) {
            if (playback.status in listOf("Reconnecting", "Stream unavailable", "Tuning") || !playback.wantsPlayback) {
                enteredSong = null
            }
        }

        LaunchedEffect(enteredSong) {
            val entry = enteredSong ?: return@LaunchedEffect
            delay(360_000)
            if (enteredSong == entry) enteredSong = null
        }

        LaunchedEffect(playback.playing, playback.status, manual) {
            val mark = manual
            if (!playback.playing) {
                if (mark != null) {
                    manual = null
                    lyrics.clearLyrics()
                    lyrics.setPlaybackAnchor(0, false)
                }
            } else if (mark != null) {
                mark.positionAt(SystemClock.elapsedRealtime())?.let { lyrics.setPlaybackAnchor(it, true) }
            }
        }

        BackHandler(stage || showLyrics || overlay.isNotEmpty()) {
            when {
                overlay.isNotEmpty() -> overlay = ""
                showLyrics -> showLyrics = false
                else -> stage = false
            }
        }
        fun markLyric(ms: Long) {
            val track = found?.manualTimedTrack ?: return
            if (!playback.playing) return
            val mark = RadioRecognition.anchor(ms, SystemClock.elapsedRealtime(), RadioPositionSource.Manual) ?: return
            lyrics.useSuppliedTrack(track)
            lyrics.setPlaybackAnchor(ms, true)
            manual = mark
            anchoring = false
        }

        val current = last?.takeIf { it.id == playback.stationId }
        val logo by produceState<Cover?>(null, current?.logoUrl) {
            value = null
            current?.logoUrl?.let { value = CoverLoader.load(it) }
        }
        Box(Modifier.fillMaxSize().background(Night)) {
            SignalBackdrop(playback.stationId.ifEmpty { last?.id.orEmpty() }, logo?.accent)
            Column(Modifier.fillMaxSize().padding(horizontal = 30.dp, vertical = 22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("S P O T V   /   R A D I O", color = Brass, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Text(if (stage) "The listening room" else "The world, on air.", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    }
                    RadioButton(if (stage) "Stations" else "Listening room", onClick = { stage = !stage; showLyrics = false })
                    RadioButton(if (reduced) "Motion: reduced" else "Motion: on", onClick = {
                        reduced = !reduced
                        prefs.edit().putBoolean("reducedMotion", reduced).apply()
                    })
                }
                if (stage) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(if (playback.wantsPlayback) "Pause" else "Play") {
                            if (playback.stationId.isEmpty()) last?.let(::rememberStation) else toggle()
                        }
                        RadioButton(if (showLyrics) "Hide lyrics" else "Lyrics") { showLyrics = !showLyrics }
                        if (manual != null && !showLyrics) {
                            RadioButton("Lyrics −0.5s") { manual?.positionAt(SystemClock.elapsedRealtime())?.let { markLyric((it - 500).coerceAtLeast(0)) } }
                            RadioButton("Lyrics +0.5s") { manual?.positionAt(SystemClock.elapsedRealtime())?.let { markLyric(it + 500) } }
                        }
                        Text(playback.status.uppercase(), color = Sea, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(if (manual == null) "No verified song clock" else "Manual lyrics sync", color = Soft, fontSize = 12.sp)
                    }
                    if (manual != null && !showLyrics && playback.playing) {
                        KineticLyrics(lyrics, beat, clock, Brass, 19f, Modifier.weight(1f).fillMaxWidth(), reduced, embedded = true)
                    } else if (showLyrics) {
                        if (playback.song == null && playback.stationId.isNotBlank() && !anchoring) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (suppliedByListener) Text("Entered by you · not verified by the station", color = Sea, fontSize = 12.sp)
                                RadioButton(if (suppliedByListener) "Change song" else "Enter artist and song") {
                                    enteredArtist = enteredSong?.artist.orEmpty()
                                    enteredTitle = enteredSong?.title.orEmpty()
                                    overlay = "song"
                                }
                                if (suppliedByListener) RadioButton("Clear song") { enteredSong = null }
                            }
                        }
                        if (lyricResult == RadioLyricResult.Unavailable) {
                            RadioButton("Retry lyrics") { lyricResult = null; lookupTry++ }
                        }
                        if (found?.manualTimedTrack != null) {
                            RadioButton(if (anchoring) "Read as text" else "Sync manually to a line") { anchoring = !anchoring }
                        }
                        if (anchoring && found?.manualTimedTrack != null) {
                            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                item { Text("Select the line as you hear it. This is a manual estimate.", color = Soft) }
                                items(found.manualTimedTrack.lines.take(200)) { line ->
                                    RadioButton(line.rawText, enabled = playback.playing) { markLyric(line.startTimeMs); showLyrics = false }
                                }
                            }
                        } else {
                            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                item {
                                    Text(when (lyricResult) {
                                        is RadioLyricResult.Found -> "Lyrics • timing not aligned • LRCLIB"
                                        RadioLyricResult.Ambiguous -> "Multiple recordings match. No lyrics shown."
                                        RadioLyricResult.NotFound -> "No matching lyrics found."
                                        RadioLyricResult.Unavailable -> "Lyrics service unavailable."
                                        null -> if (song == null) "Waiting for a reliable artist and title." else "Looking up lyrics…"
                                    }, color = Sea)
                                }
                                if (found != null) items(found.plainText.lines().take(250)) { line ->
                                    Text(line, color = Color.White, fontSize = 19.sp)
                                }
                            }
                        }
                    } else {
                        Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                Text(playback.stationName.ifBlank { last?.name ?: "Find a station to tune in" }, color = Sea, fontSize = 15.sp)
                                Text(song?.title ?: "Live radio", color = Color.White, fontSize = 51.sp, fontWeight = FontWeight.ExtraBold)
                                Text(song?.artist ?: "Song details appear when the station provides them.", color = Soft, fontSize = 17.sp)
                                if (suppliedByListener) Text("Entered by you", color = Sea, fontSize = 12.sp)
                            }
                            logo?.let { cover ->
                                Image(cover.image, contentDescription = "Station logo", modifier = Modifier.size(128.dp)
                                    .clip(RoundedCornerShape(22.dp)).background(Color(0xFF1D2B35)))
                            }
                        }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        listOf("Discover","Israel","Music","Talk","Favorites","Recent").forEach { option ->
                            RadioButton(if (facet == option) "● $option" else option, Modifier.then(if (option == "Discover") Modifier.focusRequester(homeFocus) else Modifier)) {
                                facet = option; search = ""; offset = 0; revision++
                            }
                        }
                        RadioButton("+ Stream") { overlay = "custom"; customName = ""; customUrl = "" }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(search, { search = it; offset = 0; if (facet in listOf("Favorites","Recent")) facet = "Discover" },
                            modifier = Modifier.weight(1f), singleLine = true,
                            label = { Text(if (searchFilter == "Country") "Country code, e.g. GB or IL" else "Search by " + searchFilter.lowercase()) })
                        RadioButton("Filter: $searchFilter") {
                            val choices = listOf("Name","Country","Language","Genre")
                            searchFilter = choices[(choices.indexOf(searchFilter) + 1) % choices.size]; offset = 0
                        }
                        RadioButton("Clear", enabled = search.isNotEmpty()) { search = ""; offset = 0 }
                    }
                    val visible = when (facet) { "Favorites" -> favorites; "Recent" -> recent; else -> rows }
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (stale) item { Text("Offline directory · showing saved results", color = Brass) }
                        items(visible, key = RadioStation::id) { station ->
                            StationRow(station, station.id == playback.stationId, favorites.any { it.id == station.id },
                                ready = controller != null, tune = { rememberStation(station) }, favorite = { favorite(station) })
                        }
                        if (loading && facet !in listOf("Favorites","Recent")) item { Text("Finding stations…", color = Soft) }
                        if (failure && facet !in listOf("Favorites","Recent")) item {
                            RadioButton("Directory unavailable · retry") { revision++ }
                        }
                        if (!loading && !failure && visible.isEmpty()) item { Text("No stations here yet.", color = Soft) }
                        if (next != null && facet !in listOf("Favorites","Recent")) item {
                            RadioButton("More stations", enabled = !loading) { next?.let { offset = it } }
                        }
                    }
                    Row(Modifier.fillMaxWidth().background(Color(0xE61E2D39), RoundedCornerShape(16.dp)).padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(playback.stationName.ifBlank { last?.name ?: "Nothing tuned yet" }, color = Color.White, maxLines = 1)
                            Text(song?.let { "${it.artist} · ${it.title}" } ?: playback.status, color = Sea, fontSize = 12.sp, maxLines = 1)
                        }
                        if (current != null) RadioButton(if (favorites.any { it.id == current.id }) "★" else "☆") { favorite(current) }
                        RadioButton(if (playback.wantsPlayback) "Pause" else "Play", enabled = last != null && controller != null) {
                            if (playback.stationId.isBlank()) last?.let(::rememberStation) else toggle()
                        }
                        RadioButton("Open stage") { stage = true; showLyrics = false }
                    }
                }
            }
        }
        LaunchedEffect(Unit) { homeFocus.requestFocus() }
        if (overlay == "song") {
            val identity = RadioRecognition.fromManual(enteredArtist, enteredTitle, playback.stationName)
            AlertDialog(onDismissRequest = { overlay = "" }, title = { Text("What song are you hearing?") }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Some live streams send no song details. Enter the song you hear to look up lyrics. This won't start automatic synchronization.", color = Soft)
                    OutlinedTextField(enteredArtist, { enteredArtist = it }, label = { Text("Artist") }, singleLine = true)
                    OutlinedTextField(enteredTitle, { enteredTitle = it }, label = { Text("Song title") }, singleLine = true)
                }
            }, confirmButton = { RadioButton("Find lyrics", enabled = identity != null) {
                enteredSong = identity; anchoring = false; manual = null
                lyrics.clearLyrics(); lyrics.setPlaybackAnchor(0, false)
                showLyrics = true; overlay = ""
            } }, dismissButton = { RadioButton("Cancel") { overlay = "" } })
        }
        if (overlay == "custom") {
            val station = RadioStation.custom(customName, customUrl)
            AlertDialog(onDismissRequest = { overlay = "" }, title = { Text("Tune a custom stream") }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(customName, { customName = it }, label = { Text("Station name") }, singleLine = true)
                    OutlinedTextField(customUrl, { customUrl = it }, label = { Text("HTTP or HTTPS stream URL") }, singleLine = true)
                }
            }, confirmButton = { RadioButton("Tune in", enabled = station != null && controller != null) {
                station?.let(::rememberStation); overlay = ""
            } }, dismissButton = { RadioButton("Cancel") { overlay = "" } })
        }
    }
}

@Composable
private fun SignalBackdrop(station: String, stationColor: Color?) {
    val palette = listOf(Color(0xFF243C49),Color(0xFF193A36),Color(0xFF322A47),Color(0xFF49332D))
    val fallback = palette[(station.hashCode() and Int.MAX_VALUE) % palette.size]
    val color = stationColor?.let { androidx.compose.ui.graphics.lerp(fallback, it, 0.24f) } ?: fallback
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Brush.radialGradient(listOf(color, Night), center = Offset(size.width * .80f, size.height * .47f),
            radius = size.width * .72f))
        repeat(7) { i ->
            drawCircle(Sea.copy(alpha = .05f + i * .007f), radius = size.height * (.13f + i * .065f),
                center = Offset(size.width * .84f, size.height * .48f), style = Stroke(1.5.dp.toPx()))
        }
    }
}

@Composable
private fun RadioButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Button(onClick = onClick, enabled = enabled, shape = shape, modifier = modifier
        .onFocusChanged { focused = it.hasFocus }
        .border(2.dp, if (focused) Brass else Color.Transparent, shape),
        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 5.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (focused) Brass else Color(0xFF253441),
            contentColor = if (focused) Night else Color.White)) {
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp)
    }
}

@Composable
private fun StationRow(station: RadioStation, active: Boolean, saved: Boolean, ready: Boolean, tune: () -> Unit, favorite: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(if (active) Color(0xFF1F423E) else Color(0x9C202E37), RoundedCornerShape(12.dp))
        .padding(horizontal = 9.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        RadioButton(if (active) "● " + station.name else station.name, Modifier.weight(1.7f), ready, tune)
        val details = listOfNotNull(station.country.ifBlank { null }, station.codec.ifBlank { null },
            station.bitrateKbps?.let { "$it kbps" }, if (!station.available) "Unverified" else null).joinToString("  ·  ")
        Text(details, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, color = Soft, fontSize = 12.sp)
        RadioButton(if (saved) "★ Saved" else "☆ Save", onClick = favorite)
    }
}
