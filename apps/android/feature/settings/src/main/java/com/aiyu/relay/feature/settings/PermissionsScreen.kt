package com.aiyu.relay.feature.settings

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.content.Context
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.link.ACCESS_LOCAL_NETWORK_PERMISSION
import com.aiyu.relay.core.link.LOCAL_NETWORK_API
import com.aiyu.relay.core.link.LinkManager
import com.aiyu.relay.core.link.hasLocalNetworkPermission
import com.aiyu.relay.core.listener.Listener
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import com.aiyu.relay.core.strings.R as S

internal data class PermissionSnapshot(
    val notifAccess: Boolean,
    val ignoringBattery: Boolean,
    val localNetworkGranted: Boolean,
    val callsBt: Boolean,
    val openApps: Boolean,
    val screenControl: Boolean,
    val showLocalNetwork: Boolean,
) {
    val totalCount: Int
        get() = if (showLocalNetwork) 6 else 5

    val grantedCount: Int
        get() = listOfNotNull(
            notifAccess,
            ignoringBattery,
            if (showLocalNetwork) localNetworkGranted else null,
            callsBt,
            openApps,
            screenControl,
        ).count { it }
}

internal fun readPermissionSnapshot(ctx: Context): PermissionSnapshot {
    val pm = ctx.getSystemService(PowerManager::class.java)
    val am = ctx.getSystemService(AccessibilityManager::class.java)
    // Screen control uses AccessibilityService; checked via AccessibilityManager so :feature:settings never depends on :feature:screen.
    val screenControl = am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        ?.any { it.resolveInfo?.serviceInfo?.packageName == ctx.packageName } == true
    val showLocalNetwork = Build.VERSION.SDK_INT >= LOCAL_NETWORK_API
    return PermissionSnapshot(
        notifAccess = Listener.enabled(ctx),
        ignoringBattery = pm?.isIgnoringBatteryOptimizations(ctx.packageName) ?: true,
        localNetworkGranted = !showLocalNetwork || ctx.hasLocalNetworkPermission(),
        callsBt = ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED,
        // Opening apps from the computer is a background activity start: "Display over other apps" allows it (D12).
        openApps = Settings.canDrawOverlays(ctx),
        screenControl = screenControl,
        showLocalNetwork = showLocalNetwork,
    )
}

@HiltViewModel
class PermissionsViewModel @Inject constructor(
    private val links: LinkManager,
) : ViewModel() {
    fun onLocalNetworkPermissionResult() = links.onLocalNetworkPermissionChanged()
}

@SuppressLint("BatteryLife")
@Composable
fun PermissionsScreen(
    onBack: () -> Unit,
    vm: PermissionsViewModel = hiltViewModel(),
) {
    val ctx = LocalContext.current
    var perms by remember { mutableStateOf(readPermissionSnapshot(ctx)) }

    // Phones paired before calls over Bluetooth landed never saw this permission on the post-pairing screen.
    val askCallsBt = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        perms = readPermissionSnapshot(ctx)
    }
    val askLocalNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        perms = readPermissionSnapshot(ctx)
        vm.onLocalNetworkPermissionResult()
    }

    LifecycleResumeEffect(ctx) {
        perms = readPermissionSnapshot(ctx)
        vm.onLocalNetworkPermissionResult()
        onPauseOrDispose {}
    }

    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.settings_permissions_title)) },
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
            Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimens.screen)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Dimens.xxs),
        ) {
            SettingsSection(stringResource(S.string.settings_permissions))
            SettingsRow(
                Icons.Rounded.Notifications,
                stringResource(S.string.settings_notif_access),
                stringResource(if (perms.notifAccess) S.string.settings_notif_access_on else S.string.settings_notif_access_off),
                first = true,
                // Opens the system page either way: it is also where access is turned off.
                modifier = Modifier.clickable {
                    val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, Listener.component(ctx).flattenToString())
                    runCatching { ctx.startActivity(detail) }
                },
            )
            SettingsRow(
                Icons.Rounded.BatterySaver,
                stringResource(S.string.settings_battery),
                stringResource(if (perms.ignoringBattery) S.string.settings_battery_on else S.string.settings_battery_off),
                modifier = if (perms.ignoringBattery) {
                    Modifier
                } else {
                    Modifier.clickable {
                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                        runCatching { ctx.startActivity(intent) }
                    }
                },
            )
            if (perms.showLocalNetwork) {
                SettingsRow(
                    Icons.Rounded.Wifi,
                    stringResource(S.string.settings_local_network),
                    stringResource(if (perms.localNetworkGranted) S.string.settings_local_network_on else S.string.settings_local_network_off),
                    modifier = if (perms.localNetworkGranted) {
                        Modifier
                    } else {
                        Modifier.clickable { askLocalNetwork.launch(ACCESS_LOCAL_NETWORK_PERMISSION) }
                    },
                )
            }
            SettingsRow(
                Icons.Rounded.Bluetooth,
                stringResource(S.string.settings_calls_bt),
                stringResource(if (perms.callsBt) S.string.settings_calls_bt_on else S.string.settings_calls_bt_off),
                modifier = if (perms.callsBt) Modifier else Modifier.clickable { askCallsBt.launch(Manifest.permission.BLUETOOTH_CONNECT) },
            )
            SettingsRow(
                Icons.Rounded.Apps,
                stringResource(S.string.settings_open_apps),
                stringResource(if (perms.openApps) S.string.settings_open_apps_on else S.string.settings_open_apps_off),
                modifier = Modifier.clickable {
                    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                    runCatching { ctx.startActivity(intent) }
                },
            )
            SettingsRow(
                Icons.Rounded.TouchApp,
                stringResource(S.string.settings_screen_control),
                stringResource(if (perms.screenControl) S.string.settings_screen_control_on else S.string.settings_screen_control_off),
                last = true,
                modifier = Modifier.clickable {
                    runCatching { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                },
            )
            Spacer(Modifier.height(Dimens.xl))
        }
    }
}
