package com.almog.spotv.lyrics.kinetic

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.almog.spotv.TvPrefs
import com.almog.spotv.lyrics.mobile.LyricsFonts
import com.almog.spotv.lyrics.mobile.parser.RtlDetector
import com.almog.spotv.lyrics.model.LyricLine
import com.almog.spotv.lyrics.viewmodel.LyricsViewModel
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One displayed word (syllables with no space between them are joined). */
internal data class KPart(val offsets: IntRange, val startMs: Long, val endMs: Long)
internal class KWord(
    val text: String, val startMs: Long, val endMs: Long, val motion: Motion,
    val parts: List<KPart> = emptyList(),
)

internal fun wordsOf(line: LyricLine, beatPeriodMs: Float): List<KWord> {
    if (!line.isWordSynced) return emptyList()
    val out = ArrayList<KWord>()
    if (line.words.isNotEmpty()) {
        var sb = StringBuilder()
        var start = 0L
        var end = 0L
        var parts = ArrayList<KPart>()
        for ((i, w) in line.words.withIndex()) {
            val chunk = w.text.trim()
            if (chunk.isNotEmpty()) {
                if (sb.isEmpty()) {
                    start = w.startTimeMs
                    end = w.endTimeMs
                } else end = maxOf(end, w.endTimeMs)
                val offset = sb.length
                sb.append(chunk)
                parts += KPart(offset until sb.length, w.startTimeMs, w.endTimeMs)
            }
            val last = i == line.words.lastIndex
            if (w.trailingSpace || last || w.text.endsWith(" ")) {
                val t = sb.toString()
                if (t.isNotBlank()) out.add(KWord(t, start, end, WordMotion.classify(t, end - start, beatPeriodMs), parts))
                sb = StringBuilder()
                parts = ArrayList()
            }
        }
    }
    return out
}

/** The song's playback position, updated every frame while playing. Read it only in draw / layer blocks. */
@Composable
fun rememberLyricsClock(vm: LyricsViewModel): () -> Long {
    val state = vm.uiState.collectAsState()
    val pos = remember { mutableLongStateOf(state.value.anchor.positionMs) }
    LaunchedEffect(state) {
        snapshotFlow { state.value.anchor.isPlaying }.collectLatest { playing ->
            if (!playing) {
                // A paused seek can change the lyric, but it does not need a frame loop.
                snapshotFlow { state.value.anchor.positionMs }.collect { pos.longValue = it }
                return@collectLatest
            }
            var shown = pos.longValue.toDouble()
            var last = 0L
            while (true) {
                val now = withFrameNanos { it }
                val dtMs = if (last == 0L) 16.0 else ((now - last) / 1_000_000.0).coerceIn(0.0, 100.0)
                last = now
                val a = state.value.anchor
                val target = a.positionMs + (android.os.SystemClock.elapsedRealtime() - a.anchorRealtimeMs) * a.speed.toDouble()
                shown += dtMs * a.speed
                val err = target - shown
                shown = if (kotlin.math.abs(err) > 600.0) target else shown + err * 0.06
                pos.longValue = shown.toLong()
            }
        }
    }
    return remember(pos) { { pos.longValue } }
}

