package com.almog.spotv.lyrics.kinetic

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas as ImageCanvas
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val SHOWTIME_SETTLE_MS = 420L
private const val INK_PIXEL_BUDGET = 1_250_000L

/** A held note blooms and lets go, instead of repeating the attack of a short word. */
internal fun showtimeHeldBloom(elapsedMs: Long, durationMs: Long): Float {
    if (durationMs < 330L || elapsedMs <= 0L || elapsedMs >= durationMs + SHOWTIME_SETTLE_MS) return 0f
    val crest = (durationMs * 0.56f).coerceIn(190f, 1050f)
    val end = durationMs.toFloat() + SHOWTIME_SETTLE_MS
    val progress = if (elapsedMs <= crest) elapsedMs / crest else (end - elapsedMs) / (end - crest)
    val t = progress.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private data class InkSlice(val bounds: Rect, val offset: IntOffset, val size: IntSize)

private fun Rect.inkSlice(size: IntSize): InkSlice? {
    val x = floor(left).toInt().coerceIn(0, size.width)
    val y = floor(top).toInt().coerceIn(0, size.height)
    val right = ceil(right).toInt().coerceIn(x, size.width)
    val bottom = ceil(bottom).toInt().coerceIn(y, size.height)
    return if (right > x && bottom > y) InkSlice(this, IntOffset(x, y), IntSize(right - x, bottom - y)) else null
}

/** Use Kinetic's actual word motion and ease its end without a screen-wide effect. */
internal fun showtimeWordPose(motion: Motion, elapsedMs: Long, durationMs: Long, pose: WordPose) {
    val tail = ((elapsedMs - durationMs.coerceAtLeast(0L)).toFloat() / SHOWTIME_SETTLE_MS).coerceIn(0f, 1f)
    val settle = 1f - tail * tail * (3f - 2f * tail)
    WordMotion.pose(motion, elapsedMs, durationMs, pulse = 0f, pose = pose)
    pose.scaleX = 1f + (pose.scaleX - 1f) * settle
    pose.scaleY = 1f + (pose.scaleY - 1f) * settle
    pose.dyEm *= settle
    pose.glow *= settle
}

internal fun showtimeWordFade(elapsedMs: Long, durationMs: Long): Float {
    val rampMs = (durationMs / 3L).coerceIn(1L, 125L)
    val t = (elapsedMs.toFloat() / rampMs).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

internal data class ProjectionParagraph(val text: String, val ranges: List<IntRange>)

internal fun projectionParagraph(raw: String, words: List<String>): ProjectionParagraph {
    if (words.isEmpty()) return ProjectionParagraph(raw, emptyList())
    val ranges = ArrayList<IntRange>(words.size)
    var cursor = 0
    for (word in words) {
        val start = raw.indexOf(word, cursor, ignoreCase = true)
        if (start < 0 || raw.substring(cursor, start).any { it.isLetterOrDigit() }) break
        cursor = start + word.length
        ranges += start until cursor
    }
    if (ranges.size == words.size && raw.substring(cursor).none { it.isLetterOrDigit() }) {
        return ProjectionParagraph(raw, ranges)
    }
    ranges.clear()
    val joined = buildString {
        for (word in words) {
            if (isNotEmpty()) append(' ')
            val start = length
            append(word)
            ranges += start until length
        }
    }
    return ProjectionParagraph(joined, ranges)
}

/** Visual stagger, not transcription timing. Never crosses the provider's cue boundary. */
internal fun letterAttackOffset(durationMs: Long, index: Int, count: Int): Long {
    if (count <= 1 || durationMs <= 0L) return 0L
    return (durationMs / 2).coerceAtMost(560L) * index.coerceIn(0, count - 1) / (count - 1)
}

internal fun projectionParts(word: KWord, range: IntRange): List<KPart> {
    val parts = word.parts.ifEmpty { listOf(KPart(word.text.indices, word.startMs, word.endMs)) }
    return parts.map { part ->
        part.copy(offsets = (range.first + part.offsets.first)..(range.first + part.offsets.last))
    }
}

private data class InkCue(
    val boxes: List<Rect>, val startMs: Long, val endMs: Long, val motion: Motion,
    val staggerMs: Long = 0L, val spreadPx: Float? = null,
)

private fun projectionCues(
    layout: TextLayoutResult, text: String, range: IntRange, word: KWord, reducedMotion: Boolean,
): List<InkCue> {
    val parts = projectionParts(word, range)
    // Keep shaped scripts and ligatures intact rather than moving partial glyphs.
    val independent = range.count() <= 24 &&
        range.all { text[it] in 'a'..'z' || text[it] in 'A'..'Z' } &&
        layout.getLineForOffset(range.first) == layout.getLineForOffset(range.last)
    val cells = if (independent) range.map { layout.getBoundingBox(it) } else emptyList()
    if (cells.isEmpty() || cells.any { it.width <= 0f } ||
        cells.zipWithNext().any { (a, b) -> a.right > b.left + 0.5f }) {
        return listOf(InkCue(inkRuns(layout, text, range).map(InkRun::box), word.startMs, word.endMs, word.motion))
    }
    val center = (cells.first().left + cells.last().right) * 0.5f
    return parts.flatMap { part ->
        val boxes = part.offsets.map { cells[it - range.first] }
        val duration = (part.endMs - part.startMs).coerceAtLeast(0L)
        val motion = when {
            duration >= 550L -> Motion.Held
            word.motion == Motion.Shake -> Motion.Shake
            else -> Motion.Normal
        }
        if (reducedMotion || boxes.size < 2 || duration < 150L) {
            val ink = Rect(boxes.first().left, boxes.first().top, boxes.last().right, boxes.last().bottom)
            listOf(InkCue(listOf(ink), part.startMs, part.endMs, motion))
        } else boxes.mapIndexed { index, box ->
            InkCue(listOf(box), part.startMs, part.endMs, motion,
                letterAttackOffset(duration, index, boxes.size), box.center.x - center)
        }
    }
}

private data class InkRun(val box: Rect, val rtl: Boolean)

private fun inkRuns(layout: TextLayoutResult, raw: String, range: IntRange): List<InkRun> {
    val runs = ArrayList<InkRun>()
    var offset = range.first
    var previousLine = -1
    while (offset <= range.last) {
        val rect = layout.getBoundingBox(offset)
        val line = layout.getLineForOffset(offset)
        val rtl = layout.getBidiRunDirection(offset) == ResolvedTextDirection.Rtl
        val previous = runs.lastOrNull()
        if (rect.width > 0f) {
            if (previous != null && line == previousLine && previous.rtl == rtl) {
                val box = previous.box
                runs[runs.lastIndex] = InkRun(Rect(minOf(box.left, rect.left), minOf(box.top, rect.top),
                    maxOf(box.right, rect.right), maxOf(box.bottom, rect.bottom)), rtl)
            } else {
                runs += InkRun(rect, rtl)
            }
            previousLine = line
        }
        offset += Character.charCount(Character.codePointAt(raw, offset))
    }
    return runs
}

/** One balanced paragraph. Word focus moves its existing glyphs without reflowing the line. */
@Composable
internal fun ShowtimeParagraph(
    raw: String, words: List<KWord>, fontFamily: FontFamily, baseSp: Float, maxHeight: Dp,
    clock: () -> Long, accent: Color, reducedMotion: Boolean,
) {
    val paragraph = remember(raw, words) { projectionParagraph(raw, words.map(KWord::text)) }
    val annotated = remember(paragraph) { AnnotatedString(paragraph.text) }
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = with(density) { maxWidth.roundToPx().coerceAtLeast(1) }
        val cap = with(density) { maxHeight.roundToPx().coerceAtLeast(1) }
        val layout = remember(annotated, width, cap, density, direction, baseSp, fontFamily) {
            fun measure(sp: Float) = measurer.measure(
                annotated, TextStyle(fontSize = sp.sp, lineHeight = (sp * 1.03f).sp,
                    fontWeight = FontWeight.ExtraBold, fontFamily = fontFamily, lineBreak = LineBreak.Heading),
                constraints = Constraints(minWidth = width, maxWidth = width),
                layoutDirection = direction,
            )
            var low = (baseSp * 0.62f).coerceAtLeast(10f)
            var high = (baseSp * 2.66f).coerceAtLeast(low)
            var best = measure(high)
            if (best.size.height > cap || best.lineCount > 3 || best.didOverflowWidth) {
                best = measure(low)
                repeat(6) {
                    val size = (low + high) * 0.5f
                    val candidate = measure(size)
                    if (candidate.size.height <= cap && !candidate.didOverflowWidth && candidate.lineCount <= 3) {
                        best = candidate
                        low = size
                    } else {
                        high = size
                    }
                }
            }
            best
        }
        val cues = remember(layout, paragraph, words, reducedMotion) {
            paragraph.ranges.flatMapIndexed { i, range ->
                projectionCues(layout, paragraph.text, range, words[i], reducedMotion)
            }
        }
        val lastEnd = remember(cues, reducedMotion) {
            cues.maxOfOrNull { maxOf(it.startMs, it.endMs) + if (reducedMotion) 0L else SHOWTIME_SETTLE_MS }
                ?: Long.MIN_VALUE
        }
        val litColor = lerp(accent, Color.White, 0.55f)
        val height = with(density) { layout.size.height.toDp() }
        val firstStart = remember(cues) { cues.minOfOrNull { it.startMs } ?: Long.MIN_VALUE }
        val paintClock = remember(clock, firstStart, lastEnd) {
            derivedStateOf {
                val now = clock()
                when {
                    now < firstStart -> firstStart - 1L
                    now >= lastEnd -> lastEnd
                    // Cap repeated paint invalidations, never advance a timestamp.
                    else -> now - now.mod(24L)
                }
            }
        }
        Canvas(Modifier.fillMaxWidth().height(height).semantics { text = annotated }.drawWithCache {
            val finished = Path()
            val lifting = Path()
            // Rasterize the shaped paragraph once. Active cues draw just their own ink
            // rectangle, rather than redrawing the full paragraph for every moving letter.
            val rasterSize = layout.size
            val ink = if (!reducedMotion && cues.isNotEmpty() &&
                rasterSize.width > 0 && rasterSize.height > 0 &&
                rasterSize.width.toLong() * rasterSize.height <= INK_PIXEL_BUDGET
            ) {
                ImageBitmap(rasterSize.width, rasterSize.height).also { target ->
                    CanvasDrawScope().draw(density, direction, ImageCanvas(target),
                        Size(rasterSize.width.toFloat(), rasterSize.height.toFloat())) {
                        drawText(layout, color = Color.White)
                    }
                }
            } else null
            val slices = if (ink == null) emptyList() else cues.map { cue ->
                cue.boxes.mapNotNull { it.inkSlice(rasterSize) }
            }
            val wordMask = Path()
            val waitingInk = Color.White.copy(alpha = 0.48f)
            val attackSteps = 20
            val glowSteps = 16
            val tints = arrayOfNulls<ColorFilter>((attackSteps + 1) * (glowSteps + 1))
            val activeIndices = IntArray(cues.size)
            val pose = WordPose()
            val emPx = with(layout.layoutInput.density) { layout.layoutInput.style.fontSize.toPx() }
            onDrawBehind {
                if (words.isEmpty()) {
                    drawText(layout, color = Color.White)
                    return@onDrawBehind
                }
                val at = paintClock.value
                if (at >= lastEnd) {
                    drawText(layout, color = Color.White)
                    return@onDrawBehind
                }
                finished.reset()
                lifting.reset()
                var activeCount = 0
                for (i in cues.indices) {
                    val cue = cues[i]
                    if (at < cue.startMs + cue.staggerMs) continue
                    if (reducedMotion || at >= maxOf(cue.startMs, cue.endMs) + SHOWTIME_SETTLE_MS) {
                        for (box in cue.boxes) finished.addRect(box)
                    } else if (cue.boxes.isNotEmpty()) {
                        activeIndices[activeCount++] = i
                        for (box in cue.boxes) lifting.addRect(box)
                    }
                }
                if (lifting.isEmpty) drawText(layout, color = waitingInk)
                else clipPath(lifting, ClipOp.Difference) { drawText(layout, color = waitingInk) }
                if (!finished.isEmpty) clipPath(finished) { drawText(layout, color = Color.White) }
                for (slot in 0 until activeCount) {
                    val cue = cues[activeIndices[slot]]
                    val elapsed = at - cue.startMs - cue.staggerMs
                    val duration = (cue.endMs - cue.startMs - cue.staggerMs).coerceAtLeast(0L)
                    showtimeWordPose(cue.motion, elapsed, duration, pose)
                    val attack = showtimeWordFade(elapsed, duration)
                    val bloom = if (cue.motion == Motion.Held) showtimeHeldBloom(elapsed, duration) else 0f
                    val glow = (pose.glow * 0.60f + bloom * 0.30f).coerceIn(0f, 1f)
                    val lift = (pose.dyEm - 0.048f * pose.glow - 0.055f * bloom) * emPx
                    val spread = (cue.spreadPx ?: 0f) * ((pose.scaleX - 1f) * 0.58f + bloom * 0.046f)
                    val scaleX = if (cue.spreadPx == null) pose.scaleX else 1f
                    val scaleY = pose.scaleY + bloom * 0.042f
                    if (ink != null && slices[activeIndices[slot]].size == cue.boxes.size) {
                        val ai = (attack * attackSteps).roundToInt()
                        val gi = (glow * glowSteps).roundToInt()
                        val tintIndex = ai * (glowSteps + 1) + gi
                        val tint = tints[tintIndex] ?: ColorFilter.tint(
                            lerp(waitingInk, lerp(Color.White, litColor, gi.toFloat() / glowSteps),
                                ai.toFloat() / attackSteps)
                        ).also { tints[tintIndex] = it }
                        for (slice in slices[activeIndices[slot]]) {
                            val box = slice.bounds
                            withTransform({
                                translate(left = spread, top = lift)
                                scale(scaleX, scaleY, Offset(box.center.x, box.bottom))
                            }) {
                                clipRect(box.left, box.top, box.right, box.bottom) {
                                    drawImage(ink, srcOffset = slice.offset, srcSize = slice.size,
                                        dstOffset = slice.offset, dstSize = slice.size, colorFilter = tint)
                                }
                            }
                        }
                    } else {
                        val color = lerp(waitingInk, lerp(Color.White, litColor, glow), attack)
                        for (box in cue.boxes) {
                            wordMask.reset()
                            wordMask.addRect(box)
                            withTransform({
                                translate(left = spread, top = lift)
                                scale(scaleX, scaleY, Offset(box.center.x, box.bottom))
                            }) { clipPath(wordMask) { drawText(layout, color = color) } }
                        }
                    }
                }
            }
        }) {}
    }
}
