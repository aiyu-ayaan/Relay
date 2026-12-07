package com.aiyu.relay.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aiyu.relay.core.data.NotifRulesRepository
import com.aiyu.relay.core.data.ThemeMode
import com.aiyu.relay.core.data.Vault
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.link.LinkManager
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
    val themeMode = vault.data.map { it?.themeMode ?: ThemeMode.System }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ThemeMode.System)
    val blockedNotifCount = notifRules.rules.map { it.blocked.size }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), notifRules.current().blocked.size)
    val phoneName = links.deviceName
    val phoneKey = MutableStateFlow("")

    init {
        viewModelScope.launch { phoneKey.value = links.phoneFingerprint() }
    }

    fun setDynamicColor(on: Boolean) = vault.update { it.copy(dynamicColor = on) }

    fun setThemeMode(mode: ThemeMode) = vault.update { it.copy(themeMode = mode) }
}

@Composable
fun SettingsScreen(
    version: String,
    onBack: () -> Unit,
    onNotifApps: () -> Unit = {},
    onPermissions: () -> Unit = {},
    vm: SettingsViewModel = hiltViewModel(),
) {
    val dynamic by vm.dynamicColor.collectAsStateWithLifecycle()
    val themeMode by vm.themeMode.collectAsStateWithLifecycle()
    val blockedNotifCount by vm.blockedNotifCount.collectAsStateWithLifecycle()
    val key by vm.phoneKey.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var perms by remember { mutableStateOf(readPermissionSnapshot(ctx)) }

    LifecycleResumeEffect(ctx) {
        perms = readPermissionSnapshot(ctx)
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
            Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Dimens.screen)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Dimens.xxs),
        ) {
            SettingsSection(stringResource(S.string.settings_appearance))
            ThemeModeCardRow(
                selected = themeMode,
                onSelect = vm::setThemeMode,
                first = true,
                last = false,
            )
            SettingsRow(
                Icons.Rounded.Palette,
                stringResource(S.string.settings_dynamic_color),
                stringResource(S.string.settings_dynamic_color_detail),
                first = false,
                last = true,
                modifier = Modifier.toggleable(value = dynamic, role = Role.Switch, onValueChange = vm::setDynamicColor),
            ) { Switch(checked = dynamic, onCheckedChange = null) }

            SettingsSection(stringResource(S.string.settings_notifications))
            SettingsRow(
                Icons.Rounded.Apps,
                stringResource(S.string.settings_notif_apps),
                if (blockedNotifCount == 0) {
                    stringResource(S.string.settings_notif_apps_all)
                } else {
                    pluralStringResource(S.plurals.settings_notif_apps_blocked, blockedNotifCount, blockedNotifCount)
                },
                first = true,
                last = true,
                modifier = Modifier.clickable(onClick = onNotifApps),
            ) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
            }

            SettingsSection(stringResource(S.string.settings_permissions_title))
            SettingsRow(
                Icons.Rounded.VerifiedUser,
                stringResource(S.string.settings_permissions_title),
                if (perms.grantedCount == perms.totalCount) {
                    stringResource(S.string.settings_permissions_summary_all)
                } else {
                    stringResource(S.string.settings_permissions_summary_partial, perms.grantedCount, perms.totalCount)
                },
                first = true,
                last = true,
                modifier = Modifier.clickable(onClick = onPermissions),
            ) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
            }

            SettingsSection(stringResource(S.string.settings_this_phone))
            SettingsRow(Icons.Rounded.Smartphone, vm.phoneName, stringResource(S.string.settings_phone_name), first = true)
            SettingsRow(Icons.Rounded.Key, key, stringResource(S.string.settings_phone_key), last = true, mono = true)

            SettingsSection(stringResource(S.string.settings_about))
            SettingsRow(Icons.Rounded.Info, stringResource(S.string.settings_version, version), stringResource(S.string.settings_license), first = true, last = true)
            Spacer(Modifier.height(Dimens.xl))
        }
    }
}

@Composable
private fun ThemeModeCardRow(
    selected: ThemeMode,
    onSelect: (ThemeMode) -> Unit,
    first: Boolean = false,
    last: Boolean = false,
) {
    val detail = when (selected) {
        ThemeMode.System -> stringResource(S.string.settings_theme_system_detail)
        ThemeMode.Light -> stringResource(S.string.settings_theme_light)
        ThemeMode.Dark -> stringResource(S.string.settings_theme_dark)
    }
    Surface(
        shape = groupedRowShape(first = first, last = last),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimens.lg, vertical = Dimens.md),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.lg),
            ) {
                ShapeIcon(
                    Icons.Rounded.Contrast,
                    size = Dimens.xxxl - Dimens.sm,
                    container = MaterialTheme.colorScheme.secondaryContainer,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Column {
                    Text(stringResource(S.string.settings_theme), style = MaterialTheme.typography.titleMedium)
                    Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(Dimens.md))
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                ThemeMode.entries.forEachIndexed { index, mode ->
                    val label = when (mode) {
                        ThemeMode.System -> stringResource(S.string.settings_theme_system)
                        ThemeMode.Light -> stringResource(S.string.settings_theme_light)
                        ThemeMode.Dark -> stringResource(S.string.settings_theme_dark)
                    }
                    SegmentedButton(
                        selected = selected == mode,
                        onClick = { onSelect(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = ThemeMode.entries.size),
                        label = { Text(label) },
                    )
                }
            }
        }
    }
}

internal fun groupedRowShape(first: Boolean, last: Boolean): RoundedCornerShape {
    val big = Dimens.xl
    val small = Dimens.xs
    return RoundedCornerShape(
        topStart = if (first) big else small,
        topEnd = if (first) big else small,
        bottomEnd = if (last) big else small,
        bottomStart = if (last) big else small,
    )
}

@Composable
internal fun SettingsSection(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmallEmphasized,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = Dimens.lg, top = Dimens.xl, bottom = Dimens.sm).semantics { heading() },
    )
}

/** Grouped row: large outer corners, small inner ones (doc 10 §3). */
@Composable
internal fun SettingsRow(
    icon: ImageVector,
    title: String,
    supporting: String,
    first: Boolean = false,
    last: Boolean = false,
    mono: Boolean = false,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Surface(
        shape = groupedRowShape(first = first, last = last),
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