/**
 * "Stage": one line at a time, set huge. Each word rises into place just before it is sung and
 * lights up in the accent colour while it is sung; the next line waits small underneath.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalAnimationApi::class)
@Composable
fun KineticLyrics(
    viewModel: LyricsViewModel,
    beat: BeatClock,
    positionMs: () -> Long,
    accent: Color,
    baseSp: Float,
    modifier: Modifier = Modifier,
    reducedMotion: Boolean = false,
    embedded: Boolean = false,
    showPreview: Boolean = true,
) {
    val context = LocalContext.current
    val prefs = remember { TvPrefs.prefs(context) }
    val pulseOn = remember { prefs.getBoolean(TvPrefs.BEAT_PULSE, false) }
    val fontKey = remember { prefs.getString(LyricsFonts.PREF_LYRICS_FONT, LyricsFonts.DEFAULT_KEY) }
    val family = remember(fontKey) {
        LyricsFonts.find(fontKey).resId?.let { FontFamily(Font(it, FontWeight.Bold)) } ?: FontFamily.Default
    }

    val ui = viewModel.uiState.collectAsState()
    val track = ui.value.track
    val timeline = remember(track) { track?.let { KineticTimelineBuilder.build(it) } }
    if (timeline == null || timeline.entries.isEmpty()) return

    val active by remember(timeline) { derivedStateOf { timeline.activeIndex(positionMs()) } }

    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    BoxWithConstraints(modifier.fillMaxSize()) {
        val screenW = maxWidth
        val screenH = maxHeight
        val render: @Composable (Int) -> Unit = { idx ->
            val entry = timeline.entries.getOrNull(idx)
            val next = remember(timeline, idx) {
                var upcoming: LyricBlock? = null
                for (i in (idx + 1) until timeline.entries.size) {
                    val candidate = timeline.entries[i] as? LyricBlock ?: continue
                    upcoming = candidate
                    break
                }
                upcoming
            }
            Box(Modifier.fillMaxSize()) {
                // A soft shade at the bottom keeps the preview and progress line readable on bright covers.
                if (!embedded) Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .fillMaxHeight(0.28f)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.4f)))),
                )
                when (entry) {
                    is LyricBlock -> {
                        val text = entry.lead.rawText.ifBlank { entry.lead.words.joinToString(" ") { it.text.trim() } }
                        // As big as possible while the whole line still fits in the space above the preview.
                        val availW = screenW.value * 0.86f
                        val availH = screenH.value * if (embedded) 0.58f else 0.63f
                        val maxSp = baseSp * 3.6f
                        val minSp = baseSp * 0.9f
                        // Measure the real text, not a guess: the largest size whose wrapped height fits.
                        val sp = if (embedded) baseSp * 1.25f else remember(entry, family, screenW, screenH, baseSp) {
                            val wPx = with(density) { (availW * 0.9f).dp.roundToPx() }
                            val hPx = with(density) { (availH * 0.93f).dp.roundToPx() }
                            fun fits(size: Float): Boolean {
                                val r = measurer.measure(
                                    androidx.compose.ui.text.AnnotatedString(text),
                                    androidx.compose.ui.text.TextStyle(
                                        fontSize = size.sp, fontWeight = FontWeight.ExtraBold, fontFamily = family,
                                        lineHeight = (size * 1.02f).sp,
                                    ),
                                    constraints = androidx.compose.ui.unit.Constraints(maxWidth = wPx),
                                )
                                return r.size.height <= hPx
                            }
                            var lo = minSp
                            var hi = maxSp
                            repeat(9) {
                                val mid = (lo + hi) / 2f
                                if (fits(mid)) lo = mid else hi = mid
                            }
                            lo * (1f + 0.06f * entry.emphasis).coerceAtMost(1.06f) * 0.94f
                        }
                        val words = remember(entry, beat.periodMs) {
                            wordsOf(entry.lead, beat.periodMs)
                        }
                        val rtl = remember(entry) { RtlDetector.isRtl(text) }
                        androidx.compose.runtime.CompositionLocalProvider(
                            androidx.compose.ui.platform.LocalLayoutDirection provides
                                if (rtl) androidx.compose.ui.unit.LayoutDirection.Rtl else androidx.compose.ui.unit.LayoutDirection.Ltr,
                        ) {
                            Column(
                                Modifier
                                    .align(Alignment.CenterStart)
                                    .fillMaxWidth()
                                    // Never clip: a line that needs one more row than estimated must still show every word.
                                    .wrapContentHeight(unbounded = true)
                                    .graphicsLayer {
                                        if (embedded) return@graphicsLayer
                                        // Once a line is done it settles back a little, so the eye moves on.
                                        val isLast = idx == timeline.entries.lastIndex
                                        val d = ((positionMs() - entry.endMs - (if (isLast) 1200L else 1500L)) / (if (isLast) 3000f else 2000f)).coerceIn(0f, 1f)
                                        val eased = d * d * (3f - 2f * d)
                                        // The final line lets go slowly: it fades out completely and sinks a touch.
                                        alpha = 1f - (if (isLast) 1f else 0.5f) * eased
                                        if (isLast) {
                                            val sc = 1f - 0.04f * eased
                                            scaleX = sc; scaleY = sc
                                        }
                                        // A slow drift across the length of the line keeps the screen alive.
                                        val prog = ((positionMs() - entry.startMs).toFloat() / (entry.endMs - entry.startMs).coerceAtLeast(500L)).coerceIn(0f, 1f)
                                        translationX = if (reducedMotion || embedded) 0f else (0.5f - prog) * 16.dp.toPx()
                                    }
                                    .padding(start = screenW * 0.07f, end = screenW * 0.07f, top = screenH * (if (embedded) 0.12f else 0.22f), bottom = screenH * (if (embedded) 0.20f else 0.15f)),
                                horizontalAlignment = Alignment.Start,
                            ) {
                                if (embedded) {
                                    ShowtimeParagraph(
                                        raw = text, words = words, fontFamily = family, baseSp = baseSp,
                                        maxHeight = screenH * 0.60f, clock = positionMs,
                                        accent = accent, reducedMotion = reducedMotion,
                                    )
                                } else if (words.isEmpty()) {
                                    Text(text, fontFamily = family, color = Color.White,
                                        fontSize = sp.sp, lineHeight = (sp * 1.05f).sp,
                                        fontWeight = FontWeight.ExtraBold)
                                } else FlowRow(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.Start,
                                    verticalArrangement = Arrangement.spacedBy((sp * -0.04f).dp),
                                ) {
                                    words.forEachIndexed { i, w ->
                                        val wordSize = sp * sizeFactor(w, i == words.lastIndex && words.size >= 3)
                                        StageWord(w, wordSize, family, positionMs, beat, pulseOn, accent,
                                            reducedMotion = reducedMotion, modifier = Modifier.align(Alignment.Bottom))
                                    }
                                }
                                entry.lead.translation?.takeIf { it.isNotBlank() }?.let {
                                    Text(
                                        it, color = Color.White.copy(alpha = 0.55f), fontSize = (sp * 0.34f).sp,
                                        fontFamily = family, modifier = Modifier.padding(top = (sp * 0.2f).dp),
                                    )
                                }
                            }
                            if (entry.backgrounds.isNotEmpty()) {
                                // Backing vocals ("ooh", echoes): top right, in a band the main text never enters.
                                Column(
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(top = screenH * 0.05f, end = screenW * 0.05f)
                                        .fillMaxWidth(0.5f),
                                    horizontalAlignment = Alignment.End,
                                ) {
                                    for (bg in entry.backgrounds.take(2)) {
                                        if (bg.isWordSynced) {
                                            val bgWords = remember(bg, beat.periodMs) { wordsOf(bg, beat.periodMs) }
                                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                                for (w in bgWords) StageWord(w, baseSp * 0.7f, family, positionMs, beat, false, accent,
                                                    italic = true, reducedMotion = reducedMotion)
                                            }
                                        } else {
                                            Text(bg.rawText, color = Color.White.copy(alpha = 0.6f),
                                                fontSize = (baseSp * 0.7f).sp, maxLines = 1)
                                        }
                                    }
                                }
                            }
                            // Fixed above the next-line preview, so a tall lyric can never push it out of view.
                            if (showPreview) LineTimer(
                                entry, positionMs, accent,
                                Modifier
                                    .align(Alignment.BottomStart)
                                    .padding(start = screenW * 0.07f, bottom = screenH * (if (embedded) 0.17f else 0.1f))
                                    .fillMaxWidth(0.3f)
                                    .height(3.dp),
                                refreshMs = if (embedded) 66L else 1L,
                            )
                        }
                    }
                    is BreakEntry -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (embedded) {
                            ShowtimeInterlude(entry, next?.startMs, positionMs, accent, baseSp)
                        } else {
                            BreakRing(entry, beat, positionMs, pulseOn && !reducedMotion, accent, size = (baseSp * 3.2f).dp)
                        }
                    }
                    null -> Unit
                }
                val currentText = (entry as? LyricBlock)?.lead?.rawText?.trim().orEmpty()
                val nextText = next?.lead?.rawText?.trim().orEmpty()
                // A repeated line would just show the same words twice.
                if (showPreview && next != null && !nextText.equals(currentText, ignoreCase = true)) {
                    Text(
                        next.lead.rawText.ifBlank { next.lead.words.joinToString(" ") { it.text.trim() } },
                        color = Color.White.copy(alpha = 0.38f),
                        fontSize = (baseSp * 0.62f).sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = family,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = screenW * 0.07f, end = screenW * 0.07f, bottom = screenH * 0.04f),
                    )
                }
            }
        }
        if (embedded) {
            // One foreground lyric slot: no retained outgoing line or opacity change.
            val entrance = remember(active, reducedMotion) {
                androidx.compose.animation.core.Animatable(if (reducedMotion) 1f else 0f)
            }
            LaunchedEffect(entrance) {
                if (!reducedMotion) entrance.animateTo(1f, tween(310,
                    easing = androidx.compose.animation.core.FastOutSlowInEasing))
            }
            Box(Modifier.fillMaxSize().graphicsLayer { translationY = (1f - entrance.value) * 12.dp.toPx() }) {
                androidx.compose.runtime.key(active) { render(active) }
            }
        } else {
            AnimatedContent(
                targetState = active,
                transitionSpec = {
                    if (reducedMotion) {
                        androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
                    } else {
                        fadeIn(tween(450, delayMillis = 180)) togetherWith
                            (fadeOut(tween(520, easing = androidx.compose.animation.core.FastOutSlowInEasing)) +
                                slideOutVertically(tween(650, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { -it / 10 })
                    }
                },
                label = "line",
                modifier = Modifier.fillMaxSize(),
            ) { index -> render(index) }
        }
    }
}


/** Countdown is only offered when the synchronized track has a real next lyric. */
internal fun cueSecondsRemaining(nextStartMs: Long?, currentMs: Long): Long? =
    nextStartMs?.let {
        val remaining = (it - currentMs).coerceAtLeast(0L)
        remaining / 1000L + if (remaining % 1000L > 0L) 1L else 0L
    }

