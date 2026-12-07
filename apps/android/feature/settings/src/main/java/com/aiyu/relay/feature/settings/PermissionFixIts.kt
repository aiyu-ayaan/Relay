package com.aiyu.relay.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.aiyu.relay.core.designsystem.component.FixItCard
import com.aiyu.relay.core.designsystem.component.PermissionChip
import com.aiyu.relay.core.designsystem.theme.Dimens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.aiyu.relay.core.strings.R as S

/** Grants Relay needs to stay connected and reach the computer at all: a fix-it card on Your devices. */
private val ESSENTIAL = setOf(PermissionId.Battery, PermissionId.PostNotifications, PermissionId.NotifAccess, PermissionId.LocalNetwork)

/** Grants behind one feature each: quiet chips on the computer's card. Opt-in grants (camera, Bluetooth, open apps, screen control) never show. */
private val FEATURE = setOf(PermissionId.PhoneAndCalls, PermissionId.Contacts, PermissionId.Photos)

/** Missing grants among [ids], read off the main thread and again whenever Relay comes back to the front (a grant dialog pauses it too). */
@Composable
private fun missing(ids: Set<PermissionId>): List<PermissionItem> {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(ctx) {
        tick++
        onPauseOrDispose {}
    }
    val list by produceState(emptyList<PermissionItem>(), tick) {
        value = withContext(Dispatchers.Default) { readPermissionSnapshot(ctx).filter { it.id in ids && !it.granted } }
    }
    return list
}

/** Your devices: what keeps Relay from running in the background or reaching the computer, each one tap from its grant. */
@Composable
fun PermissionsFixCard(onSeeAll: () -> Unit, modifier: Modifier = Modifier, vm: PermissionsViewModel = hiltViewModel()) {
    val items = missing(ESSENTIAL)
    val request = rememberPermissionRequester(vm) {}
    if (items.isEmpty()) return
    FixItCard(Icons.Rounded.WarningAmber, stringResource(S.string.fixit_title), stringResource(S.string.fixit_body), modifier) {
        Chips(items, request)
        TextButton(onClick = onSeeAll, modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(S.string.fixit_see_all))
        }
    }
}

/** A computer's card: the features it cannot get from this phone yet, as chips that ask for the grant. */
@Composable
fun FeaturePermissionChips(vm: PermissionsViewModel = hiltViewModel()) {
    val items = missing(FEATURE)
    val request = rememberPermissionRequester(vm) {}
    if (items.isNotEmpty()) Chips(items, request)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(items: List<PermissionItem>, request: (PermissionItem) -> Unit) {
    val state = stringResource(S.string.perm_not_allowed)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dimens.sm)) {
        items.forEach { item -> PermissionChip(stringResource(item.titleRes), state, onClick = { request(item) }) }
    }
}
