package com.athathin.musicdeck.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Volume levelling, the same as the PC's: quiet songs are brought up and loud ones down towards the same loudness, slowly
 * (no pumping), with a soft limit so a raised song never clips. Each song is measured afresh from its first seconds.
 */
@UnstableApi
class Leveler : BaseAudioProcessor() {
    @Volatile var on = true
    @Volatile private var resetPending = true
    private var rate = 44100
    private var channels = 2
    private var level = -1.0
    private var gain = 1.0
    private var peak = 0.0
    private var framesSinceReset = 0L

    /** The playing song's measured gain (the PC measured it): used as it is, no live levelling. */
    @Volatile private var fixed: Double? = null

    /** A new song: measure it afresh, or use its [measured] gain. */
    fun newSong(measured: Double? = null) { fixed = measured; resetPending = true }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        rate = inputAudioFormat.sampleRate
        channels = inputAudioFormat.channelCount
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytes = inputBuffer.remaining()
        if (bytes == 0) return
        val out = replaceOutputBuffer(bytes)
        val input = inputBuffer.order(ByteOrder.nativeOrder())
        val n = bytes / 2
        val start = input.position()
        if (resetPending) { resetPending = false; level = -1.0; peak = 0.0; framesSinceReset = 0; if (fixed == null) gain = minOf(gain, 1.0) }
        if (!on) {
            gain = 1.0
            out.put(input)
            out.flip()
            return
        }
        val f = fixed
        if (f != null) {
            // a measured song: straight to its gain (quickly, within this buffer), with the soft limit
            val from = gain
            gain = f
            for (i in 0 until n) {
                val g = from + (gain - from) * minOf(1.0, i.toDouble() / minOf(n, rate / 20 * channels))
                var x = input.getShort(start + i * 2) / 32768.0 * g
                if (x > 0.9) x = 0.9 + 0.1 * tanh((x - 0.9) / 0.1) else if (x < -0.9) x = -0.9 + 0.1 * tanh((x + 0.9) / 0.1)
                out.putShort((x * 32767).toInt().coerceIn(-32768, 32767).toShort())
            }
            input.position(start + bytes)
            out.flip()
            return
        }
        var sum = 0.0
        var top = 0.0
        for (i in 0 until n) { val x = input.getShort(start + i * 2) / 32768.0; sum += x * x; if (kotlin.math.abs(x) > top) top = kotlin.math.abs(x) }
        val rms = sqrt(sum / n)
        val seconds = n.toDouble() / channels / rate
        framesSinceReset += n / channels
        val settling = framesSinceReset < rate * 2L
        peak = maxOf(top, peak * exp(-seconds / 14))
        if (rms > 0.003) {
            if (level < 0) level = rms
            else {
                val tau = if (settling) 0.5 else if (rms > level) 4.0 else 12.0
                level += (rms - level) * (1 - exp(-seconds / tau))
            }
        }
        var want = if (level > 0) (TARGET / level).coerceIn(MAX_DOWN, MAX_UP) else 1.0
        if (peak > 0) want = minOf(want, maxOf(1.0, PEAK_ROOM / peak))   // never raise peaks into the limit
        // a song's first seconds can only come down: guessing up from a quiet first moment overshot (crackly)
        if (settling) want = minOf(want, 1.0)
        val from = gain
        gain += (want - gain) * (1 - exp(-seconds / (if (want < gain) 0.3 else 2.0)))
        for (i in 0 until n) {
            val g = from + (gain - from) * i / n
            var x = input.getShort(start + i * 2) / 32768.0 * g
            if (x > 0.9) x = 0.9 + 0.1 * tanh((x - 0.9) / 0.1) else if (x < -0.9) x = -0.9 + 0.1 * tanh((x + 0.9) / 0.1)
            out.putShort((x * 32767).toInt().coerceIn(-32768, 32767).toShort())
        }
        input.position(start + bytes)
        out.flip()
    }

    override fun onFlush() { resetPending = true }

    companion object {
        const val TARGET = 0.17   // about -15.4 dBFS RMS: songs come out near -14 LUFS, like the PC
        const val MAX_UP = 2.8
        const val MAX_DOWN = 0.25
        const val PEAK_ROOM = 0.92
    }
}
