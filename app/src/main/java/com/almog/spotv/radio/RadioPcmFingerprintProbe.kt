package com.almog.spotv.radio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

internal object RadioNativeFingerprint {
    val available = runCatching { System.loadLibrary("spotv_radio_fingerprint") }.isSuccess
    external fun fingerprint(pcm: ShortArray, rate: Int, channels: Int): IntArray?
}

/** Development-only tap. One in-memory window, no recording, microphone or network. */
internal class RadioPcmFingerprintProbe {
    data class Window(val firstUs: Long, val endUs: Long, val frames: Int)
    @Volatile private var epoch = 0L
    @Volatile private var completed: Window? = null
    private val working = AtomicBoolean()
    private var buffer: ShortArray? = null
    private var write = 0
    private var firstUs = -1L
    private var lastInputUs = -1L
    private var produced = false

    fun clear() {
        epoch++
        buffer?.fill(0, 0, write)
        write = 0
        firstUs = -1L
        lastInputUs = -1L
        completed = null
        produced = false
    }

    fun offer(source: ByteBuffer, ptsUs: Long, rate: Int, channels: Int) {
        if (produced || working.get() || ptsUs < 0 || lastInputUs == ptsUs ||
            rate !in 8_000..48_000 || channels !in 1..2 || !RadioNativeFingerprint.available) return
        val usable = source.remaining() / (channels * 2) * channels
        if (usable <= 0) return
        val samples = rate * channels * 11
        val target = buffer?.takeIf { it.size == samples } ?: ShortArray(samples).also { buffer = it }
        if (write != 0) {
            val expected = firstUs + (write / channels) * 1_000_000L / rate
            if (abs(ptsUs - expected) > 60_000L) clear()
        }
        if (write == 0) firstUs = ptsUs
        lastInputUs = ptsUs
        val count = minOf(usable, target.size - write)
        source.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(target, write, count)
        write += count
        if (write != target.size || !working.compareAndSet(false, true)) return
        produced = true
        buffer = null
        val start = firstUs
        val generation = epoch
        val end = start + 11_000_000L
        Thread({
            try {
                val signature = runCatching { RadioNativeFingerprint.fingerprint(target, rate, channels) }.getOrNull()
                if (epoch == generation && signature != null && signature.size >= 52) {
                    completed = Window(start, end, signature.size)
                }
                signature?.fill(0)
            } finally {
                target.fill(0)
                working.set(false)
            }
        }, "SpotvRadioFingerprint").start()
    }

    /** Don't report a decoded window until the actual TV audio has played all of it. */
    fun takePresented(audioPositionUs: Long): Window? {
        val result = completed ?: return null
        if (audioPositionUs < result.endUs) return null
        completed = null
        return result
    }
}
