package com.ndev.calmit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/** Shows a whole song and lets you drag the start, the end, or the part between them. */
class WaveformView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {

    private enum class Grab { NONE, START, END, MIDDLE }

    var peaks = FloatArray(BUCKETS)
        private set
    var durationMs = 0L
        private set
    var startMs = 0L
        private set
    var endMs = 0L
        private set
    var playheadMs = -1L
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var onRangeChanged: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val pad = 14 * density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private var grab = Grab.NONE
    private var lastX = 0f

    fun reset(durationMs: Long) {
        this.durationMs = durationMs
        peaks = FloatArray(BUCKETS)
        playheadMs = -1
        startMs = 0
        endMs = minOf(DEFAULT_CLIP_MS, durationMs)
        changed()
    }

    fun moveStart(ms: Long) {
        startMs = ms.coerceIn(0, maxOf(0, durationMs - MIN_CLIP_MS))
        endMs = endMs.coerceIn(startMs + MIN_CLIP_MS, startMs + MAX_CLIP_MS).coerceAtMost(durationMs)
        changed()
    }

    fun moveEnd(ms: Long) {
        endMs = ms.coerceIn(minOf(MIN_CLIP_MS, durationMs), durationMs)
        startMs = startMs.coerceIn(endMs - MAX_CLIP_MS, endMs - MIN_CLIP_MS).coerceAtLeast(0)
        changed()
    }

    private fun changed() {
        invalidate()
        onRangeChanged?.invoke()
    }

    private fun xOf(ms: Long) = pad + (width - 2 * pad) * ms / maxOf(1, durationMs)
    private fun msOf(dx: Float) = (dx / (width - 2 * pad) * durationMs).toLong()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // Handles near the screen edge must not trigger the back gesture.
        systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
    }

    override fun onDraw(canvas: Canvas) {
        if (durationMs == 0L) return
        val mid = height / 2f
        val maxHalf = height / 2f - 14 * density
        val count = ((width - 2 * pad) / (4 * density)).toInt().coerceAtLeast(1)
        val x0 = xOf(startMs)
        val x1 = xOf(endMs)
        line.strokeWidth = 2.4f * density
        for (i in 0 until count) {
            val x = pad + (width - 2 * pad) * (i + 0.5f) / count
            var peak = 0f
            for (b in i * BUCKETS / count..((i + 1) * BUCKETS / count).coerceAtMost(BUCKETS - 1)) {
                peak = maxOf(peak, peaks[b])
            }
            val half = density + maxHalf * peak
            line.color = if (x in x0..x1) 0xFFFFFFFF.toInt() else 0x4DFFFFFF
            canvas.drawLine(x, mid - half, x, mid + half, line)
        }
        line.color = 0x26FFFFFF
        canvas.drawRoundRect(x0, 0f, x1, height.toFloat(), 8 * density, 8 * density, line)
        line.color = 0xFFFFFFFF.toInt()
        for (x in floatArrayOf(x0, x1)) {
            line.strokeWidth = 2 * density
            canvas.drawLine(x, 0f, x, height.toFloat(), line)
            canvas.drawCircle(x, mid, 9 * density, line)
        }
        if (playheadMs in startMs..endMs) {
            line.color = 0xFFFFC94D.toInt()
            canvas.drawLine(xOf(playheadMs), 0f, xOf(playheadMs), height.toFloat(), line)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (durationMs == 0L) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                lastX = e.x
                val toStart = abs(e.x - xOf(startMs))
                val toEnd = abs(e.x - xOf(endMs))
                val reach = 28 * density
                grab = when {
                    minOf(toStart, toEnd) < reach ->
                        // When the handles touch, the side you press decides.
                        if (toStart < toEnd || (toStart == toEnd && e.x < xOf(startMs))) Grab.START else Grab.END
                    else -> Grab.MIDDLE
                }
                if (grab == Grab.MIDDLE && e.x !in xOf(startMs)..xOf(endMs)) {
                    val length = endMs - startMs
                    slideTo(msOf(e.x - pad) - length / 2)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val delta = msOf(e.x - lastX)
                if (delta != 0L) {
                    lastX = e.x
                    when (grab) {
                        Grab.START -> moveStart(startMs + delta)
                        Grab.END -> moveEnd(endMs + delta)
                        Grab.MIDDLE -> slideTo(startMs + delta)
                        Grab.NONE -> Unit
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> grab = Grab.NONE
        }
        return true
    }

    private fun slideTo(start: Long) {
        val length = endMs - startMs
        startMs = start.coerceIn(0, durationMs - length)
        endMs = startMs + length
        changed()
    }

    companion object {
        const val BUCKETS = 600
        const val MIN_CLIP_MS = 1_000L
        const val MAX_CLIP_MS = 60_000L
        const val DEFAULT_CLIP_MS = 30_000L
    }
}
