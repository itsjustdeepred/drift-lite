package com.eddyizm.tempus.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp

/**
 * Placeholder for a list of songs that is loading: rows shaped like the result (cover, title, artist) that pulse
 * softly, so the screen keeps its layout instead of showing a spinner and then jumping.
 */
@Composable
fun DriftSkeletonList(rows: Int = 6, modifier: Modifier = Modifier) {
    val pulse by rememberInfiniteTransition(label = "skeleton").animateFloat(0.45f, 1f,
        infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha")
    // the alpha is read in the layer, not in composition: no recomposition per frame
    Column(modifier.fillMaxWidth().graphicsLayer { alpha = pulse }.clearAndSetSemantics { }) {
        repeat(rows) { i ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).background(DriftPalette.cardHi))
                Spacer(Modifier.width(12.dp))
                Column {
                    Box(Modifier.width((180 - (i % 3) * 36).dp).height(14.dp).clip(RoundedCornerShape(4.dp)).background(DriftPalette.cardHi))
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.width((110 - (i % 2) * 24).dp).height(11.dp).clip(RoundedCornerShape(4.dp)).background(DriftPalette.card))
                }
            }
        }
    }
}
