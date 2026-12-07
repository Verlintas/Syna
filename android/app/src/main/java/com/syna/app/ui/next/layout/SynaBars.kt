package com.syna.app.ui.next.layout

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.syna.app.ui.next.glass.synaGlass
import com.syna.app.ui.next.theme.LocalSynaColors
import com.syna.app.ui.next.theme.LocalSynaRadii
import com.syna.app.ui.next.theme.LocalSynaSpacing

/**
 * A solid action bar. Actions wrap onto a second row rather than shrinking or
 * clipping; the bar grows with its content at 200% font. Glass is reserved for
 * the actions themselves.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SynaBottomActionBar(
    modifier: Modifier = Modifier,
    content: @Composable FlowRowScope.() -> Unit,
) {
    val colors = LocalSynaColors.current
    val spacing = LocalSynaSpacing.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.sheet),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.hairline),
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.xl, vertical = spacing.md),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
            content = content,
        )
    }
}

/**
 * A floating glass dock used by navigation and quick actions. It is a control
 * surface, not a content panel, so the glass material is appropriate here.
 */
@Composable
fun SynaFloatingDock(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val radii = LocalSynaRadii.current
    val spacing = LocalSynaSpacing.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.xl, vertical = spacing.sm),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .synaGlass(
                    shape = RoundedCornerShape(radii.pill),
                    emphasized = true,
                    elevation = 14.dp,
                )
                .padding(horizontal = spacing.xs, vertical = spacing.xs),
        ) {
            content()
        }
    }
}
