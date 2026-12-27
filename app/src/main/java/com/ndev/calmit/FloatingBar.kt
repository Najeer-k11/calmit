package com.ndev.calmit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.core.view.children
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sqrt

/**
 * A floating bottom bar that behaves like the one in vivo's own apps. Touching it turns the grey
 * pill into a glass lens. Holding or sliding makes the lens follow the finger, stretch with speed
 * and enlarge the icons under it. Letting go picks the nearest tab.
 *
 * Expects two children: the [GlassPanel] behind, then the row of tabs. The padding around them is
 * room for the lens, which is taller than the bar.
 */
class FloatingBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    FrameLayout(context, attrs) {

    /** Called while the lens moves, so the background can keep drawing. */
    var onMoving: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val panel get() = getChildAt(0) as GlassPanel
    private val tabs get() = getChildAt(1) as ViewGroup
    private val pill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lens = if (Build.VERSION.SDK_INT >= 33) Lens() else null
    private val place = IntArray(2)
    private val origin = IntArray(2)

    private var selected = 0
    private var center = Spring(0f)
    private var grow = Spring(0f)
    private var drift = Spring(0f)
    private var glass = 0f // 0 is the flat pill, 1 is the lens
    private var speed = 0f
    private var pressed = false
    private var sliding = false
    private var hideAt = 0L
    private var downX = 0f
    private var lastX = 0f
    private var driftX = 0f
    private var lastFrame = 0L
    private var running = false

    init {
        clipToPadding = false
        clipChildren = false
    }

    fun select(index: Int, animate: Boolean) {
        selected = index
        if (!pressed) showSelected(true)
        if (width == 0) return
        center.target = centerOf(index)
        if (animate) run() else {
            center.jump()
            invalidate()
        }
    }

    private fun showSelected(show: Boolean) =
        tabs.children.forEachIndexed { i, tab -> tab.isSelected = show && i == selected }

    private fun centerOf(index: Int): Float {
        val tab = tabs.getChildAt(index)
        return tabs.left + tab.left + tab.width / 2f
    }