@Composable
private fun ShowtimeInterlude(
    entry: BreakEntry, nextStartMs: Long?, positionMs: () -> Long, accent: Color, baseSp: Float,
) {
    val seconds by remember(nextStartMs, positionMs) {
        derivedStateOf { cueSecondsRemaining(nextStartMs, positionMs()) }
    }
    Column(Modifier.fillMaxWidth(0.86f), horizontalAlignment = Alignment.Start) {
        Text("INTERLUDE", fontWeight = FontWeight.SemiBold,
            letterSpacing = 3.sp, fontSize = (baseSp * 0.40f).sp, color = Color.White.copy(alpha = 0.64f))
        Text(
            when (val left = seconds) {
                null -> "Between the lines"
                0L -> "Incoming"
                in 1L..15L -> "Next line in ${left}s"
                else -> "Let the music breathe"
            },
            fontSize = (baseSp * 1.28f).sp, color = Color.White, fontWeight = FontWeight.Light,
            modifier = Modifier.padding(top = 10.dp, bottom = 19.dp),
        )
        Canvas(Modifier.fillMaxWidth(0.57f).height(3.dp)) {
            val end = nextStartMs ?: entry.endMs
            val span = (end - entry.startMs).coerceAtLeast(1L)
            val fraction = ((positionMs() - entry.startMs).toFloat() / span).coerceIn(0f, 1f)
            val mid = size.height / 2f
            drawLine(Color.White.copy(alpha = 0.15f), Offset(0f, mid), Offset(size.width, mid),
                strokeWidth = size.height, cap = StrokeCap.Round)
            drawLine(accent, Offset(0f, mid), Offset(size.width * fraction, mid),
                strokeWidth = size.height, cap = StrokeCap.Round)
        }
    }
}

