package com.eddyizm.tempus.ui.components

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.view.View
import androidx.compose.ui.graphics.toArgb
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.SeekBarPreference
import androidx.preference.SwitchPreference
import androidx.recyclerview.widget.RecyclerView
import com.eddyizm.tempus.R

/**
 * Settings pages as grouped cards: the rows between two labels share a rounded card with thin separators,
 * notes stay outside it. Only the look: rows, keys and behavior are those of the preference library.
 */
object DriftSettingsCards {

    private const val SIDE = 16f
    private const val RADIUS = 14f

    /** The list, once the fragment has its view. */
    @JvmStatic
    fun attach(fragment: PreferenceFragmentCompat) {
        if (!DriftPalette.clean) return
        fragment.setDivider(null)
        val list = fragment.listView ?: return
        val side = Math.round(SIDE * list.resources.displayMetrics.density)
        list.setPadding(side, list.paddingTop, side, list.paddingBottom)
        list.clipToPadding = false
        list.setBackgroundColor(DriftPalette.groupedArgb())
        list.addItemDecoration(Cards(list.resources.displayMetrics.density))
    }

    /** Row layouts; to call again for preferences added later. */
    @JvmStatic
    fun style(group: PreferenceGroup) {
        if (!DriftPalette.clean) return
        for (i in 0 until group.preferenceCount) {
            val p = group.getPreference(i)
            p.isIconSpaceReserved = false
            p.icon = null
            when {
                p is PreferenceCategory -> if (p.layoutResource != R.layout.drift_pref_hidden_header) p.layoutResource = R.layout.drift_pref_category
                isNote(p) -> p.layoutResource = R.layout.drift_pref_note
                p is SeekBarPreference -> p.layoutResource = R.layout.drift_pref_slider
                else -> {
                    p.layoutResource = R.layout.drift_pref_row
                    if (p is SwitchPreference) p.widgetLayoutResource = R.layout.drift_pref_switch
                    else if (p.isSelectable) p.widgetLayoutResource = R.layout.drift_pref_chevron
                }
            }
            if (p is PreferenceGroup) style(p)
        }
    }

    private fun isNote(p: Preference) = !p.isSelectable && p.title.isNullOrEmpty()

    private class Cards(private val density: Float) : RecyclerView.ItemDecoration() {
        private val card = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint()
        private val path = Path()

        @SuppressLint("RestrictedApi")
        private fun inCard(list: RecyclerView, position: Int): Boolean {
            val adapter = list.adapter as? PreferenceGroupAdapter ?: return false
            if (position < 0 || position >= adapter.itemCount) return false
            val p = adapter.getItem(position) ?: return false
            return p !is PreferenceCategory && !isNote(p)
        }

        override fun getItemOffsets(out: Rect, view: View, list: RecyclerView, state: RecyclerView.State) {
            // a card that does not follow a label still needs some air above it
            val pos = list.getChildAdapterPosition(view)
            if (pos == 0 && inCard(list, 0)) out.top = Math.round(12 * density)
        }

        override fun onDraw(canvas: Canvas, list: RecyclerView, state: RecyclerView.State) {
            card.color = (if (DriftPalette.dark) DriftPalette.card else DriftPalette.surface).toArgb()
            line.color = DriftPalette.divider.toArgb()
            val r = RADIUS * density
            for (i in 0 until list.childCount) {
                val v = list.getChildAt(i)
                val pos = list.getChildAdapterPosition(v)
                if (!inCard(list, pos)) continue
                val first = !inCard(list, pos - 1)
                val last = !inCard(list, pos + 1)
                val top = v.top + v.translationY
                val bottom = v.bottom + v.translationY
                path.reset()
                val a = if (first) r else 0f
                val b = if (last) r else 0f
                path.addRoundRect(v.left.toFloat(), top, v.right.toFloat(), bottom, floatArrayOf(a, a, a, a, b, b, b, b), Path.Direction.CW)
                canvas.drawPath(path, card)
                if (!last) canvas.drawRect(v.left + SIDE * density, bottom - density / 2, v.right.toFloat(), bottom, line)
            }
        }
    }
}
