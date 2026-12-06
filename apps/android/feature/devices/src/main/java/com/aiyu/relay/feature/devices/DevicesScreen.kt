package com.aiyu.relay.feature.devices

import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.selection.toggleable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.component.StatusPill
import com.aiyu.relay.core.designsystem.component.relayMark
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.link.ACCESS_LOCAL_NETWORK_PERMISSION
import com.aiyu.relay.core.link.LOCAL_NETWORK_API
import com.aiyu.relay.core.model.ComputerView
import com.aiyu.relay.core.model.LinkState
import com.aiyu.relay.core.model.RefuseReason
import com.aiyu.relay.core.strings.R as S

/** Your devices, the home screen (doc 08 §4). */
@Composable
fun DevicesScreen(onAdd: () -> Unit, onSettings: () -> Unit, vm: DevicesViewModel = hiltViewModel()) {
    val computers by vm.computers.collectAsStateWithLifecycle()
    val enabled by vm.enabled.collectAsStateWithLifecycle()
    val phoneKey by vm.phoneFingerprint.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf<String?>(null) }
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val list = computers.orEmpty()

    Scaffold(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.devices_title)) },
                actions = { IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, stringResource(S.string.action_settings)) } },
                scrollBehavior = behavior,
            )
        },
        floatingActionButton = {
            if (list.isNotEmpty()) {
                ExtendedFloatingActionButton(onClick = onAdd, icon = { Icon(Icons.Rounded.Add, null) }, text = { Text(stringResource(S.string.devices_add)) })
            }
        },
    ) { pad ->
        if (computers != null && list.isEmpty()) {
            Empty(Modifier.padding(pad), onAdd)
            return@Scaffold
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Dimens.screen, end = Dimens.screen, top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + 96.dp),
            verticalArrangement = Arrangement.spacedBy(Dimens.md),
        ) {
            item { ServiceRow(enabled, vm::setEnabled) }
            items(list, key = { it.computer.id }) { c ->
                ComputerCard(c, enabled, Modifier.animateItem()) { open = c.computer.id }
            }
        }
    }

    val askLocalNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.onLocalNetworkPermissionResult()
    }
    list.firstOrNull { it.computer.id == open }?.let { c ->
        DetailSheet(
            c,
            vm.computerFingerprint(c),
            phoneKey,
            onDismiss = { open = null },
            onReconnect = { vm.reconnect(c.computer.id) },
            onAllowLocalNetwork = { askLocalNetwork.launch(ACCESS_LOCAL_NETWORK_PERMISSION) },
            onForget = {
                vm.forget(c.computer.id)
                open = null
            },
        )
    }
}

@Composable
private fun ServiceRow(on: Boolean, onChange: (Boolean) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = if (on) cs.primaryContainer else cs.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth().toggleable(value = on, role = Role.Switch, onValueChange = onChange),
    ) {
        Row(Modifier.padding(horizontal = Dimens.xl, vertical = Dimens.lg), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(if (on) S.string.devices_service_on else S.string.devices_service_off),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    color = if (on) cs.onPrimaryContainer else cs.onSurface,
                )
                Text(
                    stringResource(if (on) S.string.devices_service_on_detail else S.string.devices_service_off_detail),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (on) cs.onPrimaryContainer else cs.onSurfaceVariant,
                )
            }
            Switch(checked = on, onCheckedChange = null)
        }
    }
}

@Composable
private fun ComputerCard(c: ComputerView, serviceOn: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val online = c.state is LinkState.Online
    val spin by animateFloatAsState(if (c.state == LinkState.Connecting) 40f else 0f, MaterialTheme.motionScheme.slowSpatialSpec(), label = "spin")
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.extraLarge,
        color = if (online) cs.surfaceContainer else cs.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(Dimens.xl).animateContentSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.lg)) {
            ShapeIcon(
                Icons.Rounded.Laptop,
                container = if (online) cs.primaryContainer else cs.surfaceContainerHighest,
                tint = if (online) cs.onPrimaryContainer else cs.onSurfaceVariant,
                rotation = spin,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.xs)) {
                Text(c.computer.name, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detail(c, serviceOn), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            }
            StatusPill(stateWord(c.state, serviceOn), positive = online)
        }
    }
}

@Composable
private fun stateWord(s: LinkState, serviceOn: Boolean): String = stringResource(
    when {
        !serviceOn -> S.string.state_offline
        s is LinkState.Online -> S.string.state_connected
        s == LinkState.Connecting -> S.string.state_connecting
        s == LinkState.Paused -> S.string.state_paused
        s is LinkState.Refused && s.reason == RefuseReason.LocalNetwork -> S.string.state_local_network
        s is LinkState.Refused -> S.string.state_refused
        else -> S.string.state_offline
    },
)