private val SMALL_WORDS = setOf("a", "an", "the", "of", "to", "in", "on", "at", "and", "or", "i", "i'm", "it", "is", "my", "me", "so", "but")

/** Editorial rhythm: held and shouted words are set larger, little connecting words smaller. */
private fun sizeFactor(w: KWord, lastWord: Boolean): Float = when {
    w.motion == Motion.Shake -> 1.18f
    w.motion == Motion.Held -> 1.15f
    w.text.lowercase().trim { !it.isLetter() && it != '\'' } in SMALL_WORDS -> 0.9f
    lastWord -> 1.08f
    else -> 1f
}

/** A thin line under the lyric that fills as the line is sung. */
@Composable
private fun LineTimer(block: LyricBlock, positionMs: () -> Long, accent: Color, modifier: Modifier, refreshMs: Long) {
    val total = (block.endMs - block.startMs).coerceAtLeast(500L)
    val progress = remember(block, positionMs, refreshMs) {
        derivedStateOf {
            val elapsed = (positionMs() - block.startMs).coerceAtLeast(0L)
            ((elapsed - elapsed.mod(refreshMs)).toFloat() / total).coerceIn(0f, 1f)
        }
    }
    Canvas(modifier) {
        val p = progress.value
        drawRect(Color.White.copy(alpha = 0.14f), size = Size(size.width, size.height))
        drawRect(accent, size = Size(size.width * p, size.height))
    }
}

