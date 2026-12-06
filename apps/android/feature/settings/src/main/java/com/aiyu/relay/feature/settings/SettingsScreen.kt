package com.aiyu.relay.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Smartphone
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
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
class SettingsViewModel @Inject constructor(private val vault: Vault, links: LinkManager) : ViewModel() {
    val dynamicColor = vault.data.map { it?.dynamicColor ?: false }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val phoneName = links.deviceName
    val phoneKey = MutableStateFlow("")

    init {
        viewModelScope.launch { phoneKey.value = links.phoneFingerprint() }
    }

    fun setDynamicColor(on: Boolean) = vault.update { it.copy(dynamicColor = on) }
}

@Composable
fun SettingsScreen(version: String, onBack: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val dynamic by vm.dynamicColor.collectAsStateWithLifecycle()
    val key by vm.phoneKey.collectAsStateWithLifecycle()
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.settings_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(S.string.action_back)) } },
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
            Section(stringResource(S.string.settings_this_phone))
            Row(Icons.Rounded.Smartphone, vm.phoneName, stringResource(S.string.settings_phone_name), first = true)
            Row(Icons.Rounded.Key, key, stringResource(S.string.settings_phone_key), last = true, mono = true)
            Section(stringResource(S.string.settings_about))
            Row(Icons.Rounded.Info, stringResource(S.string.settings_version, version), stringResource(S.string.settings_license), first = true, last = true)
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = Dimens.lg, top = Dimens.xl, bottom = Dimens.sm).semantics { heading() },
    )
}

/** Grouped row: large outer corners, small inner ones (doc 10 §2). */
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
