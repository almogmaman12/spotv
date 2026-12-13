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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun showtimeSweepEnvelope(progress: Float): Float =
    if (!progress.isFinite() || progress <= 0f || progress >= 1f) 0f
    else kotlin.math.sin(Math.PI * progress).toFloat()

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

/** One balanced paragraph. Lens movement is a paint operation, never a layout operation. */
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
        val geometry = remember(layout, paragraph) {
            paragraph.ranges.map { inkRuns(layout, paragraph.text, it) }
        }
        val lastEnd = remember(words) { words.maxOfOrNull { maxOf(it.startMs, it.endMs) } ?: Long.MIN_VALUE }
        val litColor = lerp(accent, Color.White, 0.55f)
        val height = with(density) { layout.size.height.toDp() }
        val firstStart = remember(words) { words.minOfOrNull { it.startMs } ?: Long.MIN_VALUE }
        val paintClock = remember(clock, firstStart, lastEnd) {
            derivedStateOf {
                val now = clock()
                when {
                    now < firstStart -> firstStart - 1L
                    now >= lastEnd -> lastEnd
                    // Cap repeated paint invalidations, never advance a timestamp.
                    else -> now - now.mod(33L)
                }
            }
        }
        Canvas(Modifier.fillMaxWidth().height(height).semantics { text = annotated }.drawWithCache {
            val finished = Path()
            val active = Path()
            val glint = Path()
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
                active.reset()
                glint.reset()
                for (i in words.indices) {
                    val word = words[i]
                    if (at < word.startMs) continue
                    val runs = geometry[i]
                    if (reducedMotion || at >= maxOf(word.startMs, word.endMs)) {
                        for (run in runs) finished.addRect(run.box)
                    } else {
                        var remaining = runs.sumOf { it.box.width.toDouble() }.toFloat() *
                            projectionWordProgress(at, word.startMs, word.endMs)
                        for (run in runs) {
                            val r = run.box
                            val amount = remaining.coerceIn(0f, r.width)
                            if (amount > 0f) {
                                val slice = if (run.rtl) Rect(r.right - amount, r.top, r.right, r.bottom)
                                    else Rect(r.left, r.top, r.left + amount, r.bottom)
                                active.addRect(slice)
                                if (amount < r.width) {
                                    val edge = minOf(amount, r.width * 0.28f, 42.dp.toPx())
                                    glint.addRect(if (run.rtl) Rect(slice.left, r.top, slice.left + edge, r.bottom)
                                        else Rect(slice.right - edge, r.top, slice.right, r.bottom))
                                }
                            }
                            remaining -= amount
                        }
                    }
                }
                drawText(layout, color = Color.White.copy(alpha = 0.41f))
                if (!finished.isEmpty) clipPath(finished) { drawText(layout, color = Color.White) }
                if (!active.isEmpty) clipPath(active) { drawText(layout, color = litColor) }
                if (!glint.isEmpty) clipPath(glint) { drawText(layout, color = lerp(litColor, Color.White, 0.74f)) }
            }
        }) {}
    }
}
