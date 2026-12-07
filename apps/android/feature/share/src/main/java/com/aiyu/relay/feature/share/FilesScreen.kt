package com.aiyu.relay.feature.share

import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.component.groupedRowShape
import com.aiyu.relay.core.designsystem.theme.Dimens
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.aiyu.relay.core.strings.R as S

@HiltViewModel
class FilesViewModel @Inject constructor(private val transfers: Transfers, private val share: ShareHandler) : ViewModel() {
    val list = transfers.list
    fun cancel(id: String) {
        viewModelScope.launch(Dispatchers.IO) { share.cancel(id) }
    }
    fun clear() = transfers.clearFinished()
}

/** Files (doc 08 §5): every file sent to or received from a computer, with progress and cancel. */
@Composable
fun FilesScreen(onBack: () -> Unit, vm: FilesViewModel = hiltViewModel()) {
    val all by vm.list.collectAsStateWithLifecycle()
    val active = remember(all) { all.filterNot { it.finished } }
    val recent = remember(all) { all.filter { it.finished } }
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.files_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(S.string.action_back))
                    }
                },
                actions = {
                    if (recent.isNotEmpty()) {
                        IconButton(onClick = vm::clear) {
                            Icon(Icons.Rounded.ClearAll, contentDescription = stringResource(S.string.files_clear))
                        }
                    }
                },
                scrollBehavior = behavior,
            )
        },
    ) { pad ->
        if (all.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(pad).padding(Dimens.xl),
                verticalArrangement = Arrangement.spacedBy(Dimens.md, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ShapeIcon(Icons.Rounded.FolderOpen, container = MaterialTheme.colorScheme.surfaceContainerHighest, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(S.string.files_empty), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                Text(
                    stringResource(S.string.files_empty_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            return@Scaffold
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Dimens.screen, end = Dimens.screen, top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + Dimens.xl),
            verticalArrangement = Arrangement.spacedBy(Dimens.xxs),
        ) {
            section(S.string.files_active, active, vm::cancel)
            section(S.string.files_recent, recent, vm::cancel)
        }
    }
}

private fun LazyListScope.section(title: Int, list: List<Transfer>, cancel: (String) -> Unit) {
    if (list.isEmpty()) return
    item(key = "h$title") {
        Text(
            stringResource(title),
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.animateItem().padding(start = Dimens.lg, top = Dimens.lg, bottom = Dimens.sm).semantics { heading() },
        )
    }
    itemsIndexed(list, key = { _, t -> t.id }) { i, t ->
        TransferRow(t, first = i == 0, last = i == list.lastIndex, Modifier.animateItem()) { cancel(t.id) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TransferRow(t: Transfer, first: Boolean, last: Boolean, modifier: Modifier, onCancel: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    // Status is in words below; the icon and colour only repeat it (hard rule 6).
    val (icon, container, tint) = when (t.state) {
        TransferState.Failed -> Triple(Icons.Rounded.ErrorOutline, cs.errorContainer, cs.onErrorContainer)
        TransferState.Cancelled -> Triple(Icons.Rounded.Block, cs.surfaceContainerHighest, cs.onSurfaceVariant)
        else -> Triple(if (t.outgoing) Icons.Rounded.Upload else Icons.Rounded.Download, cs.secondaryContainer, cs.onSecondaryContainer)
    }
    val size = Formatter.formatShortFileSize(ctx, t.size)
    val status = when (t.state) {
        TransferState.Active -> stringResource(S.string.files_progress, Formatter.formatShortFileSize(ctx, t.bytes), size)
        TransferState.Waiting -> if (t.outgoing) {
            stringResource(S.string.files_waiting_send, t.computerName)
        } else {
            stringResource(S.string.files_waiting_receive, Formatter.formatShortFileSize(ctx, t.bytes), t.computerName)
        }
        TransferState.Done -> "${stringResource(if (t.outgoing) S.string.files_sent else S.string.files_received)} · $size · ${ago(t.at)}"
        TransferState.Failed -> "${stringResource(S.string.files_failed)} · ${ago(t.at)}"
        TransferState.Cancelled -> "${stringResource(S.string.files_cancelled)} · ${ago(t.at)}"
    }
    val shape = groupedRowShape(first, last)
    // A received file opens in the app that handles its type.
    val openLabel = stringResource(S.string.files_open_file, t.name)
    val open = if (!t.outgoing && t.state == TransferState.Done && t.uri != null) {
        Modifier.clip(shape).clickable(onClickLabel = openLabel) {
            val uri = t.uri.toUri()
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, ctx.contentResolver.getType(uri))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { ctx.startActivity(intent) }
        }
    } else {
        Modifier
    }
    Surface(shape = shape, color = cs.surfaceContainerLow, modifier = modifier.fillMaxWidth().then(open)) {
        Row(
            Modifier.padding(horizontal = Dimens.lg, vertical = Dimens.md),
            horizontalArrangement = Arrangement.spacedBy(Dimens.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShapeIcon(icon, size = Dimens.xxxl - Dimens.sm, container = container, tint = tint)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.xxs)) {
                Text(t.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                Text(
                    stringResource(if (t.outgoing) S.string.files_to else S.string.files_from, t.computerName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(status, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                val progress = if (t.size > 0) (t.bytes.toFloat() / t.size).coerceIn(0f, 1f) else 0f
                when (t.state) {
                    TransferState.Active -> LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = Dimens.xs))
                    TransferState.Waiting -> LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = Dimens.xs))
                    else -> Unit
                }
            }
            if (!t.finished) {
                IconButton(onClick = onCancel) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(S.string.files_cancel, t.name))
                }
            }
        }
    }
}

@Composable
private fun ago(at: Long): String {
    val now = System.currentTimeMillis()
    if (now - at < DateUtils.MINUTE_IN_MILLIS) return stringResource(S.string.files_just_now)
    return DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS).toString()
}