/**
 * One word: rises into place just before it is sung and lights up as it is sung. Words that are
 * not near their moment are drawn statically (no per-frame work), so only a few words animate at once.
 */
@Composable
private fun StageWord(
    w: KWord,
    sp: Float,
    family: FontFamily,
    positionMs: () -> Long,
    beat: BeatClock,
    pulseOn: Boolean,
    accent: Color,
    italic: Boolean = false,
    reducedMotion: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val pose = remember { WordPose() }
    val style = androidx.compose.ui.text.TextStyle(
        fontSize = sp.sp, fontWeight = FontWeight.ExtraBold, fontFamily = family, lineHeight = (sp * 1.02f).sp,
        fontStyle = if (italic) androidx.compose.ui.text.font.FontStyle.Italic else androidx.compose.ui.text.font.FontStyle.Normal,
    )
    if (reducedMotion) {
        val sung by remember(w) { derivedStateOf { positionMs() >= w.startMs } }
        Text(w.text, style = style, softWrap = false,
            color = Color.White.copy(alpha = if (sung) 1f else 0.46f),
            modifier = modifier.padding(end = (sp * 0.24f).dp))
        return
    }
    // 0 = not yet, 1 = animating, 2 = done. Changes only a few times per word.
    val phase by remember(w) {
        androidx.compose.runtime.derivedStateOf {
            val p = positionMs()
            when {
                p < w.startMs - 800L -> 0
                p <= w.endMs + 1400L -> 1
                else -> 2
            }
        }
    }
    // The word being sung glows in a light tint of the cover colour, then settles to white.
    val tint = remember(accent) { androidx.compose.ui.graphics.lerp(accent, Color.White, 0.4f) }
    val letters = remember(w) {
        if (w.motion == Motion.Held && w.endMs - w.startMs >= 1000L && !italic) com.almog.spotv.lyrics.model.extractGraphemeClusters(w.text) else emptyList()
    }
    val base = modifier.padding(end = (sp * 0.24f).dp)
    val mod = when (phase) {
        0 -> base.graphicsLayer { alpha = 0f }
        2 -> base
        else -> base.graphicsLayer {
            val pos = positionMs()
            val t = ((pos - w.startMs + 700L) / 800f).coerceIn(0f, 1f)
            // Rises with a very small overshoot, then settles: alive, not bouncy.
            val u = t - 1f
            val back = 1f + 2.1f * u * u * u + 1.1f * u * u
            WordMotion.pose(w.motion, pos - w.startMs, w.endMs - w.startMs, if (pulseOn) beat.pulse(pos) else 0f, pose)
            alpha = (t * 2.4f).coerceIn(0f, 1f)
            translationY = (1f - back) * sp.sp.toPx() * 0.38f
            scaleX = pose.scaleX
            scaleY = pose.scaleY
            transformOrigin = TransformOrigin(0.5f, 0.85f)
        }
    }
    Box(mod) {
        if (letters.size >= 2) {
            // A held note: the light and a small lift travel through the letters as it is sung.
            androidx.compose.foundation.layout.Row {
                val n = letters.size
                letters.forEachIndexed { i, ch ->
                    val ls = w.startMs + (w.endMs - w.startMs) * i / n
                    val letterMod = if (phase == 1) {
                        Modifier.graphicsLayer {
                            val q = ((positionMs() - ls) / (0.4f * (w.endMs - w.startMs))).coerceIn(0f, 1f)
                            translationY = -kotlin.math.sin(Math.PI.toFloat() * q) * sp.sp.toPx() * 0.05f
                        }
                    } else {
                        Modifier
                    }
                    Box(letterMod) {
                        LitText(ch, style, phase, positionMs, ls, w.startMs + (w.endMs - w.startMs) * (i + 1) / n, tint)
                    }
                }
            }
        } else {
            LitText(w.text, style, phase, positionMs, w.startMs, w.endMs, tint)
        }
    }
}

