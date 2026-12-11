package com.pj.browser

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * Animated music visual for audio-only playback: pulsing glow, expanding rings, a slowly turning disc with a note
 * and equalizer bars that follow the real loudness of the music ([levelSource]).
 */
class MusicVisualizerView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    /** 0..1 loudness of the sound being played right now. */
    var levelSource: () -> Float = { 0f }
    var playingSource: () -> Boolean = { true }

    private val bars = 28
    private val barLevel = FloatArray(bars)
    private val bg = Paint()
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG)
    private val discEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x66FFFFFF }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val note: Drawable? = ContextCompat.getDrawable(ctx, R.drawable.ic_music)?.mutate()

    private var t = 0f
    private var smooth = 0f
    private var running = false
    private var last = 0L

    fun start() {
        if (running) return
        running = true
        last = System.nanoTime()
        postInvalidateOnAnimation()
    }

    fun stop() {
        running = false
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == VISIBLE) start()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changed: View, visibility: Int) {
        super.onVisibilityChanged(changed, visibility)
        if (visibility == VISIBLE) start() else stop()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        bg.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(0xFF060B1E.toInt(), 0xFF141B49.toInt(), 0xFF2A1250.toInt()), null, Shader.TileMode.CLAMP)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val now = System.nanoTime()
        val dt = ((now - last) / 1e9f).coerceIn(0f, 0.1f)
        last = now
        val playing = playingSource()
        val raw = if (playing) levelSource() else 0f
        // fast attack, slow release
        smooth = if (raw > smooth) smooth + (raw - smooth) * 0.5f else smooth + (raw - smooth) * 0.08f
        // loudness unknown (e.g. surround pass-through): keep a gentle synthetic pulse so it never looks frozen
        val lv = if (playing && raw <= 0.001f && smooth < 0.05f) 0.18f + 0.1f * sin(t * 2.1f) else smooth
        t += dt * (0.6f + lv * 2.2f)

        c.drawRect(0f, 0f, w, h, bg)

        val cx = w / 2f
        val cy = h * 0.42f
        val base = min(w, h) * 0.17f

        // glow
        val gr = base * (2.4f + lv * 1.6f)
        glow.shader = RadialGradient(cx, cy, gr, intArrayOf(0x661E6FE8, 0x00000000), null, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, gr, glow)

        // expanding rings
        for (i in 0 until 3) {
            val p = ((t * 0.35f + i / 3f) % 1f)
            ring.alpha = ((1f - p) * (60 + 140 * lv)).toInt().coerceIn(0, 255)
            ring.color = (ring.color and 0x00FFFFFF) or (ring.alpha shl 24)
            ring.strokeWidth = 2f + 3f * (1f - p)
            ring.color = 0xFF27D3FF.toInt()
            ring.alpha = ((1f - p) * (60 + 140 * lv)).toInt().coerceIn(0, 255)
            c.drawCircle(cx, cy, base * (1.15f + p * 1.9f), ring)
        }

        // disc with a turning note
        val r = base * (1f + 0.07f * lv)
        disc.shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, 0xFF1E6FE8.toInt(), 0xFF8E3DE8.toInt(), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, disc)
        discEdge.strokeWidth = 3f
        c.drawCircle(cx, cy, r, discEdge)
        note?.let {
            val s = (r * 0.95f).toInt()
            it.setBounds((cx - s / 2).toInt(), (cy - s / 2).toInt(), (cx + s / 2).toInt(), (cy + s / 2).toInt())
            it.setTint(0xFFFFFFFF.toInt())
            c.save()
            c.rotate(sin(t * 0.8f) * 12f, cx, cy)
            it.draw(c)
            c.restore()
        }

        // equalizer bars
        val areaTop = h * 0.66f
        val areaH = h * 0.24f
        val gap = w * 0.012f
        val bw = (w * 0.88f - gap * (bars - 1)) / bars
        val x0 = w * 0.06f
        for (i in 0 until bars) {
            val wave = 0.35f + 0.65f * abs(sin(t * (1.3f + (i % 5) * 0.37f) + i * 0.71f))
            val target = (0.04f + lv * wave * 1.15f).coerceIn(0.03f, 1f)
            barLevel[i] += (target - barLevel[i]) * (if (target > barLevel[i]) 0.45f else 0.12f)
            val bh = areaH * barLevel[i]
            val x = x0 + i * (bw + gap)
            barPaint.shader = LinearGradient(0f, areaTop + areaH - bh, 0f, areaTop + areaH, 0xFF27D3FF.toInt(), 0xFF8E3DE8.toInt(), Shader.TileMode.CLAMP)
            c.drawRoundRect(x, areaTop + areaH - bh, x + bw, areaTop + areaH, bw / 2f, bw / 2f, barPaint)
        }

        if (running) postInvalidateOnAnimation()
    }
}
