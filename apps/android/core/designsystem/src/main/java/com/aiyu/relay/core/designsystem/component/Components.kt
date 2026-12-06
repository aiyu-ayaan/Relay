package com.aiyu.relay.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aiyu.relay.core.designsystem.R
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.designsystem.theme.LocalStatusColors

/** Relay's mark, tinted. */
@Composable
fun relayMark(): Painter = painterResource(R.drawable.ic_relay_mark)

/** MaterialShapes icon container (Cookie9Sided), Relay's device marker; [rotation] spins only the shape. */
@Composable
fun ShapeIcon(
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    painter: Painter? = null,
    size: Dp = Dimens.iconContainer,
    container: Color = MaterialTheme.colorScheme.primaryContainer,
    tint: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    rotation: Float = 0f,
) {
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(size)
                .rotate(rotation)
                .background(container, MaterialShapes.Cookie9Sided.toShape()),
        )
        val inner = Modifier.size(size * 0.46f)
        when {
            painter != null -> Icon(painter, contentDescription = null, modifier = inner, tint = tint)
            icon != null -> Icon(icon, contentDescription = null, modifier = inner, tint = tint)
        }
    }
}

/** Status is never colour alone: a dot and a word (hard rule 6). Read by TalkBack as the word. */
@Composable
fun StatusPill(text: String, positive: Boolean, modifier: Modifier = Modifier) {
    val status = LocalStatusColors.current
    val bg = if (positive) status.successContainer else MaterialTheme.colorScheme.surfaceContainerHighest
    val fg = if (positive) status.onSuccessContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(color = bg, shape = CircleShape, modifier = modifier) {
        Row(
            Modifier.padding(horizontal = Dimens.md, vertical = Dimens.xs + Dimens.xxs),
            horizontalArrangement = Arrangement.spacedBy(Dimens.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .clearAndSetSemantics {}
                    .background(if (positive) status.success else MaterialTheme.colorScheme.outline, CircleShape),
            )
            Text(text, style = MaterialTheme.typography.labelLarge, color = fg)
        }
    }
}
