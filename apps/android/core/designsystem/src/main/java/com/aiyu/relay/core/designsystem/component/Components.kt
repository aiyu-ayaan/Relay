package com.aiyu.relay.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.AssistChip
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.WarningAmber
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

enum class StatusTone { Connected, Connecting, Paused, Warning, Error, Offline }

/** Status is never colour alone: a distinct icon and a word (hard rule 6). Read by TalkBack as the word. */
@Composable
fun StatusPill(text: String, tone: StatusTone, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val status = LocalStatusColors.current
    val bg = when (tone) {
        StatusTone.Connected -> status.successContainer
        StatusTone.Connecting -> cs.secondaryContainer
        StatusTone.Paused -> cs.surfaceContainerHighest
        StatusTone.Warning -> cs.tertiaryContainer
        StatusTone.Error -> cs.errorContainer
        StatusTone.Offline -> cs.surfaceContainerHighest
    }
    val fg = when (tone) {
        StatusTone.Connected -> status.onSuccessContainer
        StatusTone.Connecting -> cs.onSecondaryContainer
        StatusTone.Paused -> cs.onSurfaceVariant
        StatusTone.Warning -> cs.onTertiaryContainer
        StatusTone.Error -> cs.onErrorContainer
        StatusTone.Offline -> cs.onSurfaceVariant
    }
    val icon: ImageVector? = when (tone) {
        StatusTone.Connected -> Icons.Rounded.CheckCircle
        StatusTone.Connecting -> Icons.Rounded.Sync
        StatusTone.Paused -> Icons.Rounded.PauseCircleOutline
        StatusTone.Warning -> Icons.Rounded.WarningAmber
        StatusTone.Error -> Icons.Rounded.ErrorOutline
        StatusTone.Offline -> null
    }
    Surface(color = bg, shape = CircleShape, modifier = modifier) {
        Row(
            Modifier.padding(horizontal = Dimens.md, vertical = Dimens.xs + Dimens.xxs),
            horizontalArrangement = Arrangement.spacedBy(Dimens.xs + Dimens.xxs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (tone == StatusTone.Connected) status.success else fg,
                    modifier = Modifier.size(Dimens.lg).clearAndSetSemantics {},
                )
            } else {
                Box(
                    Modifier
                        .size(Dimens.sm)
                        .clearAndSetSemantics {}
                        .background(cs.outline, CircleShape),
                )
            }
            Text(text, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1)
        }
    }
}

/** Grouped list row: large outer corners on the first and last row, small inner ones (doc 10 §3). */
fun groupedRowShape(first: Boolean, last: Boolean): RoundedCornerShape {
    val big = Dimens.xl
    val small = Dimens.xs
    return RoundedCornerShape(
        topStart = if (first) big else small,
        topEnd = if (first) big else small,
        bottomEnd = if (last) big else small,
        bottomStart = if (last) big else small,
    )
}

/**
 * A problem and its fix in one card (doc 10 §6): tertiary shape icon, title, what it breaks, then [content]
 * (chips or a button). Used where a missing grant stops a feature, never as a nag for opt-in grants.
 */
@Composable
fun FixItCard(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.extraLarge, color = cs.surfaceContainerHigh, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(Dimens.lg), verticalArrangement = Arrangement.spacedBy(Dimens.md)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.lg)) {
                ShapeIcon(icon, size = Dimens.iconContainer - Dimens.sm, container = cs.tertiaryContainer, tint = cs.onTertiaryContainer)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.xxs)) {
                    Text(title, style = MaterialTheme.typography.titleMediumEmphasized, modifier = Modifier.semantics { heading() })
                    Text(body, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                }
            }
            content()
        }
    }
}

/** A missing grant (doc 10 §6): warning icon and the grant's name; [state] is read out, so it is never icon alone. */
@Composable
fun PermissionChip(label: String, state: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    AssistChip(
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = {
            Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(AssistChipDefaults.IconSize))
        },
        modifier = modifier.semantics { stateDescription = state },
    )
}
