package com.almog.spotv.lyrics.kinetic

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Plain provider text is represented by lines with zero-length, zero timestamps. */
internal fun com.almog.spotv.lyrics.model.LyricTrack.hasShowtimeTiming(): Boolean =
    lines.any { it.isWordSynced || it.endTimeMs > it.startTimeMs }

internal enum class ProjectionWordPhase { WAITING, PERFORMING, SETTLED }

internal fun projectionWordPhase(now: Long, start: Long, end: Long): ProjectionWordPhase =
    when {
        now < start -> ProjectionWordPhase.WAITING
        now - maxOf(start, end) < 420L -> ProjectionWordPhase.PERFORMING
        else -> ProjectionWordPhase.SETTLED
    }

internal fun projectionWordProgress(now: Long, start: Long, end: Long): Float {
    if (now < start) return 0f
    if (end <= start) return 1f
    return ((now - start).toDouble() / (end - start)).coerceIn(0.0, 1.0).toFloat()
}

/** One shaped glyph layout; only the currently sung word paints the traveling highlight. */
@Composable
internal fun ProjectionWord(
    word: KWord, sp: Float, family: FontFamily, clock: () -> Long, accent: Color, modifier: Modifier,
) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val content = remember(word.text) { AnnotatedString(word.text) }
    val rtl = remember(content, direction) {
        val flag = if (direction == LayoutDirection.Rtl) java.text.Bidi.DIRECTION_DEFAULT_RIGHT_TO_LEFT
            else java.text.Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT
        !java.text.Bidi(word.text, flag).baseIsLeftToRight()
    }
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val layout = remember(content, sp, family, density, direction) {
        measurer.measure(content, TextStyle(fontSize = sp.sp, fontFamily = family,
            lineHeight = (sp * 1.02f).sp, fontWeight = FontWeight.ExtraBold),
            softWrap = false, maxLines = 1, layoutDirection = direction)
    }
    val w = with(density) { layout.size.width.toDp() }
    val h = with(density) { layout.size.height.toDp() }
    val phase by remember(word, clock) {
        derivedStateOf { projectionWordPhase(clock(), word.startMs, word.endMs) }
    }
    val sung = lerp(accent, Color.White, 0.43f)
    val edge = lerp(accent, Color.White, 0.84f)
    Canvas(modifier.padding(end = (sp * 0.19f).dp).size(w, h + 5.dp)
        .semantics { text = content }) {
        val width = layout.size.width.toFloat()
        val restY = 4.dp.toPx()
        when (phase) {
            ProjectionWordPhase.WAITING ->
                translate(top = restY) { drawText(layout, color = Color.White.copy(alpha = 0.35f)) }
            ProjectionWordPhase.SETTLED ->
                translate(top = restY) { drawText(layout, color = Color.White) }
            ProjectionWordPhase.PERFORMING -> {
                val now = clock()
                val progress = projectionWordProgress(now, word.startMs, word.endMs)
                val settle = ((now - maxOf(word.endMs, word.startMs)) / 420f).coerceIn(0f, 1f)
                val lift = kotlin.math.sin(progress * Math.PI).toFloat() * restY
                translate(top = restY - lift) {
                    drawText(layout, color = Color.White.copy(alpha = 0.35f))
                    if (progress > 0f) {
                        val leading = width * progress
                        val left = if (rtl) width - leading else 0f
                        val right = if (rtl) width else leading
                        clipRect(left = left, right = right, bottom = size.height) {
                            drawText(layout, color = lerp(sung, Color.White, settle))
                        }
                        if (progress < 1f) {
                            val band = minOf(leading, width * 0.18f, 32.dp.toPx())
                            clipRect(left = if (rtl) left else right - band,
                                right = if (rtl) left + band else right, bottom = size.height) {
                                drawText(layout, color = edge)
                            }
                        }
                    }
                }
            }
        }
    }
}
