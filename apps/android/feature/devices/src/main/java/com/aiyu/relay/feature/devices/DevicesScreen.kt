package com.aiyu.relay.feature.devices

import com.aiyu.relay.core.designsystem.motion.SharedKeys
import com.aiyu.relay.core.designsystem.motion.relaySharedBounds
import com.aiyu.relay.core.designsystem.motion.relaySharedElement
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material.icons.rounded.NotificationsActive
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.component.StatusPill
import com.aiyu.relay.core.designsystem.component.StatusTone
import com.aiyu.relay.core.designsystem.component.relayMark
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.link.ACCESS_LOCAL_NETWORK_PERMISSION
import com.aiyu.relay.core.link.LOCAL_NETWORK_API
import com.aiyu.relay.core.model.ComputerView
import com.aiyu.relay.core.model.LinkState
import com.aiyu.relay.core.model.RefuseReason
import com.aiyu.relay.core.strings.R as S

/**
 * Your devices, the home screen (doc 08 §4). [banner] shows above the computers (the app passes the permissions fix-it card) and [chips] inside an online
 * computer's card (missing feature grants); both come from :feature:settings through :app, as features never
 * depend on each other.
 */
@Composable
fun DevicesScreen(
    onAdd: () -> Unit,
    onSettings: () -> Unit,
    onFiles: () -> Unit,
    onMedia: (String) -> Unit,
    onControl: (String) -> Unit,
    banner: @Composable () -> Unit = {},
    chips: @Composable () -> Unit = {},
    vm: DevicesViewModel = hiltViewModel(),
) {
    val computers by vm.computers.collectAsStateWithLifecycle()
    val enabled by vm.enabled.collectAsStateWithLifecycle()
    val phoneKey by vm.phoneFingerprint.collectAsStateWithLifecycle()
    val pinging by vm.pinging.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf<String?>(null) }
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    val ctx = LocalContext.current
    val list = computers.orEmpty()

    LaunchedEffect(vm) {
        vm.events.collect { ev ->
            val msg = when (ev) {
                is DeviceEvent.PingOk -> ctx.getString(S.string.device_ping_ok, ev.name, ev.rttMs)
                is DeviceEvent.PingFailed -> ctx.getString(S.string.device_ping_failed, ev.name)
                is DeviceEvent.IncomingPing -> ctx.getString(S.string.notif_ping_title, ev.name)
            }
            snackbar.showSnackbar(msg)
        }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.devices_title)) },
                actions = {
                    IconButton(onClick = onFiles) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = stringResource(S.string.files_open))
                    }
                    val settingsDesc = stringResource(S.string.action_settings)
                    IconButton(onClick = onSettings, modifier = Modifier.semantics { contentDescription = settingsDesc }) {
                        Icon(Icons.Rounded.Settings, contentDescription = null)
                    }
                },
                scrollBehavior = behavior,
            )
        },
        floatingActionButton = {
            if (list.isNotEmpty()) {
                val addDesc = stringResource(S.string.devices_add)
                ExtendedFloatingActionButton(
                    onClick = onAdd,
                    modifier = Modifier.relaySharedBounds(SharedKeys.ADD, MaterialTheme.shapes.large, scaleContent = true).semantics { contentDescription = addDesc },
                    icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                    text = { Text(addDesc) },
                )
            }
        },
    ) { pad ->
        if (computers != null && list.isEmpty()) {
            Empty(Modifier.padding(pad), onAdd)
            return@Scaffold
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Dimens.screen, end = Dimens.screen, top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + Dimens.fabClearance),
            verticalArrangement = Arrangement.spacedBy(Dimens.md),
        ) {
            item { ServiceRow(enabled, vm::setEnabled) }
            item(key = "banner") { Box(Modifier.animateItem()) { banner() } }
            items(list, key = { it.computer.id }) { c ->
                ComputerCard(
                    c = c,
                    serviceOn = enabled,
                    isPinging = c.computer.id in pinging,
                    modifier = Modifier.animateItem(),
                    onPing = { vm.ping(c.computer.id, c.computer.name) },
                    onMedia = { onMedia(c.computer.id) },
                    onControl = { onControl(c.computer.id) },
                    onClick = { open = c.computer.id },
                    chips = chips,
                )
            }
        }
    }

    val askLocalNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.onLocalNetworkPermissionResult()
    }
    list.firstOrNull { it.computer.id == open }?.let { c ->
        DetailSheet(
            c = c,
            serviceOn = enabled,
            isPinging = c.computer.id in pinging,
            computerKey = vm.computerFingerprint(c),
            phoneKey = phoneKey,
            onDismiss = { open = null },
            onPing = { vm.ping(c.computer.id, c.computer.name) },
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
        Row(Modifier.padding(horizontal = Dimens.xl, vertical = Dimens.lg), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.md)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.xxs)) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ComputerCard(
    c: ComputerView,
    serviceOn: Boolean,
    isPinging: Boolean,
    modifier: Modifier,
    onPing: () -> Unit,
    onMedia: () -> Unit,
    onControl: () -> Unit,
    onClick: () -> Unit,
    chips: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val online = serviceOn && c.state is LinkState.Online
    val spin by animateFloatAsState(if (serviceOn && c.state == LinkState.Connecting) 40f else 0f, MaterialTheme.motionScheme.slowSpatialSpec(), label = "spin")
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.largeIncreased,
        color = if (online) cs.surfaceContainer else cs.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier
                .padding(Dimens.lg)
                .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
            verticalArrangement = Arrangement.spacedBy(Dimens.md),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.md)) {
                ShapeIcon(
                    Icons.Rounded.Laptop,
                    container = if (online) cs.primaryContainer else cs.surfaceContainerHighest,
                    tint = if (online) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    rotation = spin,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.xxs)) {
                    Text(
                        c.computer.name,
                        style = MaterialTheme.typography.titleLargeEmphasized,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val sub = detail(c, serviceOn)
                    if (sub.isNotEmpty()) {
                        Text(sub, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Dimens.sm),
                verticalArrangement = Arrangement.spacedBy(Dimens.sm),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(stateWord(c.state, serviceOn), tone = stateTone(c.state, serviceOn))
                if (online) {
                    FilledTonalButton(onClick = onPing, enabled = !isPinging) {
                        Icon(Icons.Rounded.NotificationsActive, contentDescription = null, modifier = Modifier.size(Dimens.lg))
                        Spacer(Modifier.width(Dimens.sm))
                        Text(stringResource(if (isPinging) S.string.device_ping_sending else S.string.device_ping))
                    }
                    FilledTonalButton(onClick = onMedia) {
                        Icon(Icons.Rounded.MusicNote, contentDescription = null, modifier = Modifier.size(Dimens.lg))
                        Spacer(Modifier.width(Dimens.sm))
                        Text(stringResource(S.string.device_media))
                    }
                    FilledTonalButton(onClick = onControl) {
                        Icon(Icons.Rounded.SettingsRemote, contentDescription = null, modifier = Modifier.size(Dimens.lg))
                        Spacer(Modifier.width(Dimens.sm))
                        Text(stringResource(S.string.device_control))
                    }
                }
            }
            if (online) chips()
        }
    }
}

