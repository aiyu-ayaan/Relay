package com.aiyu.relay.feature.settings

import android.os.Build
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aiyu.relay.core.data.ThemeMode
import com.aiyu.relay.core.designsystem.component.groupedRowShape
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.strings.R as S

@Composable
fun ThemeScreen(
    onBack: () -> Unit,
    vm: SettingsViewModel = hiltViewModel(),
) {
    val dynamic by vm.dynamicColor.collectAsStateWithLifecycle()
    val themeMode by vm.themeMode.collectAsStateWithLifecycle()
    val supportsDynamic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.settings_theme)) },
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
                last = !supportsDynamic,
            )
            if (supportsDynamic) {
                SettingsRow(
                    Icons.Rounded.Palette,
                    stringResource(S.string.settings_dynamic_color),
                    stringResource(S.string.settings_dynamic_color_detail),
                    first = false,
                    last = true,
                    modifier = Modifier.toggleable(value = dynamic, role = Role.Switch, onValueChange = vm::setDynamicColor),
                ) { Switch(checked = dynamic, onCheckedChange = null) }
            }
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
