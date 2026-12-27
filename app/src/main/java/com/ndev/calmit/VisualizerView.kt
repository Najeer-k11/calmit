package com.ndev.calmit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Full-screen background that moves with the music, and drifts slowly when nothing plays. */
class VisualizerView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    enum class Style { RING, BARS, WAVE }

    var style = Style.RING
    var playing = false
    /** 0 shows only the soft background, 1 shows the full visualiser. */
    var detail = 0f
    var onFrame: (() -> Unit)? = null

    private val target = FloatArray(Spectrum.BANDS)
    private val level = FloatArray(Spectrum.BANDS)
    private var bass = 0f
    private var time = 0.0
    private var lastFrame = 0L
    private var shownDetail = 0f

    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val blob = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val matrix = Matrix()
    /** Android 13 and newer. Older phones get two soft glows instead. */
    private val scenes = if (Build.VERSION.SDK_INT >= 33) Scenes() else null
    private val sceneBands = FloatArray(SCENE_BANDS)
    private var sceneStale = true
    private var shownStyle = Style.RING
    private var styleFade = 1f
    private var figure = 0f
    private val palette = IntArray(Spectrum.BANDS)
    private var glowA = glow(Color.BLACK)
    private var glowB = glow(Color.BLACK)
    private var from = Song.colors(0)
    private var to = from
    private var mix = 1f
    private var shownColors = from

    init { rebuild(from) }

    fun setColors(colors: IntArray) {
        if (colors.contentEquals(to)) return
        from = current()
        to = colors
        mix = 0f
    }

    private fun current() = IntArray(2) { ColorUtils.blendARGB(from[it], to[it], mix) }

    private fun glow(color: Int) = RadialGradient(
        0f, 0f, 1f, color,
        ColorUtils.setAlphaComponent(color, 0), Shader.TileMode.CLAMP
    )

    private fun rebuild(colors: IntArray) {
        shownColors = colors
        glowA = glow(colors[0])
        glowB = glow(colors[1])
        for (i in palette.indices) {
            val pastel = ColorUtils.blendARGB(colors[0], colors[1], i / (palette.size - 1f))
            palette[i] = ColorUtils.blendARGB(pastel, Color.WHITE, 0.25f)
        }
    }

    private fun advance() {
        val now = System.nanoTime()
        val dt = if (lastFrame == 0L) 0.016f else min((now - lastFrame) / 1e9f, 0.1f)
        lastFrame = now
        time += dt * (0.35 + bass * 0.9)
        Spectrum.read(dt * 1000.0, playing, target)
        for (i in level.indices) {
            val speed = if (target[i] > level[i]) 26f else 7f // jump up fast, fall slowly
            level[i] += (target[i] - level[i]) * min(1f, speed * dt)
        }
        bass += ((level[1] + level[3] + level[5]) / 3 - bass) * min(1f, 14 * dt)
        shownDetail += (detail - shownDetail) * min(1f, 6 * dt)
        // Dim, change the scene, then brighten again.
        if (shownStyle != style) {
            styleFade -= dt * 6f
            if (styleFade <= 0f) {
                styleFade = 0f
                shownStyle = style
            }
        } else styleFade = min(1f, styleFade + dt * 3f)
        sceneStale = true
        if (mix < 1f) {
            mix = min(1f, mix + dt * 1.6f)
            rebuild(current())
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        sceneStale = true
    }

    override fun onDraw(canvas: Canvas) {
        // GlassPanel may draw this view again within one frame, so time moves in postOnAnimation.
        val w = width.toFloat()
        val h = height.toFloat()
        val size = min(w, h)
        val scene = Build.VERSION.SDK_INT >= 33 && scenes != null && canvas.isHardwareAccelerated && height > 1
        if (scene && shownDetail < 0.01f) canvas.drawColor(BACKGROUND)
        else if (scene) {
            if (sceneStale) {
                sceneStale = false
                val strength = LIGHT * shownDetail * styleFade
                for (i in sceneBands.indices) {
                    val n = level.size / sceneBands.size
                    sceneBands[i] = (0 until n).maxOf { level[i * n + it] }
                }
                scenes.record(
                    shownStyle.ordinal, width, height, time.toFloat(), bass, strength, sceneBands, shownColors
                )
            }
            scenes.draw(canvas, width, height)
        } else {
            drawGlows(canvas, w, h, size)
        }
        // The ring, bars and waves belong to the full page only.
        figure = ((shownDetail - QUIET) / (1 - QUIET)).coerceIn(0f, 1f) * styleFade
        if (figure > 0.01f) when (shownStyle) {
            Style.RING -> drawRing(canvas, w / 2, h * 0.36f, size)
            Style.BARS -> drawBars(canvas, w, h * 0.38f, h * 0.22f)
            Style.WAVE -> if (!scene) drawWaves(canvas, w, h) // the northern lights are the waves
        }
    }

    private fun drawGlows(canvas: Canvas, w: Float, h: Float, size: Float) {
        canvas.drawColor(BACKGROUND)
        drawGlow(canvas, glowA, w * (0.25f + 0.2f * sin(time).toFloat()),
            h * (0.25f + 0.1f * cos(time * 0.8).toFloat()), size * (0.75f + bass * 0.35f))
        drawGlow(canvas, glowB, w * (0.8f + 0.2f * cos(time * 0.7).toFloat()),
            h * (0.72f + 0.12f * sin(time * 0.9).toFloat()), size * (0.8f + bass * 0.3f))
    }

    private fun drawGlow(canvas: Canvas, shader: RadialGradient, x: Float, y: Float, r: Float) {
        matrix.setScale(r, r)
        matrix.postTranslate(x, y)
        shader.setLocalMatrix(matrix)
        blob.shader = shader
        blob.alpha = (GLOW * shownDetail).toInt()
        canvas.drawCircle(x, y, r, blob)
    }

    private fun drawRing(canvas: Canvas, cx: Float, cy: Float, size: Float) {
        val inner = size * (0.2f + bass * 0.035f)
        val count = level.size * 2
        bar.strokeWidth = (2 * PI * inner / count * 0.5).toFloat()
        for (i in 0 until count) {
            val band = if (i < level.size) i else count - 1 - i // mirrored, so the ring closes
            val angle = 2 * PI * i / count + PI / 2 + time * 0.12
            val c = cos(angle).toFloat()
            val s = sin(angle).toFloat()
            val end = inner + size * (0.008f + 0.2f * level[band])
            bar.color = palette[band]
            bar.alpha = (255 * figure).toInt()
            canvas.drawLine(cx + c * inner, cy + s * inner, cx + c * end, cy + s * end, bar)
        }
    }

    private fun drawBars(canvas: Canvas, w: Float, cy: Float, maxHeight: Float) {
        val margin = w * 0.07f
        val step = (w - 2 * margin) / (level.size - 1)
        bar.strokeWidth = step * 0.55f
        for (i in level.indices) {
            val half = 2f + maxHeight * level[i]
            bar.color = palette[i]
            bar.alpha = (255 * figure).toInt()
            canvas.drawLine(margin + i * step, cy - half, margin + i * step, cy + half, bar)
        }
    }

    private fun drawWaves(canvas: Canvas, w: Float, h: Float) {
        for (layer in 0 until 3) {
            val points = 12
            path.rewind()
            path.moveTo(0f, h)
            var px = 0f
            var py = 0f
            for (i in 0..points) {
                val band = (i * 3 + layer * 4).coerceAtMost(level.size - 1)
                val drift = sin(time * (1.4 + layer * 0.4) + i * 0.75 + layer * 1.9).toFloat()
                val x = w * i / points
                val y = h * (0.42f + layer * 0.07f) + drift * h * 0.018f - level[band] * h * 0.26f
                if (i == 0) path.lineTo(x, y)
                else path.cubicTo((px + x) / 2, py, (px + x) / 2, y, x, y)
                px = x
                py = y
            }
            path.lineTo(w, h)
            path.close()
            // Bright at the crest and gone lower down, so it never becomes a solid block.
            val color = palette[layer * (palette.size - 1) / 2]
            wave.shader = LinearGradient(
                0f, h * 0.2f, 0f, h * 0.68f, ColorUtils.setAlphaComponent(color, 130),
                ColorUtils.setAlphaComponent(color, 0), Shader.TileMode.CLAMP
            )
            wave.alpha = (255 * figure).toInt()
            canvas.drawPath(path, wave)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            advance()
            invalidate()
            onFrame?.invoke()
            // The visual page always moves. Elsewhere, rest once nothing is happening.
            val busy = playing || detail > 0f || shownDetail > 0.01f || mix < 1f || level.any { it > 0.01f }
            if (busy || System.nanoTime() < awakeUntil) postOnAnimation(this) else resting = true
        }
    }
    private var running = false
    private var resting = false
    private var awakeUntil = 0L

    /** Call when something on screen changes, so the background and the glass keep up. */
    fun wake() {
        awakeUntil = System.nanoTime() + AWAKE_NS
        if (running && resting) {
            resting = false
            lastFrame = 0L
            postOnAnimation(ticker)
        }
    }

    fun start() {
        if (running) return
        running = true
        resting = false
        lastFrame = 0L
        awakeUntil = System.nanoTime() + AWAKE_NS
        postOnAnimation(ticker)
    }

    fun stop() {
        running = false
        removeCallbacks(ticker)
    }

    companion object {
        /** [detail] for a page where the scene is only a hint behind the controls. */
        const val QUIET = 0.3f
        private const val BACKGROUND = 0xFF08080B.toInt()
        private const val LIGHT = 0.85f
        private const val SCENE_BANDS = 12
        private const val GLOW = 72
        private const val AWAKE_NS = 1_500_000_000L
    }
}
