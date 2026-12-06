package com.aiyu.relay.feature.media

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.theme.Dimens
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import javax.inject.Inject
import com.aiyu.relay.core.strings.R as S

@HiltViewModel
class MediaRemoteViewModel @Inject constructor(private val remote: RemoteMedia) : ViewModel() {
    val players = remote.players
    fun name(computerId: String) = remote.name(computerId)
    fun command(computerId: String, player: String, cmd: String, value: Long? = null) = remote.command(computerId, player, cmd, value)
}

/** Media remote (doc 08 §5): the players on one computer, controlled from the phone. */
@Composable
fun MediaRemoteScreen(computerId: String, onBack: () -> Unit, vm: MediaRemoteViewModel = hiltViewModel()) {
    val all by vm.players.collectAsStateWithLifecycle()
    val players = all[computerId].orEmpty()
    val computer = vm.name(computerId)
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    // The bar moves on its own between updates; tick only while something plays.
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val anyPlaying = players.any { it.playing }
    LaunchedEffect(anyPlaying) {
        while (anyPlaying) {
            now = SystemClock.elapsedRealtime()
            delay(500)
        }
    }
    Scaffold(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.media_remote_title)) },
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
        if (players.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(pad).padding(Dimens.xl),
                verticalArrangement = Arrangement.spacedBy(Dimens.md, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ShapeIcon(Icons.Rounded.MusicNote, container = MaterialTheme.colorScheme.surfaceContainerHighest, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(S.string.media_remote_empty), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                Text(
                    stringResource(S.string.media_remote_empty_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            return@Scaffold
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Dimens.lg, end = Dimens.lg, top = pad.calculateTopPadding(), bottom = pad.calculateBottomPadding() + Dimens.lg),
            verticalArrangement = Arrangement.spacedBy(Dimens.md),
        ) {
            items(players, key = { it.id }) { p ->
                PlayerCard(p, now, Modifier.animateItem()) { cmd, value -> vm.command(computerId, p.id, cmd, value) }
            }
        }
    }
}

@Composable
private fun PlayerCard(p: RemotePlayer, now: Long, modifier: Modifier, send: (String, Long?) -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.largeIncreased, color = cs.surfaceContainer, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(Dimens.lg), verticalArrangement = Arrangement.spacedBy(Dimens.md)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.md)) {
                val art = p.art
                if (art != null) {
                    Image(
                        remember(art) { art.asImageBitmap() },
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(ART).clip(MaterialTheme.shapes.medium),
                    )
                } else {
                    ShapeIcon(Icons.Rounded.MusicNote, size = ART)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.xxs)) {
                    Text(
                        p.title.ifEmpty { stringResource(S.string.media_unknown_title) },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (p.artist.isNotEmpty()) {
                        Text(p.artist, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(
                        stringResource(if (p.playing) S.string.media_state_playing else S.string.media_state_paused, p.name),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (p.len > 0) {
                // While dragging, the thumb follows the finger; the seek goes out on release.
                var drag by remember(p.id) { mutableStateOf<Float?>(null) }
                val pos = p.positionAt(if (p.playing) now else p.at)
                val seekDesc = stringResource(S.string.media_seek)
                Column {
                    Slider(
                        value = drag ?: (pos.toFloat() / p.len),
                        onValueChange = { drag = it },
                        onValueChangeFinished = {
                            drag?.let { send("seek", (it * p.len).toLong()) }
                            drag = null
                        },
                        enabled = p.canSeek,
                        modifier = Modifier.semantics {
                            contentDescription = seekDesc
                            stateDescription = "${clock(pos)} / ${clock(p.len)}"
                        },
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(clock(drag?.let { (it * p.len).toLong() } ?: pos), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                        Text(clock(p.len), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Dimens.lg, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { send("prev", null) }, enabled = p.canPrev) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = stringResource(S.string.media_prev))
                }
                FilledIconButton(
                    onClick = { send(if (p.playing) "pause" else "play", null) },
                    modifier = Modifier.size(IconButtonDefaults.mediumContainerSize()),
                ) {
                    Icon(
                        if (p.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(if (p.playing) S.string.media_pause else S.string.media_play),
                    )
                }
                IconButton(onClick = { send("next", null) }, enabled = p.canNext) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = stringResource(S.string.media_next))
                }
            }
        }
    }
}

private val ART = 72.dp

private fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
