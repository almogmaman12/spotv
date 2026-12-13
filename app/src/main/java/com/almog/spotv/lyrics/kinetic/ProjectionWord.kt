package com.almog.spotv.lyrics.kinetic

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
