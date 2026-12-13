package com.almog.spotv.radio

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/**
 * Debug probe for the real decoded and presented audio clocks. It retains no PCM, logs no
 * metadata or user content, and never routes playback through a microphone or a second decoder.
 * Release uses the unmodified renderer until a supported reference catalog is integrated.
 */
@OptIn(UnstableApi::class)
internal class RadioClockProbeRenderers(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink? =
        super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)
            ?.let { ClockProbeSink(it) }

    private class ClockProbeSink(sink: AudioSink) : ForwardingAudioSink(sink) {
        private var sampleRate = 0
        private var channels = 0
        private var pcm = false
        private var pcm16 = false
        private val fingerprintProbe = RadioPcmFingerprintProbe()
        private var acceptedStartUs = C.TIME_UNSET
        private var latestUs = C.TIME_UNSET
        private var reported = false

        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            super.configure(inputFormat, specifiedBufferSize, outputChannels)
            sampleRate = inputFormat.sampleRate
            channels = inputFormat.channelCount
            pcm = inputFormat.sampleMimeType == "audio/raw"
            pcm16 = pcm && inputFormat.pcmEncoding == C.ENCODING_PCM_16BIT
            clearClock()
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            val hadData = buffer.hasRemaining()
            if (pcm16 && hadData && presentationTimeUs != C.TIME_UNSET) {
                fingerprintProbe.offer(buffer, presentationTimeUs, sampleRate, channels)
            }
            val consumed = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            if (pcm && consumed && hadData && presentationTimeUs != C.TIME_UNSET && presentationTimeUs >= 0L) {
                if (acceptedStartUs == C.TIME_UNSET) acceptedStartUs = presentationTimeUs
                latestUs = presentationTimeUs
            }
            return consumed
        }

        override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
            val outputUs = super.getCurrentPositionUs(sourceEnded)
            if (pcm && !reported && outputUs >= 0L && acceptedStartUs >= 0L && latestUs >= acceptedStartUs &&
                outputUs - acceptedStartUs >= 1_500_000L && outputUs <= latestUs + 250_000L) {
                reported = true
                Log.i(TAG, "live decoded PCM rate=$sampleRate channels=$channels; queued and presented clocks observed")
            }
            if (outputUs >= 0L) fingerprintProbe.takePresented(outputUs)?.let { window ->
                Log.i(TAG, "local Chromaprint ready: ${window.frames} frames from 11s presented audio")
            }
            return outputUs
        }

        override fun handleDiscontinuity() { clearClock(); super.handleDiscontinuity() }
        override fun flush() { clearClock(); super.flush() }
        override fun reset() { clearClock(); super.reset() }

        private fun clearClock() {
            acceptedStartUs = C.TIME_UNSET
            latestUs = C.TIME_UNSET
            reported = false
            fingerprintProbe.clear()
        }
    }

    private companion object { const val TAG = "SpotvRadioClock" }
}
