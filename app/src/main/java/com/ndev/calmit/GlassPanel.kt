package com.ndev.calmit

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import kotlin.math.min

/**
 * A glass container with three levels, best first:
 *  1. SYSTEM: vivo's own glass on OriginOS 7.
 *  2. BLUR: a live frosted blur of [backdrop], Android 12 and newer.
 *  3. PLAIN: a translucent panel.
 *
 * [backdrop] must be a view that does not contain this panel.
 */
class GlassPanel @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    FrameLayout(context, attrs) {

    enum class Mode { SYSTEM, BLUR, PLAIN }

    var mode = Mode.PLAIN
        private set
    var backdrop: View? = null
    /** Test only: shows one level even where a better one is available. */
    var forced: Mode? = null

    private val density = resources.displayMetrics.density
    private val maxRadius = 30 * density
    private val clip = Path()
    private val fill = Paint().apply { color = ContextCompat.getColor(context, R.color.panel) }
    private val tint = Paint().apply { color = 0x73101018 }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val blur = if (Build.VERSION.SDK_INT >= 31) Blur() else null
    private val mine = IntArray(2)
    private val theirs = IntArray(2)

    init {
        setWillNotDraw(false)
        isClickable = true // touches on the panel must not reach the list behind it
    }

    private val radius get() = min(maxRadius, height / 2f)

    /** Call when the screen resumes, because the user can change the glass level in Settings. */
    fun refresh() {
        if (width == 0) return
        val before = mode
        val system = (forced == null || forced == Mode.SYSTEM) && VivoGlass.apply(this, radius)
        mode = when {
            system -> Mode.SYSTEM
            forced != Mode.PLAIN && blur != null && backdrop != null -> Mode.BLUR
            else -> Mode.PLAIN
        }
        if (mode != before) Log.i("Calmit", "Glass level: $mode")
        invalidate()
    }

    /** Call for every frame in which the backdrop moved. Only the BLUR level needs it. */
    fun backdropChanged() {
        if (mode == Mode.BLUR && isShown) invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        clip.reset()
        clip.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, Path.Direction.CW)
        edge.shader = LinearGradient(
            0f, 0f, w * 0.3f, h.toFloat(),
            intArrayOf(0x80FFFFFF.toInt(), 0x1AFFFFFF, 0x4DFFFFFF), null, Shader.TileMode.CLAMP
        )
        post { refresh() }
    }

    override fun onDraw(canvas: Canvas) {
        if (mode != Mode.SYSTEM) drawGlass(canvas)
    }

    /** Also used by [FloatingBar], whose lens needs a copy of the panel that it can bend. */
    fun drawGlass(canvas: Canvas) {
        canvas.save()
        canvas.clipPath(clip)
        val source = backdrop
        val drawn = mode != Mode.PLAIN && Build.VERSION.SDK_INT >= 31 && source != null &&
            canvas.isHardwareAccelerated && blur?.draw(canvas, source) == true
        canvas.drawPaint(if (drawn) tint else fill)
        canvas.restore()
        val inset = edge.strokeWidth / 2
        canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, edge)
    }

    /** Records the backdrop at quarter size, blurs that, and draws it back at full size. */
    @RequiresApi(31)
    private inner class Blur {
        private val node = RenderNode("glass").apply {
            setRenderEffect(RenderEffect.createBlurEffect(2 * density, 2 * density, Shader.TileMode.CLAMP))
        }

        fun draw(canvas: Canvas, source: View): Boolean {
            val w = width / SHRINK
            val h = height / SHRINK
            if (w == 0 || h == 0) return false
            getLocationInWindow(mine)
            source.getLocationInWindow(theirs)
            node.setPosition(0, 0, w + 1, h + 1)
            val record = node.beginRecording()
            try {
                record.scale(1f / SHRINK, 1f / SHRINK)
                record.translate((theirs[0] - mine[0]).toFloat(), (theirs[1] - mine[1]).toFloat())
                source.draw(record)
            } finally {
                node.endRecording()
            }
            canvas.save()
            canvas.scale(SHRINK.toFloat(), SHRINK.toFloat())
            canvas.drawRenderNode(node)
            canvas.restore()
            return true
        }
    }

    private companion object {
        const val SHRINK = 4
    }
}
