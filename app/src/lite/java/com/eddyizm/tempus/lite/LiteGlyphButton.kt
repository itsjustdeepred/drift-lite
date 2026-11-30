package com.eddyizm.tempus.lite

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Drift Lite: a character used as a button ("←", "⋮", "✕", "↑", "↓"). Screen readers announce [description]
 * as a button instead of reading the character, and the touch target is never smaller than the minimum size.
 */
@Composable
internal fun GlyphButton(
    glyph: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = LHi,
    fontSize: TextUnit = 22.sp,
    enabled: Boolean = true,
    padding: PaddingValues = PaddingValues(8.dp),
) {
    Box(
        modifier.minimumInteractiveComponentSize().clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .semantics { role = Role.Button; contentDescription = description }
            .padding(padding),
        contentAlignment = Alignment.Center,
    ) {
        Text(glyph, color = color, fontSize = fontSize, modifier = Modifier.clearAndSetSemantics { })
    }
}
