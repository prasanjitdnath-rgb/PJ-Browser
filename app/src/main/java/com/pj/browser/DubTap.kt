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

/**
 * Pass-through audio processor: the player's sound is untouched, but while [sink] is set every PCM buffer is
 * copied to it. The live-dubbing engine uses this to "listen" to what the built-in player is playing.
 */
@OptIn(UnstableApi::class)
class DubTap : BaseAudioProcessor() {
    /** (pcm16 little-endian bytes, sampleRate, channelCount) - called on the audio thread, keep it cheap. */
    @Volatile
    var sink: ((ByteArray, Int, Int) -> Unit)? = null

    private var rate = 0
    private var channels = 0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        // Only plain 16-bit PCM is tapped; anything else (e.g. pass-through surround) is left alone.
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        rate = inputAudioFormat.sampleRate
        channels = inputAudioFormat.channelCount
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val n = inputBuffer.remaining()
        if (n == 0) return
        val s = sink
        if (s != null) {
            val copy = ByteArray(n)
            inputBuffer.duplicate().get(copy)
            s(copy, rate, channels)
        }
        val out = replaceOutputBuffer(n)
        out.put(inputBuffer)
        out.flip()
    }
}

/** Same as the default renderers, but with [DubTap] inserted into the audio chain. */
@OptIn(UnstableApi::class)
class DubRenderersFactory(context: Context, private val tap: DubTap) : DefaultRenderersFactory(context) {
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
