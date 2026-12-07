package com.aiyu.relay.feature.pairing

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.aiyu.relay.core.listener.Listener
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.designsystem.theme.LocalStatusColors
import com.aiyu.relay.core.strings.R as S

internal fun missingPermissions(ctx: Context, permissions: List<String>): List<String> {
    val granted = { p: String -> ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED }
    // "Select photos" (partial access) is a valid answer: don't keep asking for all photos.
    val partialPhotos = granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    return permissions.filter { !granted(it) && !(partialPhotos && it == Manifest.permission.READ_MEDIA_IMAGES) && !(it == Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED && granted(Manifest.permission.READ_MEDIA_IMAGES)) }
}

/** Anything left to ask: runtime permissions, or notification access (a settings toggle, not a runtime permission). */
internal fun anythingMissing(ctx: Context, permissions: List<String>) =
    missingPermissions(ctx, permissions).isNotEmpty() || !Listener.enabled(ctx)

private fun openListenerSettings(ctx: Context) {
    val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, Listener.component(ctx).flattenToString())
    runCatching { ctx.startActivity(detail) }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } }
}

private enum class Group(val icon: ImageVector, val title: Int, val detail: Int) {
    Calls(Icons.Rounded.Call, S.string.perm_group_calls, S.string.perm_group_calls_detail),
    Photos(Icons.Rounded.Photo, S.string.perm_group_photos, S.string.perm_group_photos_detail),
    Notifications(Icons.Rounded.Notifications, S.string.perm_group_notifications, S.string.perm_group_notifications_detail),
    Other(Icons.Rounded.Extension, S.string.perm_group_other, S.string.perm_group_other_detail),
}

private fun group(permission: String) = when (permission) {
    Manifest.permission.READ_CALL_LOG, Manifest.permission.CALL_PHONE, Manifest.permission.READ_CONTACTS,
    Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.BLUETOOTH_CONNECT -> Group.Calls
    Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED, Manifest.permission.READ_EXTERNAL_STORAGE -> Group.Photos
    Manifest.permission.POST_NOTIFICATIONS -> Group.Notifications
    else -> Group.Other
}

/** One screen, one tap: every runtime permission the features need, asked right after pairing. */
@Composable
internal fun PermissionsScreen(computer: String, permissions: List<String>, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var tick by remember { mutableIntStateOf(0) }
    val missing = remember(tick) { missingPermissions(ctx, permissions) }
    val listener = remember(tick) { Listener.enabled(ctx) }
    // Back from system settings (notification access): show the new state.
    LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        tick++
        // Runtime permissions first, then the one toggle that lives in system settings.
        if (!Listener.enabled(ctx)) openListenerSettings(ctx) else if (!anythingMissing(ctx, permissions)) onDone()
    }
    val groups = permissions.groupBy(::group).toSortedMap()
    val done = missing.isEmpty() && listener

    Scaffold(
        bottomBar = {
            Surface(color = cs.surface) {
                Column(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = Dimens.screen, vertical = Dimens.md),
                    verticalArrangement = Arrangement.spacedBy(Dimens.sm),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    TextButton(onClick = onDone) { Text(stringResource(S.string.action_not_now), style = MaterialTheme.typography.titleMedium) }
                    Button(
                        onClick = {
                            when {
                                missing.isNotEmpty() -> ask.launch(missing.toTypedArray())
                                !listener -> openListenerSettings(ctx)
                                else -> onDone()
                            }
                        },
                        modifier = Modifier.widthIn(max = Dimens.maxContent).fillMaxWidth().height(Dimens.buttonHeight),
                    ) {
                        Text(stringResource(if (done) S.string.action_done else S.string.perm_allow_all), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = Dimens.maxContent).verticalScroll(rememberScrollState()).padding(Dimens.xl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Dimens.md),
            ) {
                Spacer(Modifier.height(Dimens.xl))
                ShapeIcon(Icons.Rounded.Security, size = Dimens.illustration, container = cs.primaryContainer, tint = cs.onPrimaryContainer)
                Text(stringResource(S.string.perm_title, computer), style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
                Text(stringResource(S.string.perm_body), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
                Spacer(Modifier.height(Dimens.sm))
                groups.filterKeys { it != Group.Notifications }.forEach { (g, perms) -> GroupRow(g, allowed = perms.none { it in missing }) }
                GroupRow(Group.Notifications, allowed = listener && groups[Group.Notifications].orEmpty().none { it in missing })
            }
        }
    }
}

@Composable
private fun GroupRow(g: Group, allowed: Boolean) {
    val cs = MaterialTheme.colorScheme
    val status = LocalStatusColors.current
    val state = stringResource(if (allowed) S.string.perm_allowed else S.string.perm_not_allowed)
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = cs.surfaceContainer,
        modifier = Modifier.fillMaxWidth().semantics { stateDescription = state },
    ) {
        Row(Modifier.padding(Dimens.lg), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.lg)) {
            ShapeIcon(g.icon, size = Dimens.iconContainer - Dimens.sm, container = cs.secondaryContainer, tint = cs.onSecondaryContainer)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.xxs)) {
                Text(stringResource(g.title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(g.detail), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                // Status is spelled out, never colour alone.
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.xs)) {
                    Icon(
                        if (allowed) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (allowed) status.success else cs.onSurfaceVariant,
                        modifier = Modifier.padding(top = Dimens.xxs),
                    )
                    Text(state, style = MaterialTheme.typography.labelLarge, color = if (allowed) status.success else cs.onSurfaceVariant)
                }
            }
        }
    }
}
