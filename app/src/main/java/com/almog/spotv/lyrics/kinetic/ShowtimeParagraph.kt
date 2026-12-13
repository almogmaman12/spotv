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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ClipOp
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val SHOWTIME_SETTLE_MS = 420L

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
        val geometry = remember(layout, paragraph) {
            paragraph.ranges.map { inkRuns(layout, paragraph.text, it) }
        }
        // Long held words open outward, but do not pull complex shaping apart.
        val heldLetters = remember(layout, paragraph, words) {
            paragraph.ranges.mapIndexed { i, range ->
                if (words[i].motion == Motion.Held && range.count() in 3..14 &&
                    range.all { paragraph.text[it] in 'a'..'z' || paragraph.text[it] in 'A'..'Z' } &&
                    layout.getLineForOffset(range.first) == layout.getLineForOffset(range.last)
                ) range.map { layout.getBoundingBox(it) }.filter { it.width > 0f }.distinct()
                else emptyList()
            }
        }
        val lastEnd = remember(words, reducedMotion) {
            words.maxOfOrNull { maxOf(it.startMs, it.endMs) + if (reducedMotion) 0L else SHOWTIME_SETTLE_MS }
                ?: Long.MIN_VALUE
        }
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
            val lifting = Path()
            val wordMask = Path()
            val activeIndices = IntArray(words.size)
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
                for (i in words.indices) {
                    val word = words[i]
                    if (at < word.startMs) continue
                    val runs = geometry[i]
                    if (reducedMotion || at >= maxOf(word.startMs, word.endMs) + SHOWTIME_SETTLE_MS) {
                        for (run in runs) finished.addRect(run.box)
                    } else {
                        if (runs.isNotEmpty()) {
                            activeIndices[activeCount++] = i
                            for (run in runs) lifting.addRect(run.box)
                        }
                    }
                }
                val waitingInk = Color.White.copy(alpha = 0.48f)
                if (lifting.isEmpty) drawText(layout, color = waitingInk)
                else clipPath(lifting, ClipOp.Difference) { drawText(layout, color = waitingInk) }
                if (!finished.isEmpty) clipPath(finished) { drawText(layout, color = Color.White) }
                for (slot in 0 until activeCount) {
                    val i = activeIndices[slot]
                    val word = words[i]
                    val elapsed = at - word.startMs
                    val duration = (word.endMs - word.startMs).coerceAtLeast(0L)
                    showtimeWordPose(word.motion, elapsed, duration, pose)
                    val attack = showtimeWordFade(elapsed, duration)
                    val color = lerp(waitingInk, lerp(Color.White, litColor, pose.glow * 0.77f), attack)
                    val lift = (pose.dyEm - 0.035f * pose.glow) * emPx
                    val letters = heldLetters[i]
                    if (letters.size >= 3) {
                        val middleX = (letters.first().left + letters.last().right) * 0.5f
                        for ((j, b) in letters.withIndex()) {
                            val spread = (b.center.x - middleX) * (pose.scaleX - 1f)
                            val middle = 1f - kotlin.math.abs(2f * j / (letters.size - 1f) - 1f)
                            wordMask.reset()
                            wordMask.addRect(b)
                            withTransform({
                                translate(left = spread, top = lift - middle * pose.glow * emPx * 0.038f)
                                scale(1f, pose.scaleY, Offset(b.center.x, b.bottom))
                            }) { clipPath(wordMask) { drawText(layout, color = color) } }
                        }
                    } else {
                        for (run in geometry[i]) {
                            val b = run.box
                            wordMask.reset()
                            wordMask.addRect(b)
                            withTransform({
                                translate(top = lift)
                                scale(pose.scaleX, pose.scaleY, Offset(b.center.x, b.bottom))
                            }) { clipPath(wordMask) { drawText(layout, color = color) } }
                        }
                    }
                }
            }
        }) {}
    }
}
