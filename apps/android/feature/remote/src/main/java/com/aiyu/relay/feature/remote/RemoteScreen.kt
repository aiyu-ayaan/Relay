package com.aiyu.relay.feature.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.theme.Dimens
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.aiyu.relay.core.strings.R as S

@HiltViewModel
class RemoteViewModel @Inject constructor(
    private val find: FindHandler,
    private val cmds: CommandsHandler,
    private val lock: LockHandler,
) : ViewModel() {
    val ringing = find.ringing
    val commands = cmds.commands
    fun name(computerId: String) = cmds.name(computerId)
    fun ring(computerId: String) = find.ring(computerId)
    fun stopRing(computerId: String) = find.stopRemote(computerId)
    fun lock(computerId: String) = lock.lock(computerId)
    fun run(computerId: String, id: Long) = cmds.run(computerId, id)
}

/** Control (doc 08 §5): ring, lock and run the commands defined on one computer. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RemoteScreen(computerId: String, onBack: () -> Unit, vm: RemoteViewModel = hiltViewModel()) {
    val ringingSet by vm.ringing.collectAsStateWithLifecycle()
    val all by vm.commands.collectAsStateWithLifecycle()
    val ringing = computerId in ringingSet
    val commands = all[computerId]
    val computer = vm.name(computerId)
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val offline = stringResource(S.string.remote_offline)
    val locked = stringResource(S.string.remote_locked, computer)
    val ranFmt = stringResource(S.string.remote_ran)
    fun tell(msg: String) = scope.launch { snack.currentSnackbarData?.dismiss(); snack.showSnackbar(msg) }
    val cs = MaterialTheme.colorScheme
    Scaffold(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.remote_title)) },
                subtitle = { if (computer.isNotEmpty()) Text(computer) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(S.string.action_back))
                    }
                },
                scrollBehavior = behavior,
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Dimens.lg, end = Dimens.lg, top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + Dimens.lg),
            verticalArrangement = Arrangement.spacedBy(Dimens.xxs),
        ) {
            item {
                Row(Modifier.fillMaxWidth().padding(bottom = Dimens.xl), horizontalArrangement = Arrangement.spacedBy(Dimens.md)) {
                    ActionTile(
                        icon = if (ringing) Icons.Rounded.NotificationsOff else Icons.Rounded.NotificationsActive,
                        title = stringResource(if (ringing) S.string.remote_stop_ring else S.string.remote_ring),
                        detail = stringResource(if (ringing) S.string.remote_ringing_detail else S.string.remote_ring_detail),
                        active = ringing,
                        modifier = Modifier.weight(1f),
                    ) {
                        if (ringing) vm.stopRing(computerId) else if (!vm.ring(computerId)) tell(offline)
                    }
                    ActionTile(
                        icon = Icons.Rounded.Lock,
                        title = stringResource(S.string.remote_lock),
                        detail = stringResource(S.string.remote_lock_detail),
                        active = false,
                        modifier = Modifier.weight(1f),
                    ) {
                        tell(if (vm.lock(computerId)) locked else offline)
                    }
                }
            }
            item {
                Text(
                    stringResource(S.string.remote_commands),
                    style = MaterialTheme.typography.titleMedium,
                    color = cs.primary,
                    modifier = Modifier.padding(start = Dimens.sm, bottom = Dimens.sm),
                )
            }
            val list = commands.orEmpty()
            if (list.isEmpty()) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(Dimens.xl),
                        verticalArrangement = Arrangement.spacedBy(Dimens.md),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        ShapeIcon(Icons.Rounded.Terminal, container = cs.surfaceContainerHighest, tint = cs.onSurfaceVariant)
                        Text(stringResource(S.string.remote_commands_empty), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        Text(
                            stringResource(if (commands == null) S.string.remote_commands_unknown else S.string.remote_commands_empty_hint, computer),
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            itemsIndexed(list, key = { _, c -> c.id }) { i, c ->
                CommandRow(c, first = i == 0, last = i == list.lastIndex, modifier = Modifier.animateItem()) {
                    tell(if (vm.run(computerId, c.id)) String.format(ranFmt, c.name) else offline)
                }
            }
        }
    }
}

@Composable
private fun ActionTile(icon: ImageVector, title: String, detail: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.extraLarge,
        color = if (active) cs.primaryContainer else cs.surfaceContainer,
        modifier = modifier.heightIn(min = Dimens.illustration).semantics { role = Role.Button },
    ) {
        Column(Modifier.padding(Dimens.lg), verticalArrangement = Arrangement.spacedBy(Dimens.md)) {
            ShapeIcon(
                icon,
                container = if (active) cs.primary else cs.secondaryContainer,
                tint = if (active) cs.onPrimary else cs.onSecondaryContainer,
            )
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.xxs)) {
                Text(title, style = MaterialTheme.typography.titleMediumEmphasized, color = if (active) cs.onPrimaryContainer else cs.onSurface)
                Text(detail, style = MaterialTheme.typography.bodySmall, color = if (active) cs.onPrimaryContainer else cs.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun CommandRow(c: RemoteCommand, first: Boolean, last: Boolean, modifier: Modifier, onRun: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val big = MaterialTheme.shapes.large
    val small = MaterialTheme.shapes.extraSmall
    val shape = RoundedCornerShape(
        topStart = if (first) big.topStart else small.topStart,
        topEnd = if (first) big.topEnd else small.topEnd,
        bottomStart = if (last) big.bottomStart else small.bottomStart,
        bottomEnd = if (last) big.bottomEnd else small.bottomEnd,
    )
    Surface(onClick = onRun, shape = shape, color = cs.surfaceContainerLow, modifier = modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = Dimens.lg, vertical = Dimens.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Terminal, contentDescription = null, tint = cs.onSurfaceVariant)
            Spacer(Modifier.width(Dimens.lg))
            Text(c.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(S.string.remote_run, c.name), tint = cs.primary, modifier = Modifier.size(Dimens.xl))
        }
    }
}
