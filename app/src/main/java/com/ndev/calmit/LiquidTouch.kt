package com.ndev.calmit

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Squishy press and drag: grows when pressed, stretches towards the finger, wobbles back on
 * release. Public Android APIs only, so it works on any phone. Clicks still work normally.
 */
class LiquidTouch private constructor(private val view: View) :
    View.OnTouchListener, Choreographer.FrameCallback {

    private class Spring(var value: Float) {
        var target = value
        var velocity = 0f
        private var zeta = 1f
        private var omega = 60f

        fun to(target: Float, duration: Float, bounce: Float) {
            this.target = target
            zeta = 1f / (1f + bounce)
            omega = if (zeta >= 1f) (2 * Math.PI / ln(2.0)).toFloat() / duration
            else ln(zeta / (sqrt(1 - zeta * zeta) * 0.001f)) / (zeta * duration)
        }

        fun step(dt: Float) {
            velocity += (-omega * omega * (value - target) - 2 * zeta * omega * velocity) * dt
            value += velocity * dt
        }

        fun settled(eps: Float) = abs(value - target) < eps && abs(velocity) < eps * 20
    }

    private val density = view.resources.displayMetrics.density
    private val press = Spring(1f)
    private val stretchX = Spring(1f)
    private val stretchY = Spring(1f)
    private val moveX = Spring(0f)
    private val moveY = Spring(0f)
    private var downX = 0f
    private var downY = 0f
    private var lastFrame = 0L
    private var running = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View, e: MotionEvent): Boolean {
        if (!ValueAnimator.areAnimatorsEnabled()) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                val grow = min(MAX_PRESS, 1f + PRESS_GROW_DP * density / v.width.coerceAtLeast(1))
                press.to(grow, 0.15f, 0f)
                start()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                val px = 1f - exp(-abs(dx) / DAMPING_PX)
                val py = 1f - exp(-abs(dy) / DAMPING_PX)
                // Widening one axis thins the other, which is what makes it look like liquid.
                val sx = 1f + STRETCH * px
                val sy = 1f + STRETCH * py
                stretchX.to(sx / sy, 0.1f, 0f)
                stretchY.to(sy / sx, 0.1f, 0f)
                moveX.to((if (dx < 0) -px else px) * MAX_MOVE_PX, 0.1f, 0f)
                moveY.to((if (dy < 0) -py else py) * MAX_MOVE_PX, 0.1f, 0f)
                start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                for (s in listOf(press, stretchX, stretchY)) s.to(1f, 0.35f, 0.6f)
                for (s in listOf(moveX, moveY)) s.to(0f, 0.35f, 0.6f)
                start()
            }
        }
        return false // let the view handle its own clicks
    }

    private fun start() {
        if (running) return
        running = true
        lastFrame = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(now: Long) {
        val dt = if (lastFrame == 0L) 1 / 120f else min((now - lastFrame) / 1e9f, 1 / 30f)
        lastFrame = now
        repeat(8) {
            press.step(dt / 8); stretchX.step(dt / 8); stretchY.step(dt / 8)
            moveX.step(dt / 8); moveY.step(dt / 8)
        }
        val done = press.settled(0.001f) && stretchX.settled(0.001f) &&
            stretchY.settled(0.001f) && moveX.settled(0.1f) && moveY.settled(0.1f)
        if (done) {
            for (s in listOf(press, stretchX, stretchY, moveX, moveY)) {
                s.value = s.target
                s.velocity = 0f
            }
        }
        view.scaleX = press.value * stretchX.value
        view.scaleY = press.value * stretchY.value
        view.translationX = moveX.value
        view.translationY = moveY.value
        running = !done && view.isAttachedToWindow
        if (running) Choreographer.getInstance().postFrameCallback(this)
    }

    companion object {
        // Defaults read from OriginOS 7.
        private const val MAX_PRESS = 1.2f
        private const val STRETCH = 0.22f
        private const val DAMPING_PX = 600f
        private const val MAX_MOVE_PX = 84f
        // Own choice: vivo sets this per component.
        private const val PRESS_GROW_DP = 12f

        fun attach(view: View) {
            view.isClickable = true
            (view.parent as? ViewGroup)?.clipChildren = false // don't cut off the stretch
            view.setOnTouchListener(LiquidTouch(view))
        }
    }
}
