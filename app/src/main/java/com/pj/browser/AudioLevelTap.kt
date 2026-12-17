package com.pj.browser

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** Pass-through audio processor: the player's sound is untouched; it only measures the loudness that drives the music visual. */
@OptIn(UnstableApi::class)
class AudioLevelTap : BaseAudioProcessor() {
    /** 0..1 loudness of what is playing (drives the music visual). */
    @Volatile
    var level = 0f
        private set

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        // Only plain 16-bit PCM is tapped; anything else (e.g. pass-through surround) is left alone.
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val n = inputBuffer.remaining()
        if (n == 0) return
        // loudness meter (every 8th sample is enough)
        val m = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        var sum = 0.0
        var cnt = 0
        var i = m.position()
        val end = m.limit() - 1
        while (i < end) {
            val v = m.getShort(i).toInt()
            sum += (v * v).toDouble()
            cnt++
            i += 16
        }
        if (cnt > 0) {
            val l = (sqrt(sum / cnt) / 32768.0 * 3.2).coerceAtMost(1.0).toFloat()
            level = if (l > level) l else level * 0.88f + l * 0.12f
        }
        val out = replaceOutputBuffer(n)
        out.put(inputBuffer)
        out.flip()
    }
}

/** Same as the default renderers, but with [AudioLevelTap] inserted into the audio chain. */
@OptIn(UnstableApi::class)
class LevelRenderersFactory(context: Context, private val tap: AudioLevelTap) : DefaultRenderersFactory(context) {
    init {
        setEnableDecoderFallback(true) // try other decoders when one cannot play a format
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink? {
        return DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessors(arrayOf<AudioProcessor>(tap))
            .build()
    }
}
