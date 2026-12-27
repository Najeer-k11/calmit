package com.ndev.calmit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.core.view.isVisible
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A dialog that moves like vivo's: it springs up from the bottom over a dimmed screen, and when a
 * finger is dragged past its edge it leans and stretches after it, then springs back.
 *
 * Its one child is the [GlassPanel]. It lives in the same window as the page, because glass can
 * only show what is in its own window.
 */
class GlassSheet @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    FrameLayout(context, attrs) {

    /** The dark layer below the glass. It is part of the page, so the glass is dimmed too. */
    var dim: View? = null
    var onMoving: (() -> Unit)? = null
    var onDismissed: (() -> Unit)? = null
    var isOpen = false
        private set

    private val density = resources.displayMetrics.density
    private val panel get() = getChildAt(0)
    private val bounds = Rect()
    private var dragging = false

    fun open() {
        isOpen = true
        isVisible = true
        dim?.isVisible = true
        dim?.alpha = 0f
        dim?.animate()?.alpha(1f)?.setDuration(250)?.withEndAction(null)
        // Wait for a layout, so the height is known.
        panel.alpha = 0f
        post {
            panel.alpha = 1f
            panel.scaleX = 1f
            panel.scaleY = 1f
            panel.translationX = 0f
            panel.translationY = (height - panel.top).toFloat()
            panel.animate().translationY(0f).setDuration(780).setInterpolator(Bounce(0.25f, 2f))
                .setUpdateListener { onMoving?.invoke() }.withEndAction(null)
        }
        panel.requestFocus()
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        dim?.animate()?.alpha(0f)?.setDuration(250)?.withEndAction { dim?.isVisible = false }
        panel.animate().translationY((height - panel.top).toFloat()).setDuration(300)
            .setInterpolator(PathInterpolator(0.5f, 0.2f, 0.5f, 1f))
            .setUpdateListener { onMoving?.invoke() }
            .withEndAction { isVisible = false }
        onDismissed?.invoke()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        // Buttons keep their own touches. Everything else is a drag or a tap outside.
        if (!isOpen) return true
        if (event.actionMasked != MotionEvent.ACTION_DOWN) return false
        return !hitsButton(panel, event.rawX.toInt(), event.rawY.toInt())
    }

    private fun hitsButton(view: View, x: Int, y: Int): Boolean {
        if (view is android.view.ViewGroup) {
            return (0 until view.childCount).any { hitsButton(view.getChildAt(it), x, y) }
        }
        return view.isClickable && view.getGlobalVisibleRect(bounds) && bounds.contains(x, y)
    }

    @SuppressLint("ClickableViewAccessibility") // the buttons and Back do the same for TalkBack
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isOpen) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = event.x >= panel.left && event.x <= panel.right && event.y >= panel.top && event.y <= panel.bottom
                if (dragging) panel.animate().cancel()
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                val pastX = event.x - event.x.coerceIn(panel.left.toFloat(), panel.right.toFloat())
                val pastY = event.y - event.y.coerceIn(panel.top.toFloat(), panel.bottom.toFloat())
                val x = soften(pastX)
                val y = soften(pastY)
                panel.translationX = x * LEAN_DP * density
                panel.translationY = y * LEAN_DP * density
                panel.scaleX = 1 + STRETCH * (abs(x) - 0.5f * abs(y))
                panel.scaleY = 1 + STRETCH * (abs(y) - 0.5f * abs(x))
                onMoving?.invoke()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    panel.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(600)
                        .setInterpolator(Bounce(0.35f, 2f)).setUpdateListener { onMoving?.invoke() }.withEndAction(null)
                } else if (event.actionMasked == MotionEvent.ACTION_UP) close()
                dragging = false
            }
        }
        return true
    }

    /** Follows the finger at first, then resists. The result is between -1 and 1. */
    private fun soften(past: Float) = sign(past) * (1 - exp(-abs(past) / (110 * density)))

    /** A spring as an interpolator. [swings] is how many swings fit in the duration. */
    private class Bounce(bounce: Float, swings: Float) : Interpolator {
        private val damping = 1 - bounce
        private val rate = (2 * PI * swings).toFloat()
        private val swing = rate * sqrt(1 - damping * damping)

        override fun getInterpolation(t: Float): Float {
            if (t >= 1f) return 1f
            return 1 - exp(-damping * rate * t) * (cos(swing * t) + damping * rate / swing * sin(swing * t))
        }
    }

    private companion object {
        const val STRETCH = 0.08f
        const val LEAN_DP = 20f
    }
}
