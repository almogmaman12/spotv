package com.almog.spotv.radio

import kotlin.math.abs

/**
 * A calibrated acoustic observation, not a metadata timestamp. Both clocks label the same
 * PCM window start. playbackStartMs must be in the player's presentation timeline, not wall time,
 * request completion time, or the amount of audio downloaded. Rotate playbackEpoch on tune,
 * reconnect, seek, pause/resume discontinuity, or when decoded audio is flushed.
 */
internal data class RadioAcousticCue(
    val recordingId: String,
    val song: RadioTrackIdentity,
    val playbackEpoch: Long,
    val playbackStartMs: Long,
    val referenceStartMs: Long,
    val sampleLengthMs: Long,
    val agreement: Float,
    val runnerUpGap: Float,
)

internal class VerifiedRadioClock private constructor(
    val recordingId: String,
    val song: RadioTrackIdentity,
    val playbackEpoch: Long,
    private val last: RadioAcousticCue,
) {
    /** A stalled player returns the same position. A seek must rotate the playback epoch. */
    fun positionAt(epoch: Long, playbackPositionMs: Long): Long? {
        if (epoch != playbackEpoch || playbackPositionMs < last.playbackStartMs) return null
        val played = playbackPositionMs - last.playbackStartMs
        if (played > last.sampleLengthMs + MAX_UNCONFIRMED_MS) return null
        return last.referenceStartMs + played
    }

    companion object {
        private const val MAX_UNCONFIRMED_MS = 12_000L
        private const val MAX_OFFSET_DRIFT_MS = 360L
        private const val MAX_MEDIA_POSITION_MS = 7L * 24 * 3600 * 1000
        private fun RadioAcousticCue.isValid(): Boolean =
            recordingId.isNotBlank() && song.artist.isNotBlank() && song.title.isNotBlank() &&
                playbackStartMs in 0..MAX_MEDIA_POSITION_MS &&
                referenceStartMs in 0..MAX_MEDIA_POSITION_MS && sampleLengthMs in 6_000..22_000 &&
                agreement in .78f..1f && runnerUpGap in .036f..1f

        fun confirm(a: RadioAcousticCue, b: RadioAcousticCue): VerifiedRadioClock? {
            if (!a.isValid() || !b.isValid()) return null
            if (a.playbackEpoch != b.playbackEpoch || a.recordingId != b.recordingId || a.song != b.song) return null
            val time = b.playbackStartMs - a.playbackStartMs
            if (time < a.sampleLengthMs || time > 34_000) return null
            val songTime = b.referenceStartMs - a.referenceStartMs
            if (abs(time - songTime) > MAX_OFFSET_DRIFT_MS) return null
            return VerifiedRadioClock(b.recordingId, b.song, b.playbackEpoch, b)
        }
    }
}
