package com.eddyizm.tempus.ui.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Sizes shared by the Compose screens. */
object DriftDimens {
    /**
     * Space to leave at the end of a scrolling screen so its last row can be scrolled clear of the floating bar and
     * the mini player (144dp, see dimens.xml), whatever the system navigation takes below them (gesture pill or the
     * three buttons), plus a little air.
     */
    val bottomBar: Dp
        @Composable get() = 160.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
}