    private fun nearest(x: Float) = (0 until tabs.childCount).minBy { abs(centerOf(it) - x) }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (changed) {
            center.target = centerOf(selected)
            center.jump()
        }
    }

    // ---- Touch ----

    override fun onInterceptTouchEvent(event: MotionEvent) = true

    private val hold = Runnable { startSliding() }

    private fun startSliding() {
        sliding = true
        parent.requestDisallowInterceptTouchEvent(true)
        center.duration = 0.3f
        follow(lastX)
    }

    private fun follow(x: Float) {
        center.target = x.coerceIn(centerOf(0), centerOf(tabs.childCount - 1))
    }

    @SuppressLint("ClickableViewAccessibility") // the tabs themselves stay clickable for TalkBack
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (x < panel.left || x > panel.right || event.y < panel.top || event.y > panel.bottom) return false
                pressed = true
                sliding = false
                downX = x
                lastX = x
                driftX = 0f
                hideAt = 0L
                center.duration = 0.5f
                center.target = centerOf(nearest(x))
                grow.duration = 0.15f
                grow.target = 1f
                showSelected(false)
                postDelayed(hold, HOLD_MS)
                run()
            }
            MotionEvent.ACTION_MOVE -> {
                driftX += x - lastX
                lastX = x
                if (!sliding && abs(x - downX) > slop) {
                    removeCallbacks(hold)
                    startSliding()
                }
                if (sliding) {
                    follow(x)
                    val pull = (driftX / panel.width).coerceIn(-1f, 1f)
                    drift.target = sign(pull) * (1 - (1 - abs(pull)) * (1 - abs(pull))) * DRIFT_DP * density
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(hold)
                pressed = false
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                val index = if (cancelled) selected else nearest(x)
                sliding = false
                drift.target = 0f
                hideAt = System.nanoTime() + HIDE_DELAY_NS
                if (index != selected) tabs.getChildAt(index).performClick()
                select(selected, animate = true)
            }
        }
        return true
    }

    // ---- Movement ----

    private fun run() {
        if (running) return
        running = true
        lastFrame = 0L
        postOnAnimation(ticker)
    }

    private val ticker = object : Runnable {
        override fun run() {
            val now = System.nanoTime()
            val dt = if (lastFrame == 0L) 0.008f else min((now - lastFrame) / 1e9f, 0.05f)
            lastFrame = now
            center.step(dt)
            drift.step(dt, damping = 0.55f, stiffness = 800f)
            // Stay glass until the lens has nearly arrived, then melt back into the pill.
            val arrived = abs(center.value - center.target) < 6 * density
            if (!pressed && now >= hideAt && arrived) {
                glass = maxOf(0f, glass - dt / HIDE_S)
                grow.duration = 0.3f
                grow.target = 0f
            } else if (pressed || glass > 0f) glass = min(1f, glass + dt / SHOW_S)
            grow.step(dt)
            speed += (center.velocity / density - speed) * 0.3f
            panel.translationX = drift.value
            tabs.translationX = drift.value
            invalidate()
            onMoving?.invoke()
            running = pressed || glass > 0f || !center.resting || !drift.resting || !grow.resting
            if (running) postOnAnimation(this)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hold)
        removeCallbacks(ticker)
        running = false
        super.onDetachedFromWindow()
    }

    /** Moves like vivo's springs: a time to settle in seconds, without bounce by default. */
    private inner class Spring(var value: Float) {
        var target = value
        var velocity = 0f
        var duration = 0.5f
        val resting get() = abs(value - target) < 0.004f && abs(velocity) < 0.05f

        fun jump() {
            value = target
            velocity = 0f
        }

        fun step(dt: Float, damping: Float = 1f, stiffness: Float = 0f) {
            val rate = if (stiffness > 0) sqrt(stiffness) else (2 * PI / duration).toFloat()
            val parts = (dt / 0.002f).toInt() + 1
            repeat(parts) {
                val h = dt / parts
                velocity += ((target - value) * rate * rate - 2 * damping * rate * velocity) * h
                value += velocity * h
            }
            if (resting) jump()
        }
    }

    // ---- Drawing ----

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        // The pill sits between the glass and the icons.
        if (child === tabs) drawPill(canvas)
        return super.drawChild(canvas, child, drawingTime)
    }

    private val pillHalfWidth get() = tabs.getChildAt(0).width / 2f - INSET_DP * density
    private val pillHalfHeight get() = tabs.height / 2f - INSET_DP * density
    private val middle get() = tabs.top + tabs.height / 2f

    private fun drawPill(canvas: Canvas) {
        val hw = pillHalfWidth
        val hh = pillHalfHeight
        val x = center.value + drift.value
        // Without the lens (older Android) the pill itself grows and brightens.
        val scale = if (lens == null) 1 + 0.12f * grow.value else 1f
        pill.color = 0xFFFFFFFF.toInt()
        pill.alpha = if (lens == null) (36 + 26 * glass).toInt() else (36 * (1 - glass)).toInt()
        canvas.drawRoundRect(
            x - hw * scale, middle - hh * scale, x + hw * scale, middle + hh * scale, hh * scale, hh * scale, pill
        )
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (Build.VERSION.SDK_INT >= 33 && glass > 0f && canvas.isHardwareAccelerated) lens?.draw(canvas)
    }

    /** Draws what lies under the lens again, bent like thick clear glass. */
    @RequiresApi(33)
    private inner class Lens {
        private val shader = RuntimeShader(LENS)
        private val node = RenderNode("lens")
        private val lit = Paint().apply {
            // Every icon under the lens looks selected.
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(1f, 1f, 1f, 2.2f) })
        }

        fun draw(canvas: Canvas) {
            val source = panel.backdrop ?: return
            val scale = 1 + (GROW - 1) * grow.value
            val stretch = min(abs(speed) / 3000f, 1f) * 0.4f
            val hw = pillHalfWidth * scale * (1 + stretch)
            val hh = pillHalfHeight * scale * (1 - stretch)
            val margin = 2 * density
            val w = (2 * (hw + margin)).toInt()
            val h = (2 * (hh + margin)).toInt()
            val left = center.value + drift.value - w / 2f
            val top = middle - h / 2f

            node.setPosition(0, 0, w, h)
            val record = node.beginRecording()
            try {
                record.translate(-left, -top)
                getLocationInWindow(place)
                source.getLocationInWindow(origin)
                record.save()
                record.translate((origin[0] - place[0]).toFloat(), (origin[1] - place[1]).toFloat())
                source.draw(record)
                record.restore()
                record.save()
                record.translate(panel.left + drift.value, panel.top.toFloat())
                panel.drawGlass(record)
                record.restore()
                record.translate(tabs.left + drift.value, tabs.top.toFloat())
                record.saveLayer(0f, 0f, tabs.width.toFloat(), tabs.height.toFloat(), lit)
                tabs.draw(record)
                record.restore()
            } finally {
                node.endRecording()
            }
            shader.setFloatUniform("size", w.toFloat(), h.toFloat())
            shader.setFloatUniform("half_", hw, hh)
            shader.setFloatUniform("dp", density)
            shader.setFloatUniform("amount", grow.value.coerceIn(0f, 1f))
            node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
            node.alpha = glass
            canvas.save()
            canvas.translate(left, top)
            canvas.drawRenderNode(node)
            canvas.restore()
        }
    }

    private companion object {
        const val HOLD_MS = 300L
        const val HIDE_DELAY_NS = 80_000_000L
        const val HIDE_S = 0.2f
        const val SHOW_S = 0.06f
        const val GROW = 1.2f
        const val DRIFT_DP = 4f
        const val INSET_DP = 4f

        const val LENS = """
            uniform shader content;
            uniform float2 size;
            uniform float2 half_;
            uniform float dp;
            uniform float amount;

            float edge(float2 p) {
                float r = min(half_.x, half_.y);
                float2 q = abs(p) - half_ + r;
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            }
            half4 main(float2 at) {
                float2 p = at - size * 0.5;
                float d = edge(p);
                float cover = clamp(0.5 - d, 0.0, 1.0);
                if (cover <= 0.0) return half4(0.0);
                float2 n = normalize(float2(edge(p + float2(1, 0)) - edge(p - float2(1, 0)),
                                            edge(p + float2(0, 1)) - edge(p - float2(0, 1))) + 0.0001);
                // Flat and slightly enlarging in the middle, strongly bent near the rim.
                float rim = clamp(1.0 + d / (12.0 * dp), 0.0, 1.0);
                float bend = rim * rim * rim * 4.6 * dp * amount;
                float2 from = p / (1.0 + 0.13 * amount);
                float2 mid = size * 0.5;
                float split = 0.22;
                half4 g = content.eval(mid + from - n * bend);
                half r = content.eval(mid + from - n * bend * (1.0 - split)).r;
                half b = content.eval(mid + from - n * bend * (1.0 + split)).b;
                float3 c = float3(r, g.g, b);
                c += 0.045;
                // Light catches the rim at the upper left and lower right.
                float line = smoothstep(-1.6 * dp, -0.4 * dp, d);
                float facing = abs(dot(n, normalize(float2(-0.55, -0.83))));
                c += line * (0.10 + 0.55 * pow(facing, 3.0));
                c += rim * rim * 0.05;
                return half4(half3(clamp(c, 0.0, 1.0)), 1.0) * half(cover);
            }
        """
    }
}
