package com.eddyizm.tempus.ui.glass

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import com.eddyizm.tempus.R

/**
 * Frosted glass for the floating bottom bar and the mini player.
 *
 * [GlassTarget] wraps the screens and records them into a RenderNode; a [GlassDrawable] set as the background of a
 * view floating above draws that same node again, blurred, under a translucent tint. Real blur needs Android 12
 * (RenderEffect): below that, and on software canvases, the drawable falls back to a nearly opaque tint.
 */
class GlassTarget @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {

    private val node: Any? = if (Build.VERSION.SDK_INT >= 31) GlassApi31.node("glassTarget") else null

    /** The recorded content, or null when blur is not available. */
    internal fun content(): Any? = if (recorded) node else null
    private var recorded = false

    override fun dispatchDraw(canvas: Canvas) {
        if (Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated && width > 0 && height > 0) {
            GlassApi31.record(node!!, width, height, canvas) { super.dispatchDraw(it) }
            recorded = true
        } else {
            recorded = false
            super.dispatchDraw(canvas)
        }
    }
}

class GlassDrawable(private val host: View, private val radius: Float) : Drawable() {

    private val density = host.resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density }
    private val rect = RectF()
    private val here = IntArray(2)
    private val there = IntArray(2)
    private val blur: Any? = if (Build.VERSION.SDK_INT >= 31) GlassApi31.blurNode(24f * density) else null
    private var target: GlassTarget? = null

    /** Tint over the blurred content. */
    var glassTint: Int = 0x99101016.toInt()
        set(value) { field = value; invalidateSelf() }
    /** Fill used when the content cannot be blurred. */
    var solid: Int = 0xF217171C.toInt()
        set(value) { field = value; invalidateSelf() }
    var stroke: Int = 0x29FFFFFF
        set(value) { field = value; invalidateSelf() }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        rect.set(b)
        var blurred = false
        if (Build.VERSION.SDK_INT >= 31 && canvas.isHardwareAccelerated) {
            val t = target ?: (host.rootView.findViewById<View>(R.id.glass_target) as? GlassTarget)?.also { target = it }
            val content = t?.content()
            if (t != null && content != null && t.isAttachedToWindow) {
                host.getLocationInWindow(here)
                t.getLocationInWindow(there)
                GlassApi31.draw(canvas, blur!!, content, b.width(), b.height(),
                    (there[0] - here[0]).toFloat(), (there[1] - here[1]).toFloat())
                blurred = true
            }
        }
        fill.color = if (blurred) glassTint else solid
        canvas.drawRoundRect(rect, radius, radius, fill)
        edge.color = stroke
        val half = density / 2
        rect.inset(half, half)
        canvas.drawRoundRect(rect, radius - half, radius - half, edge)
    }

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, radius)
        outline.alpha = 0f // clip only, no shadow
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        /** Gives [view] a glass background clipped to a rounded rectangle of [radiusDp]. */
        @JvmStatic
        fun attach(view: View, radiusDp: Float): GlassDrawable {
            (view.background as? GlassDrawable)?.let { return it }
            val glass = GlassDrawable(view, radiusDp * view.resources.displayMetrics.density)
            view.background = glass
            view.outlineProvider = ViewOutlineProvider.BACKGROUND
            view.clipToOutline = true
            return glass
        }
    }
}

@RequiresApi(31)
private object GlassApi31 {

    fun node(name: String): Any = RenderNode(name)

    fun record(target: Any, w: Int, h: Int, canvas: Canvas, draw: (Canvas) -> Unit) {
        val node = target as RenderNode
        node.setPosition(0, 0, w, h)
        val rc = node.beginRecording()
        try { draw(rc) } finally { node.endRecording() }
        canvas.drawRenderNode(node)
    }

    fun blurNode(radius: Float): Any = RenderNode("glassBlur").apply {
        val saturate = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(1.6f) })
        setRenderEffect(RenderEffect.createColorFilterEffect(saturate,
            RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP)))
    }

    fun draw(canvas: Canvas, blurNode: Any, contentNode: Any, w: Int, h: Int, dx: Float, dy: Float) {
        val blur = blurNode as RenderNode
        val content = contentNode as RenderNode
        blur.setPosition(0, 0, w, h)
        val rc = blur.beginRecording()
        try {
            rc.translate(dx, dy)
            rc.drawRenderNode(content)
        } finally { blur.endRecording() }
        canvas.drawRenderNode(blur)
    }
}