/** Dim text with a bright copy on top, revealed from one end to the other as the word is sung. */
@Composable
private fun LitText(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    phase: Int,
    positionMs: () -> Long,
    startMs: Long,
    endMs: Long,
    tint: Color,
) {
    if (phase == 2) {
        Text(text, style = style, color = Color.White, softWrap = false)
        return
    }
    Text(text, style = style, color = Color.White.copy(alpha = 0.45f), softWrap = false)
    if (phase == 1) {
        // A clip, not an offscreen mask: cheap enough for any TV GPU.
        Text(
            text, style = style, color = Color.White, softWrap = false,
            modifier = Modifier.drawWithContent {
                val dur = (endMs - startMs).coerceAtLeast(140L)
                val f = ((positionMs() - startMs).toFloat() / dur).coerceIn(0f, 1f)
                if (f > 0f) {
                    val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
                    val x = size.width * f
                    clipRect(left = if (rtl) size.width - x else 0f, right = if (rtl) size.width else x) {
                        this@drawWithContent.drawContent()
                    }
                }
            },
        )
        // The same word again in the tint, fading away once it has been sung.
        Text(
            text, style = style, color = tint, softWrap = false,
            modifier = Modifier
                .graphicsLayer {
                    val pos = positionMs()
                    alpha = if (pos <= endMs) 0.85f else (0.85f * (1f - (pos - endMs) / 550f)).coerceIn(0f, 0.85f)
                }
                .drawWithContent {
                    val dur = (endMs - startMs).coerceAtLeast(140L)
                    val f = ((positionMs() - startMs).toFloat() / dur).coerceIn(0f, 1f)
                    if (f > 0f) {
                        val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
                        val x = size.width * f
                        clipRect(left = if (rtl) size.width - x else 0f, right = if (rtl) size.width else x) {
                            this@drawWithContent.drawContent()
                        }
                    }
                },
        )
    }
}

/** A ring that fills as an instrumental break runs out, with a soft beat in the middle. */
@Composable
private fun BreakRing(
    entry: BreakEntry,
    beat: BeatClock,
    positionMs: () -> Long,
    pulseOn: Boolean,
    accent: Color,
    size: Dp,
) {
    Canvas(Modifier.size(size)) {
        val pos = positionMs()
        val total = (entry.endMs - entry.startMs).coerceAtLeast(1L)
        val p = ((pos - entry.startMs).toFloat() / total).coerceIn(0f, 1f)
        val stroke = this.size.minDimension * 0.07f
        val inset = stroke
        val arcSize = Size(this.size.width - inset * 2, this.size.height - inset * 2)
        drawArc(Color.White.copy(alpha = 0.16f), 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
        drawArc(accent, -90f, 360f * p, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        val pulse = if (pulseOn) beat.pulse(pos) else 0f
        val breathe = (kotlin.math.sin(pos / 700f) * 0.5f + 0.5f)
        val r = this.size.minDimension * (0.15f + 0.03f * breathe + 0.05f * pulse)
        drawCircle(accent.copy(alpha = 0.55f + 0.35f * pulse), r, center)
    }
}