@Composable
private fun detail(c: ComputerView, serviceOn: Boolean): String = when (val s = c.state) {
    is LinkState.Online -> stringResource(S.string.os_wifi, prettyOs(s.os))
    LinkState.Paused -> stringResource(S.string.state_paused_detail)
    is LinkState.Refused -> stringResource(
        when (s.reason) {
            RefuseReason.Version -> S.string.state_version_detail
            RefuseReason.LocalNetwork -> S.string.state_local_network_detail
            RefuseReason.Forgotten -> S.string.state_forgotten_detail
        },
    )
    LinkState.Connecting -> stringResource(S.string.state_connecting_detail)
    LinkState.Offline -> lastSeen(c.computer.lastSeen).takeIf { serviceOn || c.computer.lastSeen > 0 } ?: ""
}

@Composable
private fun lastSeen(at: Long): String {
    if (at <= 0) return stringResource(S.string.state_connecting_detail)
    val min = ((System.currentTimeMillis() - at) / 60_000).coerceAtLeast(0).toInt()
    return when {
        min < 1 -> stringResource(S.string.state_seen_now)
        min < 60 -> pluralStringResource(S.plurals.state_last_seen_minutes, min, min)
        min < 1440 -> pluralStringResource(S.plurals.state_last_seen_hours, min / 60, min / 60)
        else -> pluralStringResource(S.plurals.state_last_seen_days, min / 1440, min / 1440)
    }
}

/** `linux` → `Linux`: an OS name, a proper noun, not prose. */
private fun prettyOs(os: String) = when (os.substringBefore('-').lowercase()) {
    "linux" -> "Linux"
    "windows" -> "Windows"
    "macos" -> "macOS"
    else -> os.replaceFirstChar { it.uppercase() }.ifEmpty { "Linux" }
}

@Composable
private fun Empty(modifier: Modifier, onAdd: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = Dimens.maxContent).padding(Dimens.xxl), horizontalAlignment = Alignment.CenterHorizontally) {
            ShapeIcon(painter = relayMark(), size = Dimens.hero, container = cs.primaryContainer, tint = cs.primary)
            Spacer(Modifier.height(Dimens.xxl))
            Text(stringResource(S.string.devices_empty_title), style = MaterialTheme.typography.headlineMediumEmphasized, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Dimens.md))
            Text(stringResource(S.string.devices_empty_body), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Dimens.xxl))
            ExtendedFloatingActionButton(onClick = onAdd, icon = { Icon(Icons.Rounded.Add, null) }, text = { Text(stringResource(S.string.devices_add)) })
        }
    }
}

@Composable
private fun DetailSheet(
    c: ComputerView,
    computerKey: String,
    phoneKey: String,
    onDismiss: () -> Unit,
    onReconnect: () -> Unit,
    onAllowLocalNetwork: () -> Unit,
    onForget: () -> Unit,
) {
    var confirm by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val needsLocalNetwork = c.state == LinkState.Refused(RefuseReason.LocalNetwork) && Build.VERSION.SDK_INT >= LOCAL_NETWORK_API
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = Dimens.xl).padding(bottom = Dimens.xl), verticalArrangement = Arrangement.spacedBy(Dimens.md)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.lg)) {
                ShapeIcon(Icons.Rounded.Laptop)
                Column(Modifier.weight(1f)) {
                    Text(c.computer.name, style = MaterialTheme.typography.headlineSmallEmphasized)
                    Text(
                        stringResource(S.string.device_paired_on, DateUtils.formatDateTime(ctx, c.computer.pairedAt, DateUtils.FORMAT_SHOW_DATE)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(Dimens.xs)) {
                    Text(stringResource(S.string.device_fingerprint, computerKey), style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace))
                    Text(stringResource(S.string.device_this_phone, phoneKey), style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.sm), modifier = Modifier.padding(top = Dimens.sm)) {
                if (needsLocalNetwork) {
                    FilledTonalButton(onClick = onAllowLocalNetwork) { Text(stringResource(S.string.action_allow_local_network)) }
                } else if (c.state !is LinkState.Online) {
                    FilledTonalButton(onClick = onReconnect) { Text(stringResource(S.string.device_reconnect)) }
                }
                OutlinedButton(onClick = { confirm = true }) { Text(stringResource(S.string.device_forget), color = cs.error) }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(S.string.device_forget_confirm_title, c.computer.name)) },
            text = { Text(stringResource(S.string.device_forget_confirm_body)) },
            confirmButton = { TextButton(onClick = onForget) { Text(stringResource(S.string.device_forget_action), color = cs.error) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(S.string.action_cancel)) } },
        )
    }
}
