package com.aiyu.relay.feature.settings

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.aiyu.relay.core.listener.Listener
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aiyu.relay.core.data.NotifRulesRepository
import com.aiyu.relay.core.data.Vault
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.link.ACCESS_LOCAL_NETWORK_PERMISSION
import com.aiyu.relay.core.link.LOCAL_NETWORK_API
import com.aiyu.relay.core.link.LinkManager
import com.aiyu.relay.core.link.hasLocalNetworkPermission
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.aiyu.relay.core.strings.R as S

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val vault: Vault,
    private val links: LinkManager,
    private val notifRules: NotifRulesRepository,
) : ViewModel() {
    val dynamicColor = vault.data.map { it?.dynamicColor ?: false }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val blockedNotifCount = notifRules.rules.map { it.blocked.size }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), notifRules.current().blocked.size)
    val phoneName = links.deviceName
    val phoneKey = MutableStateFlow("")

    init {
        viewModelScope.launch { phoneKey.value = links.phoneFingerprint() }
    }

    fun setDynamicColor(on: Boolean) = vault.update { it.copy(dynamicColor = on) }

    fun onLocalNetworkPermissionResult() = links.onLocalNetworkPermissionChanged()
}

@SuppressLint("BatteryLife")
@Composable
fun SettingsScreen(
    version: String,
    onBack: () -> Unit,
    onNotifApps: () -> Unit = {},
    vm: SettingsViewModel = hiltViewModel(),
) {
    val dynamic by vm.dynamicColor.collectAsStateWithLifecycle()
    val blockedNotifCount by vm.blockedNotifCount.collectAsStateWithLifecycle()
    val key by vm.phoneKey.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val pm = remember(ctx) { ctx.getSystemService(PowerManager::class.java) }
    var ignoringBattery by remember { mutableStateOf(pm?.isIgnoringBatteryOptimizations(ctx.packageName) ?: true) }
    var localNetworkGranted by remember { mutableStateOf(ctx.hasLocalNetworkPermission()) }
    var notifAccess by remember { mutableStateOf(Listener.enabled(ctx)) }
    val btGranted = { ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED }
    var callsBt by remember { mutableStateOf(btGranted()) }
    // Opening apps from the computer is a background activity start: "Display over other apps" allows it (D12).
    var openApps by remember { mutableStateOf(Settings.canDrawOverlays(ctx)) }
    // Screen control uses AccessibilityService; checked via AccessibilityManager so :feature:settings never depends on :feature:screen.
    val am = remember(ctx) { ctx.getSystemService(AccessibilityManager::class.java) }
    val controlEnabled = {
        am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            ?.any { it.resolveInfo?.serviceInfo?.packageName == ctx.packageName } == true
    }
    var screenControl by remember { mutableStateOf(controlEnabled()) }
    // Phones paired before calls over Bluetooth landed never saw this permission on the post-pairing screen.
    val askCallsBt = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { callsBt = btGranted() }
    val showLocalNetwork = Build.VERSION.SDK_INT >= LOCAL_NETWORK_API

    val askLocalNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        localNetworkGranted = ctx.hasLocalNetworkPermission()
        vm.onLocalNetworkPermissionResult()
    }
    LifecycleResumeEffect(ctx) {
        ignoringBattery = pm?.isIgnoringBatteryOptimizations(ctx.packageName) ?: true
        localNetworkGranted = ctx.hasLocalNetworkPermission()
        notifAccess = Listener.enabled(ctx)
        callsBt = btGranted()
        openApps = Settings.canDrawOverlays(ctx)
        screenControl = controlEnabled()
        vm.onLocalNetworkPermissionResult()
        onPauseOrDispose {}
    }

    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.settings_title)) },
                navigationIcon = {
                    val backDesc = stringResource(S.string.action_back)
                    IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = backDesc }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    }
                },
                scrollBehavior = behavior,
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = Dimens.screen).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Dimens.xxs),
        ) {
            Section(stringResource(S.string.settings_appearance))
            Row(
                Icons.Rounded.Palette,
                stringResource(S.string.settings_dynamic_color),
                stringResource(S.string.settings_dynamic_color_detail),
                first = true,
                last = true,
                modifier = Modifier.toggleable(value = dynamic, role = Role.Switch, onValueChange = vm::setDynamicColor),
            ) { Switch(checked = dynamic, onCheckedChange = null) }

            Section(stringResource(S.string.settings_permissions))
            Row(
                Icons.Rounded.Notifications,
                stringResource(S.string.settings_notif_access),
                stringResource(if (notifAccess) S.string.settings_notif_access_on else S.string.settings_notif_access_off),
                first = true,
                // Opens the system page either way: it is also where access is turned off.
                modifier = Modifier.clickable {
                    val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, Listener.component(ctx).flattenToString())
                    runCatching { ctx.startActivity(detail) }
                },
            )
            Row(
                Icons.Rounded.Apps,
                stringResource(S.string.settings_notif_apps),
                if (blockedNotifCount == 0) {
                    stringResource(S.string.settings_notif_apps_all)
                } else {
                    pluralStringResource(S.plurals.settings_notif_apps_blocked, blockedNotifCount, blockedNotifCount)
                },
                modifier = Modifier.clickable(onClick = onNotifApps),
            ) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
            }
            Row(
                Icons.Rounded.BatterySaver,
                stringResource(S.string.settings_battery),
                stringResource(if (ignoringBattery) S.string.settings_battery_on else S.string.settings_battery_off),
                modifier = if (ignoringBattery) {
                    Modifier
                } else {
                    Modifier.clickable {
                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                        runCatching { ctx.startActivity(intent) }
                    }
                },
            )
            if (showLocalNetwork) {
                Row(
                    Icons.Rounded.Wifi,
                    stringResource(S.string.settings_local_network),
                    stringResource(if (localNetworkGranted) S.string.settings_local_network_on else S.string.settings_local_network_off),
                    modifier = if (localNetworkGranted) {
                        Modifier
                    } else {
                        Modifier.clickable { askLocalNetwork.launch(ACCESS_LOCAL_NETWORK_PERMISSION) }
                    },
                )
            }
            Row(
                Icons.Rounded.Bluetooth,
                stringResource(S.string.settings_calls_bt),
                stringResource(if (callsBt) S.string.settings_calls_bt_on else S.string.settings_calls_bt_off),
                modifier = if (callsBt) Modifier else Modifier.clickable { askCallsBt.launch(Manifest.permission.BLUETOOTH_CONNECT) },
            )
            Row(
                Icons.Rounded.Apps,
                stringResource(S.string.settings_open_apps),
                stringResource(if (openApps) S.string.settings_open_apps_on else S.string.settings_open_apps_off),
                modifier = Modifier.clickable {
                    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                    runCatching { ctx.startActivity(intent) }
                },
            )
            Row(
                Icons.Rounded.TouchApp,
                stringResource(S.string.settings_screen_control),
                stringResource(if (screenControl) S.string.settings_screen_control_on else S.string.settings_screen_control_off),
                last = true,
                modifier = Modifier.clickable {
                    runCatching { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                },
            )

            Section(stringResource(S.string.settings_this_phone))
            Row(Icons.Rounded.Smartphone, vm.phoneName, stringResource(S.string.settings_phone_name), first = true)
            Row(Icons.Rounded.Key, key, stringResource(S.string.settings_phone_key), last = true, mono = true)

            Section(stringResource(S.string.settings_about))
            Row(Icons.Rounded.Info, stringResource(S.string.settings_version, version), stringResource(S.string.settings_license), first = true, last = true)
            Spacer(Modifier.height(Dimens.xl))
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmallEmphasized,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = Dimens.lg, top = Dimens.xl, bottom = Dimens.sm).semantics { heading() },
    )
}

/** Grouped row: large outer corners, small inner ones (doc 10 §3). */
@Composable
private fun Row(
    icon: ImageVector,
    title: String,
    supporting: String,
    first: Boolean = false,
    last: Boolean = false,
    mono: Boolean = false,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val big = Dimens.xl
    val small = Dimens.xs
    Surface(
        shape = RoundedCornerShape(if (first) big else small, if (first) big else small, if (last) big else small, if (last) big else small),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier,
    ) {
        ListItem(
            headlineContent = { Text(title, style = if (mono) MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace) else MaterialTheme.typography.titleMedium) },
            supportingContent = { Text(supporting) },
            leadingContent = {
                ShapeIcon(icon, size = Dimens.xxxl - Dimens.sm, container = MaterialTheme.colorScheme.secondaryContainer, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            },
            trailingContent = trailing,
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        )
    }
}
