package com.aiyu.relay.feature.onboarding

import com.aiyu.relay.core.designsystem.motion.SharedKeys
import com.aiyu.relay.core.designsystem.motion.relaySharedBounds
import com.aiyu.relay.core.designsystem.motion.relaySharedElement
import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.component.relayMark
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.designsystem.theme.LocalStatusColors
import com.aiyu.relay.core.link.ACCESS_LOCAL_NETWORK_PERMISSION
import com.aiyu.relay.core.link.LOCAL_NETWORK_API
import com.aiyu.relay.core.strings.R as S

/**
 * First run: what Relay does, battery optimization exemption, then runtime permissions
 * for the always-on service (doc 08 §1, §3).
 * *verify* (S7): requests `ACCESS_LOCAL_NETWORK` on Android 17 (API 37+) alongside `POST_NOTIFICATIONS`.
 */
@SuppressLint("BatteryLife")
@Composable
fun OnboardingScreen(onDone: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val pm = remember(ctx) { ctx.getSystemService(PowerManager::class.java) }
    var ignoringBattery by remember { mutableStateOf(pm?.isIgnoringBatteryOptimizations(ctx.packageName) ?: true) }
    LifecycleResumeEffect(ctx) {
        ignoringBattery = pm?.isIgnoringBatteryOptimizations(ctx.packageName) ?: true
        onPauseOrDispose {}
    }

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

    Scaffold(
        bottomBar = {
            Surface(color = cs.surface) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = Dimens.screen, vertical = Dimens.md),
                    contentAlignment = Alignment.Center,
                ) {
                    Button(
                        onClick = { if (permissions.isEmpty()) onDone() else ask.launch(permissions.toTypedArray()) },
                        modifier = Modifier
                            .relaySharedBounds(SharedKeys.ADD, MaterialTheme.shapes.extraLarge, scaleContent = true)
                            .widthIn(max = Dimens.maxContent)
                            .fillMaxWidth()
                            .height(Dimens.buttonHeight),
                    ) {
                        Text(stringResource(S.string.onboarding_start), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad).statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = Dimens.maxContent)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Dimens.xl, vertical = Dimens.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(Dimens.lg))
                ShapeIcon(painter = relayMark(), modifier = Modifier.relaySharedElement(SharedKeys.BRAND), size = Dimens.hero, container = cs.primaryContainer, tint = cs.primary)
                Spacer(Modifier.height(Dimens.xl))
                Text(
                    stringResource(S.string.onboarding_title),
                    style = MaterialTheme.typography.displaySmallEmphasized,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(Dimens.md))
                Text(
                    stringResource(S.string.onboarding_body),
                    style = MaterialTheme.typography.bodyLarge,
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(Dimens.xl))
                Column(verticalArrangement = Arrangement.spacedBy(Dimens.sm)) {
                    Point(Icons.Rounded.Call, stringResource(S.string.onboarding_point_calls), cs.tertiaryContainer, cs.onTertiaryContainer)
                    Point(Icons.Rounded.SyncAlt, stringResource(S.string.onboarding_point_files), cs.secondaryContainer, cs.onSecondaryContainer)
                    Point(Icons.Rounded.Lock, stringResource(S.string.onboarding_point_private), cs.primaryContainer, cs.onPrimaryContainer)
                }
                Spacer(Modifier.height(Dimens.lg))
                BatteryExemptionCard(
                    granted = ignoringBattery,
                    onAllow = {
                        val intent = Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${ctx.packageName}"),
                        )
                        runCatching { ctx.startActivity(intent) }
                    },
                )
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
                Spacer(Modifier.height(Dimens.md))
            }
        }
    }
}

@Composable
private fun Point(icon: ImageVector, text: String, container: Color, tint: Color) {
    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(Dimens.lg), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.lg)) {
            ShapeIcon(icon, size = Dimens.xxxl - Dimens.sm, container = container, tint = tint)
            Text(text, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun BatteryExemptionCard(granted: Boolean, onAllow: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val status = LocalStatusColors.current
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(Dimens.lg), verticalArrangement = Arrangement.spacedBy(Dimens.md)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.lg)) {
                ShapeIcon(
                    if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.BatterySaver,
                    size = Dimens.xxxl - Dimens.sm,
                    container = if (granted) status.successContainer else cs.secondaryContainer,
                    tint = if (granted) status.onSuccessContainer else cs.onSecondaryContainer,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.xxs)) {
                    Text(stringResource(S.string.onboarding_battery_title), style = MaterialTheme.typography.titleMediumEmphasized)
                    Text(stringResource(S.string.onboarding_battery_body), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                }
            }
            if (granted) {
                Row(
                    modifier = Modifier.align(Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = status.success, modifier = Modifier.size(Dimens.lg))
                    Spacer(Modifier.width(Dimens.xs))
                    Text(stringResource(S.string.onboarding_battery_done), style = MaterialTheme.typography.labelLarge, color = status.success)
                }
            } else {
                FilledTonalButton(onClick = onAllow, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(S.string.onboarding_battery_allow))
                }
            }
        }
    }
}
