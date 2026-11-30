package com.eddyizm.tempus.ui.glass

import android.annotation.SuppressLint
import android.graphics.Outline
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.abs

/** Short haptic ticks for the actions people do without looking (play, like, queue, skip). */
object DriftHaptics {
    @JvmStatic
    fun tick(v: View?) { v?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK) }

    @JvmStatic
    fun confirm(v: View?) {
        v ?: return
        v.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK)
    }
}

/**
 * Mini player swipes: drag the song sideways to skip (left = next, right = previous). The cover and titles follow
 * the finger; past a third of the width (or a quick fling) the song changes, otherwise they spring back.
 * Taps still open the player, vertical drags still move the sheet, and the buttons keep their own touches.
 */
object MiniPlayerSwipe {

    @JvmStatic
    @SuppressLint("ClickableViewAccessibility")
    fun attach(area: View, movers: List<View>, onNext: Runnable, onPrevious: Runnable) {
        val slop = ViewConfiguration.get(area.context).scaledTouchSlop
        val flingSpeed = ViewConfiguration.get(area.context).scaledMinimumFlingVelocity * 6
        var downX = 0f; var downY = 0f; var downT = 0L
        var dragging = false
        area.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; downT = e.eventTime; dragging = false; true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && abs(dx) > slop && abs(dx) > abs(dy) * 1.5f) {
                        dragging = true
                        v.parent?.requestDisallowInterceptTouchEvent(true)   // the bottom sheet must not take it
                    }
                    if (dragging) movers.forEach { it.translationX = dx; it.alpha = 1f - (abs(dx) / v.width).coerceIn(0f, 0.7f) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = e.rawX - downX
                    if (!dragging) {
                        if (e.actionMasked == MotionEvent.ACTION_UP && abs(e.rawY - downY) < slop) v.performClick()
                        return@setOnTouchListener true
                    }
                    val speed = abs(dx) / ((e.eventTime - downT).coerceAtLeast(1) / 1000f)
                    val commit = e.actionMasked == MotionEvent.ACTION_UP && (abs(dx) > v.width / 3f || speed > flingSpeed)
                    if (!commit) {
                        movers.forEach { it.animate().translationX(0f).alpha(1f).setDuration(180).start() }
                    } else {
                        DriftHaptics.tick(v)
                        val out = if (dx < 0) -v.width.toFloat() else v.width.toFloat()
                        movers.forEach { m ->
                            m.animate().translationX(out).alpha(0f).setDuration(140).withEndAction {
                                m.translationX = -out / 3
                                m.animate().translationX(0f).alpha(1f).setDuration(220).setInterpolator(DecelerateInterpolator()).start()
                            }.start()
                        }
                        if (dx < 0) onNext.run() else onPrevious.run()
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }
}

/**
 * The cover flies from the mini player to its place in the full player while the sheet is dragged open (and back).
 * A copy of the cover is drawn above the sheet and moved between the two positions; the real covers are hidden
 * meanwhile, so nothing is drawn twice.
 */
class CoverFlight(private val sheet: ViewGroup) {

    private val ghost = ImageView(sheet.context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        visibility = View.GONE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        elevation = 30 * resources.displayMetrics.density
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) { outline.setRoundRect(0, 0, view.width, view.height, radius) }
        }
        clipToOutline = true
    }
    private var radius = 0f
    private val a = IntArray(2); private val b = IntArray(2); private val root = IntArray(2)

    init { sheet.addView(ghost, FrameLayout.LayoutParams(1, 1)) }

    /** The view the copy shows (the mini player cover is small: the copy is loaded at full size separately). */
    val image: ImageView get() = ghost

    /**
     * [offset] is the sheet's slide offset (0 = mini player, 1 = full player). [from] is the mini player cover,
     * [to] the cover in the full player (null while it is not laid out: then nothing flies).
     */
    fun update(offset: Float, from: View?, to: View?) {
        val flying = offset > 0.001f && offset < 0.999f && from != null && to != null && to.width > 0 && from.width > 0
        if (!flying) {
            if (ghost.visibility != View.GONE) ghost.visibility = View.GONE
            from?.alpha = if (offset <= 0.001f) 1f else from?.alpha ?: 1f
            to?.alpha = 1f
            return
        }
        from!!; to!!
        sheet.getLocationInWindow(root); from.getLocationInWindow(a); to.getLocationInWindow(b)
        // ease out: the cover leaves the mini player quickly and settles softly in the player
        val t = 1f - (1f - offset) * (1f - offset)
        val d = sheet.resources.displayMetrics.density
        val x = lerp(a[0], b[0], t) - root[0]; val y = lerp(a[1], b[1], t) - root[1]
        val w = lerp(from.width, to.width, t); val h = lerp(from.height, to.height, t)
        radius = lerp(8f * d, 20f * d, t)
        val lp = ghost.layoutParams
        if (lp.width != w.toInt() || lp.height != h.toInt()) { lp.width = w.toInt(); lp.height = h.toInt(); ghost.layoutParams = lp }
        ghost.translationX = x; ghost.translationY = y
        ghost.invalidateOutline()
        if (ghost.drawable == null && from is ImageView) ghost.setImageDrawable(from.drawable)
        ghost.visibility = View.VISIBLE
        from.alpha = 0f; to.alpha = 0f
    }

    private fun lerp(a: Int, b: Int, t: Float) = a + (b - a) * t
    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
}
