package com.aiyu.relay.feature.onboarding

import android.Manifest
import android.os.Build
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.component.relayMark
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.link.ACCESS_LOCAL_NETWORK_PERMISSION
import com.aiyu.relay.core.link.LOCAL_NETWORK_API
import com.aiyu.relay.core.strings.R as S

/**
 * First run: what Relay does, then runtime permissions for the always-on service (doc 08 §3).
 * *verify* (S7): requests `ACCESS_LOCAL_NETWORK` on Android 17 (API 37+) alongside `POST_NOTIFICATIONS`.
 */
@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val permissions = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
        // *verify* (S7): Android 17 (API 37) gates local network discovery and LAN sockets behind ACCESS_LOCAL_NETWORK.
        if (Build.VERSION.SDK_INT >= LOCAL_NETWORK_API) {
            add(ACCESS_LOCAL_NETWORK_PERMISSION)
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onDone() }
    Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Column(
            Modifier.align(Alignment.TopCenter).widthIn(max = Dimens.maxContent).verticalScroll(rememberScrollState()).padding(Dimens.xl).padding(bottom = 96.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(Dimens.xxl))
            ShapeIcon(painter = relayMark(), size = Dimens.hero, container = cs.primaryContainer, tint = cs.primary)
            Spacer(Modifier.height(Dimens.xxl))
            Text(stringResource(S.string.onboarding_title), style = MaterialTheme.typography.displaySmallEmphasized, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Dimens.md))
            Text(stringResource(S.string.onboarding_body), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Dimens.xxl))
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.sm)) {
                Point(Icons.Rounded.Call, stringResource(S.string.onboarding_point_calls), cs.tertiaryContainer, cs.onTertiaryContainer)
                Point(Icons.Rounded.SyncAlt, stringResource(S.string.onboarding_point_files), cs.secondaryContainer, cs.onSecondaryContainer)
                Point(Icons.Rounded.Lock, stringResource(S.string.onboarding_point_private), cs.primaryContainer, cs.onPrimaryContainer)
            }
            if (permissions.isNotEmpty()) {
                Spacer(Modifier.height(Dimens.lg))
                Text(
                    stringResource(
                        if (Build.VERSION.SDK_INT >= LOCAL_NETWORK_API) S.string.onboarding_permissions_reason
                        else S.string.onboarding_notifications_reason,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
        Button(
            onClick = { if (permissions.isEmpty()) onDone() else ask.launch(permissions.toTypedArray()) },
            modifier = Modifier.align(Alignment.BottomCenter).padding(Dimens.screen).fillMaxWidth().height(56.dp),
        ) { Text(stringResource(S.string.onboarding_start), style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
private fun Point(icon: ImageVector, text: String, container: androidx.compose.ui.graphics.Color, tint: androidx.compose.ui.graphics.Color) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(Dimens.lg), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.lg)) {
            ShapeIcon(icon, size = Dimens.xxxl - Dimens.sm, container = container, tint = tint)
            Text(text, style = MaterialTheme.typography.titleMedium)
        }
    }
}
