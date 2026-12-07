package com.pj.browser

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Audio extraction without re-encoding (lossless, instant): the audio stream of a video is copied
 * into its own file - MP3 stays MP3, AAC becomes .m4a, Opus / Vorbis become .webm audio.
 */
object AudioTools {
    class Result(val file: File, val ext: String, val mime: String)

    private fun mimeOf(f: MediaFormat) = f.getString(MediaFormat.KEY_MIME) ?: ""

    /** (hasAudio, hasVideo) for a local file. Unknown formats count as "has video" so nothing is converted by mistake. */
    fun trackInfo(file: File): Pair<Boolean, Boolean> {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(file.absolutePath)
            var a = false
            var v = false
            for (i in 0 until ex.trackCount) {
                val m = mimeOf(ex.getTrackFormat(i))
                if (m.startsWith("audio/")) a = true
                if (m.startsWith("video/")) v = true
            }
            a to v
        } catch (_: Exception) {
            false to true
        } finally {
            try { ex.release() } catch (_: Exception) {}
        }
    }

    fun isAudioOnly(file: File): Boolean {
        val (a, v) = trackInfo(file)
        return a && !v
    }

    fun fromFile(file: File, outDir: File, onProgress: (Long, Long) -> Unit): Result =
        extract({ it.setDataSource(file.absolutePath) }, outDir, onProgress)

    fun fromUri(ctx: Context, uri: Uri, outDir: File, onProgress: (Long, Long) -> Unit): Result =
        extract({ it.setDataSource(ctx, uri, null) }, outDir, onProgress)

    private fun extract(setSource: (MediaExtractor) -> Unit, outDir: File, onProgress: (Long, Long) -> Unit): Result {
        val ex = MediaExtractor()
        try {
            setSource(ex)
            var idx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (mimeOf(f).startsWith("audio/")) { idx = i; fmt = f; break }
            }
            if (idx < 0 || fmt == null) throw IOException("This file has no audio track")
            ex.selectTrack(idx)

            val mime = mimeOf(fmt)
            val durMs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L
            val cap = if (fmt.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maxOf(fmt.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE), 256 * 1024) else 1024 * 1024
            val buf = ByteBuffer.allocate(cap)
            outDir.mkdirs()
            var lastReport = 0L

            if (mime == "audio/mpeg") {
                // MP3 frames are self-contained: write them straight to a .mp3 file
                val out = File(outDir, "audio_${System.nanoTime()}.mp3")
                FileOutputStream(out).use { os ->
                    while (true) {
                        buf.clear()
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) break
                        val bytes = ByteArray(n)
                        buf.position(0)
                        buf.limit(n)
                        buf.get(bytes)
                        os.write(bytes)
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 250) { lastReport = now; onProgress(ex.sampleTime / 1000, durMs) }
                        ex.advance()
                    }
                }
                return Result(out, "mp3", "audio/mpeg")
            }

            val webm = mime == "audio/opus" || mime == "audio/vorbis"
            val out = File(outDir, "audio_${System.nanoTime()}." + if (webm) "webm" else "m4a")
            val mux = MediaMuxer(
                out.absolutePath,
                if (webm) MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )
            try {
                val track = try {
                    mux.addTrack(fmt)
                } catch (e: Exception) {
                    throw IOException("Audio format not supported for extraction ($mime)")
                }
                mux.start()
                val info = MediaCodec.BufferInfo()
                while (true) {
                    buf.clear()
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) break
                    info.set(0, n, ex.sampleTime, ex.sampleFlags)
                    mux.writeSampleData(track, buf, info)
                    val now = System.currentTimeMillis()
                    if (now - lastReport > 250) { lastReport = now; onProgress(ex.sampleTime / 1000, durMs) }
                    ex.advance()
                }
                mux.stop()
            } finally {
                try { mux.release() } catch (_: Exception) {}
            }
            return if (webm) Result(out, "webm", "audio/webm") else Result(out, "m4a", "audio/mp4")
        } finally {
            try { ex.release() } catch (_: Exception) {}
        }
    }
}