private fun stateTone(s: LinkState, serviceOn: Boolean): StatusTone = when {
    !serviceOn -> StatusTone.Offline
    s is LinkState.Online -> StatusTone.Connected
    s == LinkState.Connecting -> StatusTone.Connecting
    s == LinkState.Paused -> StatusTone.Paused
    s is LinkState.Refused && s.reason == RefuseReason.LocalNetwork -> StatusTone.Warning
    s is LinkState.Refused -> StatusTone.Error
    else -> StatusTone.Offline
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
    is LinkState.Online -> if (serviceOn) stringResource(S.string.os_wifi, prettyOs(s.os)) else lastSeen(c.computer.lastSeen)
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
        Column(
            Modifier
                .widthIn(max = Dimens.maxContent)
                .verticalScroll(rememberScrollState())
                .padding(Dimens.xxl),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ShapeIcon(painter = relayMark(), modifier = Modifier.relaySharedElement(SharedKeys.BRAND), size = Dimens.hero, container = cs.primaryContainer, tint = cs.primary)
            Spacer(Modifier.height(Dimens.xxl))
            Text(stringResource(S.string.devices_empty_title), style = MaterialTheme.typography.headlineMediumEmphasized, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Dimens.md))
            Text(stringResource(S.string.devices_empty_body), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Dimens.xxl))
            val addDesc = stringResource(S.string.devices_add)
            ExtendedFloatingActionButton(
                onClick = onAdd,
                modifier = Modifier.relaySharedBounds(SharedKeys.ADD, MaterialTheme.shapes.large, scaleContent = true).semantics { contentDescription = addDesc },
                icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                text = { Text(addDesc) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailSheet(
    c: ComputerView,
    serviceOn: Boolean,
    isPinging: Boolean,
    computerKey: String,
    phoneKey: String,
    onDismiss: () -> Unit,
    onPing: () -> Unit,
    onReconnect: () -> Unit,
    onAllowLocalNetwork: () -> Unit,
    onForget: () -> Unit,
) {
    var confirm by remember { mutableStateOf(false) }
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val online = serviceOn && c.state is LinkState.Online
    val needsLocalNetwork = c.state == LinkState.Refused(RefuseReason.LocalNetwork) && Build.VERSION.SDK_INT >= LOCAL_NETWORK_API
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = Dimens.xl)
                .padding(bottom = Dimens.xl),
            verticalArrangement = Arrangement.spacedBy(Dimens.md),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.lg)) {
                ShapeIcon(Icons.Rounded.Laptop)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.xxs)) {
                    Text(c.computer.name, style = MaterialTheme.typography.headlineSmallEmphasized)
                    Text(
                        stringResource(S.string.device_paired_on, DateUtils.formatDateTime(ctx, c.computer.pairedAt, DateUtils.FORMAT_SHOW_DATE)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
            if (online) {
                Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.padding(horizontal = Dimens.lg, vertical = Dimens.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Dimens.md),
                    ) {
                        Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null, tint = cs.primary)
                        Text(stringResource(S.string.devices_battery_sent), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                SelectionContainer {
                    Column(Modifier.padding(Dimens.lg), verticalArrangement = Arrangement.spacedBy(Dimens.md)) {
                        FingerprintRow(stringResource(S.string.device_fingerprint_label), computerKey)
                        FingerprintRow(stringResource(S.string.device_this_phone_label), phoneKey)
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Dimens.sm),
                verticalArrangement = Arrangement.spacedBy(Dimens.sm),
                modifier = Modifier.padding(top = Dimens.sm),
            ) {
                if (online) {
                    FilledTonalButton(onClick = onPing, enabled = !isPinging) {
                        Icon(Icons.Rounded.NotificationsActive, contentDescription = null, modifier = Modifier.size(Dimens.lg))
                        Spacer(Modifier.width(Dimens.sm))
                        Text(stringResource(if (isPinging) S.string.device_ping_sending else S.string.device_ping))
                    }
                } else if (needsLocalNetwork) {
                    FilledTonalButton(onClick = onAllowLocalNetwork) { Text(stringResource(S.string.action_allow_local_network)) }
                } else if (serviceOn) {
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

@Composable
private fun FingerprintRow(label: String, key: String) {
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.xxs)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            key,
            style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace, letterSpacing = 1.sp),
        )
    }
}
