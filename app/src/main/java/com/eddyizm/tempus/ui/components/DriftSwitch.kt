package com.eddyizm.tempus.ui.components

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Checkable
import android.widget.Switch
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.eddyizm.tempus.R
import com.google.android.material.color.MaterialColors

/** The switch of the settings rows: a pill with a white thumb. The row handles the tap, this only shows the state. */
class DriftSwitch @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs), Checkable {

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val on = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
    private val off = ContextCompat.getColor(context, R.color.drift_switch_off)
    private var checked = false
    private var position = 0f
    private var animator: ValueAnimator? = null

    override fun isChecked() = checked
    override fun toggle() = setChecked(!checked)

    override fun setChecked(value: Boolean) {
        if (checked == value) return
        checked = value
        animator?.cancel()
        val end = if (value) 1f else 0f
        // rows are recycled: only a change on screen moves the thumb
        if (!isLaidOut || !isAttachedToWindow) { position = end; invalidate(); return }
        animator = ValueAnimator.ofFloat(position, end).apply {
            duration = 180
            addUpdateListener { position = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(Math.round(50 * density), Math.round(30 * density))

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) 1f - position else position
        paint.color = ColorUtils.blendARGB(off, on, position)
        paint.alpha = if (isEnabled) 255 else 110
        canvas.drawRoundRect(0f, 0f, width.toFloat(), h, h / 2, h / 2, paint)
        paint.color = -1
        canvas.drawCircle(h / 2 + x * (width - h), h / 2, h / 2 - 2 * density, paint)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = Switch::class.java.name
        info.isCheckable = true
        info.isChecked = checked
    }
}
