package com.aiyu.relay.feature.settings

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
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
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material.icons.rounded.PhotoCamera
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.aiyu.relay.core.designsystem.component.StatusPill
import com.aiyu.relay.core.designsystem.component.StatusTone
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.link.ACCESS_LOCAL_NETWORK_PERMISSION
import com.aiyu.relay.core.link.LOCAL_NETWORK_API
import com.aiyu.relay.core.link.LinkManager
import com.aiyu.relay.core.link.hasLocalNetworkPermission
import com.aiyu.relay.core.listener.Listener
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import com.aiyu.relay.core.strings.R as S

internal enum class PermissionId {
    NotifAccess,
    PostNotifications,
    Battery,
    LocalNetwork,
    PhoneAndCalls,
    Contacts,
    CallsBt,
    Photos,
    Camera,
    OpenApps,
    ScreenControl,
}

internal data class PermissionItem(
    val id: PermissionId,
    val icon: ImageVector,
    @param:StringRes val titleRes: Int,
    @param:StringRes val onDetailRes: Int,
    @param:StringRes val offDetailRes: Int,
    val granted: Boolean,
    val runtimePermissions: List<String> = emptyList(),
    val alwaysClickable: Boolean = false,
)

private fun Context.hasPermission(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

internal fun readPermissionSnapshot(ctx: Context): List<PermissionItem> {
    val pm = ctx.getSystemService(PowerManager::class.java)
    val am = ctx.getSystemService(AccessibilityManager::class.java)
    // Screen control uses AccessibilityService; checked via AccessibilityManager so :feature:settings never depends on :feature:screen.
    val screenControl = am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        ?.any { it.resolveInfo?.serviceInfo?.packageName == ctx.packageName } == true
    val phonePermissions = listOf(
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.READ_CALL_LOG,
        Manifest.permission.CALL_PHONE,
        Manifest.permission.ANSWER_PHONE_CALLS,
    )
    return buildList {
        add(
            PermissionItem(
                id = PermissionId.NotifAccess,
                icon = Icons.Rounded.NotificationsActive,
                titleRes = S.string.settings_notif_access,
                onDetailRes = S.string.settings_notif_access_on,
                offDetailRes = S.string.settings_notif_access_off,
                granted = Listener.enabled(ctx),
                alwaysClickable = true,
            ),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(
                PermissionItem(
                    id = PermissionId.PostNotifications,
                    icon = Icons.Rounded.Notifications,
                    titleRes = S.string.settings_post_notifications,
                    onDetailRes = S.string.settings_post_notifications_on,
                    offDetailRes = S.string.settings_post_notifications_off,
                    granted = ctx.hasPermission(Manifest.permission.POST_NOTIFICATIONS),
                    runtimePermissions = listOf(Manifest.permission.POST_NOTIFICATIONS),
                ),
            )
        }
        add(
            PermissionItem(
                id = PermissionId.Battery,
                icon = Icons.Rounded.BatterySaver,
                titleRes = S.string.settings_battery,
                onDetailRes = S.string.settings_battery_on,
                offDetailRes = S.string.settings_battery_off,
                granted = pm?.isIgnoringBatteryOptimizations(ctx.packageName) ?: true,
            ),
        )
        if (Build.VERSION.SDK_INT >= LOCAL_NETWORK_API) {
            add(
                PermissionItem(
                    id = PermissionId.LocalNetwork,
                    icon = Icons.Rounded.Wifi,
                    titleRes = S.string.settings_local_network,
                    onDetailRes = S.string.settings_local_network_on,
                    offDetailRes = S.string.settings_local_network_off,
                    granted = ctx.hasLocalNetworkPermission(),
                    runtimePermissions = listOf(ACCESS_LOCAL_NETWORK_PERMISSION),
                ),
            )
        }
        add(
            PermissionItem(
                id = PermissionId.PhoneAndCalls,
                icon = Icons.Rounded.Call,
                titleRes = S.string.settings_phone_calls,
                onDetailRes = S.string.settings_phone_calls_on,
                offDetailRes = S.string.settings_phone_calls_off,
                granted = phonePermissions.all(ctx::hasPermission),
                runtimePermissions = phonePermissions,
            ),
        )
        add(
            PermissionItem(
                id = PermissionId.Contacts,
                icon = Icons.Rounded.Contacts,
                titleRes = S.string.settings_contacts,
                onDetailRes = S.string.settings_contacts_on,
                offDetailRes = S.string.settings_contacts_off,
                granted = ctx.hasPermission(Manifest.permission.READ_CONTACTS),
                runtimePermissions = listOf(Manifest.permission.READ_CONTACTS),
            ),
        )
        add(
            PermissionItem(
                id = PermissionId.CallsBt,
                icon = Icons.Rounded.Bluetooth,
                titleRes = S.string.settings_calls_bt,
                onDetailRes = S.string.settings_calls_bt_on,
                offDetailRes = S.string.settings_calls_bt_off,
                granted = ctx.hasPermission(Manifest.permission.BLUETOOTH_CONNECT),
                runtimePermissions = listOf(Manifest.permission.BLUETOOTH_CONNECT),
            ),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val photosPermissions = buildList {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                }
            }
            val photosGranted = ctx.hasPermission(Manifest.permission.READ_MEDIA_IMAGES) ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                    ctx.hasPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
            add(
                PermissionItem(
                    id = PermissionId.Photos,
                    icon = Icons.Rounded.Photo,
                    titleRes = S.string.settings_photos,
                    onDetailRes = S.string.settings_photos_on,
                    offDetailRes = S.string.settings_photos_off,
                    granted = photosGranted,
                    runtimePermissions = photosPermissions,
                ),
            )
        }
        add(
            PermissionItem(
                id = PermissionId.Camera,
                icon = Icons.Rounded.PhotoCamera,
                titleRes = S.string.settings_camera,
                onDetailRes = S.string.settings_camera_on,
                offDetailRes = S.string.settings_camera_off,
                granted = ctx.hasPermission(Manifest.permission.CAMERA),
                runtimePermissions = listOf(Manifest.permission.CAMERA),
            ),
        )
        add(
            PermissionItem(
                id = PermissionId.OpenApps,
                icon = Icons.Rounded.Apps,
                titleRes = S.string.settings_open_apps,
                onDetailRes = S.string.settings_open_apps_on,
                offDetailRes = S.string.settings_open_apps_off,
                granted = Settings.canDrawOverlays(ctx),
                alwaysClickable = true,
            ),
        )
        add(
            PermissionItem(
                id = PermissionId.ScreenControl,
                icon = Icons.Rounded.TouchApp,
                titleRes = S.string.settings_screen_control,
                onDetailRes = S.string.settings_screen_control_on,
                offDetailRes = S.string.settings_screen_control_off,
                granted = screenControl,
                alwaysClickable = true,
            ),
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun openAppInfoSettings(ctx: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${ctx.packageName}".toUri())
    runCatching { ctx.startActivity(intent) }
}

private fun openSpecialPermission(ctx: Context, id: PermissionId) {
    when (id) {
        PermissionId.NotifAccess -> {
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, Listener.component(ctx).flattenToString())
            runCatching { ctx.startActivity(detail) }.onFailure {
                runCatching { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            }
        }
        PermissionId.Battery -> {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${ctx.packageName}".toUri())
            runCatching { ctx.startActivity(intent) }
        }
        PermissionId.OpenApps -> {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${ctx.packageName}".toUri())
            runCatching { ctx.startActivity(intent) }
        }
        PermissionId.ScreenControl -> {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        else -> Unit
    }
}

@HiltViewModel
class PermissionsViewModel @Inject constructor(
    private val links: LinkManager,
) : ViewModel() {
    fun onLocalNetworkPermissionResult() = links.onLocalNetworkPermissionChanged()
}

/**
 * Asks for one item's grant: runtime permissions through the system dialog, special ones on their Settings page.
 * When Android answers a runtime ask at once (denied for good) it opens App info instead, so a tap never does nothing.
 */
@Composable
internal fun rememberPermissionRequester(vm: PermissionsViewModel, onResult: () -> Unit): (PermissionItem) -> Unit {
    val ctx = LocalContext.current
    var pendingItem by remember { mutableStateOf<PermissionItem?>(null) }
    var pendingLaunchAt by remember { mutableLongStateOf(0L) }
    val askRuntime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val item = pendingItem
        pendingItem = null
        onResult()
        if (item?.id == PermissionId.LocalNetwork) {
            vm.onLocalNetworkPermissionResult()
        }
        val elapsed = SystemClock.elapsedRealtime() - pendingLaunchAt
        val stillMissing = item != null && item.runtimePermissions.any { !ctx.hasPermission(it) } &&
            !(item.id == PermissionId.Photos && item.runtimePermissions.any(ctx::hasPermission))
        val activity = ctx.findActivity()
        val canAskAgain = activity != null && result.keys.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
        // If Android suppressed the prompt immediately (permanently denied), send the user to App Info permissions.
        if (stillMissing && elapsed < 250L && !canAskAgain) {
            openAppInfoSettings(ctx)
        }
    }
    return { item ->
        if (item.runtimePermissions.isNotEmpty()) {
            val toRequest = if (item.id == PermissionId.Photos) {
                item.runtimePermissions
            } else {
                item.runtimePermissions.filterNot(ctx::hasPermission)
            }
            if (toRequest.isNotEmpty()) {
                pendingItem = item
                pendingLaunchAt = SystemClock.elapsedRealtime()
                askRuntime.launch(toRequest.toTypedArray())
            }
        } else {
            openSpecialPermission(ctx, item.id)
        }
    }
}

@SuppressLint("BatteryLife")
@Composable
fun PermissionsScreen(
    onBack: () -> Unit,
    vm: PermissionsViewModel = hiltViewModel(),
) {
    val ctx = LocalContext.current
    var perms by remember { mutableStateOf(readPermissionSnapshot(ctx)) }
    val request = rememberPermissionRequester(vm) { perms = readPermissionSnapshot(ctx) }

    LifecycleResumeEffect(ctx) {
        perms = readPermissionSnapshot(ctx)
        vm.onLocalNetworkPermissionResult()
        onPauseOrDispose {}
    }

    val missing = remember(perms) { perms.filter { !it.granted } }
    val allowed = remember(perms) { perms.filter { it.granted } }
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
            val onItemClick = request

            if (missing.isNotEmpty()) {
                SettingsSection(stringResource(S.string.settings_permissions_needs_attention))
                missing.forEachIndexed { index, item ->
                    PermissionRow(
                        item = item,
                        first = index == 0,
                        last = index == missing.lastIndex,
                        onClick = { onItemClick(item) },
                    )
                }
            }

            if (allowed.isNotEmpty()) {
                SettingsSection(stringResource(S.string.settings_permissions_allowed_section))
                allowed.forEachIndexed { index, item ->
                    PermissionRow(
                        item = item,
                        first = index == 0,
                        last = index == allowed.lastIndex,
                        onClick = if (item.alwaysClickable) ({ onItemClick(item) }) else null,
                    )
                }
            }

            Spacer(Modifier.height(Dimens.xl))
        }
    }
}

@Composable
private fun PermissionRow(
    item: PermissionItem,
    first: Boolean,
    last: Boolean,
    onClick: (() -> Unit)?,
) {
    SettingsRow(
        icon = item.icon,
        title = stringResource(item.titleRes),
        supporting = stringResource(if (item.granted) item.onDetailRes else item.offDetailRes),
        first = first,
        last = last,
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    ) {
        StatusPill(
            text = stringResource(if (item.granted) S.string.perm_allowed else S.string.perm_missing),
            tone = if (item.granted) StatusTone.Connected else StatusTone.Warning,
        )
    }
}
