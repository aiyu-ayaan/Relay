package com.aiyu.relay.feature.settings

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.aiyu.relay.core.data.NotifRulesRepository
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.listener.Listener
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import com.aiyu.relay.core.strings.R as S

/** One app entry in the notification allow list. */
data class NotifAppEntry(
    val packageName: String,
    val label: String,
)

enum class NotifAppFilter { All, Allowed, Blocked }

/** Pure filter/search helper (unit-tested on JVM). */
internal fun filterNotifApps(
    apps: List<NotifAppEntry>,
    query: String,
    filter: NotifAppFilter,
    blocked: Set<String>,
): List<NotifAppEntry> {
    val needle = query.trim().lowercase()
    return apps.filter { app ->
        val isBlocked = app.packageName in blocked
        val filterMatch = when (filter) {
            NotifAppFilter.All -> true
            NotifAppFilter.Allowed -> !isBlocked
            NotifAppFilter.Blocked -> isBlocked
        }
        val queryMatch = needle.isEmpty() ||
            app.label.lowercase().contains(needle) ||
            app.packageName.lowercase().contains(needle)
        filterMatch && queryMatch
    }
}

@HiltViewModel
class NotifAllowListViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val rules: NotifRulesRepository,
) : ViewModel() {
    val blocked: StateFlow<Set<String>> = rules.rules
        .map { it.blocked }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), rules.current().blocked)

    private val _apps = MutableStateFlow<List<NotifAppEntry>?>(null)
    val apps: StateFlow<List<NotifAppEntry>?> = _apps.asStateFlow()

    /** In-memory LRU icon cache; icons are decoded lazily off the main thread. */
    private val iconCache = LruCache<String, ImageBitmap>(MAX_ICON_CACHE)

    init {
        loadApps()
    }

    private fun loadApps() {
        viewModelScope.launch {
            val blockedNow = rules.ready().blocked
            _apps.value = withContext(Dispatchers.IO) { queryApps(blockedNow) }
        }
    }

    fun setAllowed(packageName: String, allowed: Boolean) = rules.setAllowed(packageName, allowed)

    fun allowAll() = rules.allowAll()

    suspend fun loadIcon(packageName: String): ImageBitmap? {
        iconCache.get(packageName)?.let { return it }
        return withContext(Dispatchers.IO) {
            iconCache.get(packageName)?.let { return@withContext it }
            val drawable = runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull()
                ?: return@withContext null
            val bitmap = runCatching {
                val copy = drawable.constantState?.newDrawable()?.mutate() ?: drawable
                val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                copy.setBounds(0, 0, ICON_PX, ICON_PX)
                copy.draw(canvas)
                bmp.asImageBitmap()
            }.getOrNull()
            if (bitmap != null) iconCache.put(packageName, bitmap)
            bitmap
        }
    }

    private fun queryApps(blockedNow: Set<String>): List<NotifAppEntry> {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val packages = LinkedHashSet<String>()

        // Launchable apps declared visible via <queries>.
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        runCatching { pm.queryIntentActivities(launcherIntent, 0) }
            .getOrNull()
            .orEmpty()
            .forEach { info ->
                info.activityInfo?.packageName?.let { packages.add(it) }
            }

        // Apps currently posting or previously seen posting notifications (including non-launcher packages).
        Listener.active().forEach { packages.add(it.packageName) }
        packages.addAll(Listener.seenPackages())
        packages.addAll(blockedNow)
        packages.remove(selfPkg)

        return packages.map { pkg ->
            val label = runCatching {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault(pkg).ifBlank { pkg }
            NotifAppEntry(packageName = pkg, label = label)
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    private companion object {
        const val ICON_PX = 96
        const val MAX_ICON_CACHE = 96
    }
}

@Composable
fun NotifAllowListScreen(
    onBack: () -> Unit,
    vm: NotifAllowListViewModel = hiltViewModel(),
) {
    val allApps by vm.apps.collectAsStateWithLifecycle()
    val blocked by vm.blocked.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(NotifAppFilter.All) }

    val visible = allApps?.let { filterNotifApps(it, query, filter, blocked) }
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.notif_apps_title)) },
                navigationIcon = {
                    val backDesc = stringResource(S.string.action_back)
                    IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = backDesc }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    }
                },
                actions = {
                    if (blocked.isNotEmpty()) {
                        TextButton(onClick = vm::allowAll) {
                            Text(stringResource(S.string.notif_apps_allow_all))
                        }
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
                .padding(horizontal = Dimens.screen),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = RoundedCornerShape(Dimens.xl),
                placeholder = { Text(stringResource(S.string.notif_apps_search)) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        val clearDesc = stringResource(S.string.notif_apps_clear_search)
                        IconButton(onClick = { query = "" }, modifier = Modifier.semantics { contentDescription = clearDesc }) {
                            Icon(Icons.Rounded.Close, contentDescription = null)
                        }
                    }
                } else {
                    null
                },
            )

            Spacer(Modifier.height(Dimens.sm))

            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.sm)) {
                FilterChip(
                    selected = filter == NotifAppFilter.All,
                    onClick = { filter = NotifAppFilter.All },
                    label = { Text(stringResource(S.string.notif_apps_filter_all)) },
                )
                FilterChip(
                    selected = filter == NotifAppFilter.Allowed,
                    onClick = { filter = NotifAppFilter.Allowed },
                    label = { Text(stringResource(S.string.notif_apps_filter_allowed)) },
                )
                FilterChip(
                    selected = filter == NotifAppFilter.Blocked,
                    onClick = { filter = NotifAppFilter.Blocked },
                    label = { Text(stringResource(S.string.notif_apps_filter_blocked)) },
                )
            }

            Spacer(Modifier.height(Dimens.sm))

            when {
                visible == null -> {
                    val loadingDesc = stringResource(S.string.notif_apps_loading)
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.semantics { contentDescription = loadingDesc })
                    }
                }

                visible.isEmpty() -> {
                    val message = when {
                        query.isNotBlank() -> stringResource(S.string.notif_apps_empty_search)
                        filter == NotifAppFilter.Blocked -> stringResource(S.string.notif_apps_empty_blocked)
                        else -> stringResource(S.string.notif_apps_empty)
                    }
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(Dimens.md),
                        ) {
                            ShapeIcon(
                                icon = Icons.Rounded.NotificationsOff,
                                size = Dimens.iconContainerLarge,
                                container = MaterialTheme.colorScheme.secondaryContainer,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Text(
                                text = message,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().navigationBarsPadding(),
                        contentPadding = PaddingValues(bottom = Dimens.xl),
                        verticalArrangement = Arrangement.spacedBy(Dimens.xxs),
                    ) {
                        itemsIndexed(visible, key = { _, app -> app.packageName }) { index, app ->
                            val allowed = app.packageName !in blocked
                            val icon by produceState<ImageBitmap?>(initialValue = null, key1 = app.packageName) {
                                value = vm.loadIcon(app.packageName)
                            }
                            AppAllowRow(
                                app = app,
                                icon = icon,
                                allowed = allowed,
                                first = index == 0,
                                last = index == visible.lastIndex,
                                onToggle = { vm.setAllowed(app.packageName, it) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppAllowRow(
    app: NotifAppEntry,
    icon: ImageBitmap?,
    allowed: Boolean,
    first: Boolean,
    last: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    val big = Dimens.xl
    val small = Dimens.xs
    val iconSize = Dimens.xxxl - Dimens.sm
    Surface(
        shape = RoundedCornerShape(
            topStart = if (first) big else small,
            topEnd = if (first) big else small,
            bottomEnd = if (last) big else small,
            bottomStart = if (last) big else small,
        ),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.toggleable(value = allowed, role = Role.Switch, onValueChange = onToggle),
    ) {
        ListItem(
            headlineContent = {
                Text(
                    text = app.label,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Text(
                    text = app.packageName,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingContent = {
                if (icon != null) {
                    Image(
                        bitmap = icon,
                        contentDescription = null,
                        modifier = Modifier
                            .size(iconSize)
                            .clip(RoundedCornerShape(Dimens.md)),
                    )
                } else {
                    ShapeIcon(
                        icon = Icons.Rounded.Apps,
                        size = iconSize,
                        container = MaterialTheme.colorScheme.secondaryContainer,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            },
            trailingContent = {
                Switch(checked = allowed, onCheckedChange = null)
            },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        )
    }
}
