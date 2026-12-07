package com.aiyu.relay.feature.settings

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import com.aiyu.relay.core.designsystem.component.groupedRowShape
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.strings.R as S

private const val DEVELOPER = "aiyu-ayaan"
private const val GITHUB_URL = "https://github.com/aiyu-ayaan"
private const val PORTFOLIO_URL = "https://aiyu.co.in"
private const val SOURCE_URL = "https://github.com/aiyu-ayaan/Relay"

@Composable
fun AboutScreen(
    onBack: () -> Unit,
    onOpenAcknowledgements: () -> Unit,
) {
    val ctx = LocalContext.current
    val open = { url: String ->
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        Unit
    }
    val info = remember(ctx) {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
    }
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val c = MaterialTheme.colorScheme

    // Live from GitHub; the placeholder below shows while offline or rate limited.
    val user by produceState<GitHubUser?>(null) { value = GitHubProfile.fetch(DEVELOPER) }
    val avatar by produceState<ImageBitmap?>(null, user?.avatarUrl) {
        value = user?.avatarUrl
            ?.let { GitHubProfile.avatar(it) }
            ?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.about_title)) },
                subtitle = { Text(stringResource(S.string.about_tagline)) },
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
            SettingsSection(stringResource(S.string.about_app))
            SettingsRow(
                icon = Icons.Rounded.Info,
                title = stringResource(S.string.app_name),
                supporting = stringResource(
                    S.string.about_version,
                    info?.versionName ?: stringResource(S.string.about_version_unknown),
                    info?.let(PackageInfoCompat::getLongVersionCode) ?: 0L,
                ),
                first = true,
            )
            SettingsRow(
                icon = Icons.Rounded.Lock,
                title = stringResource(S.string.about_privacy),
                supporting = stringResource(S.string.about_privacy_desc),
                last = true,
            )

            SettingsSection(stringResource(S.string.about_developer))
            Surface(
                shape = groupedRowShape(first = true, last = false),
                color = c.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(Dimens.lg),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Dimens.xs),
                ) {
                    Box(
                        Modifier
                            .size(96.dp)
                            .clip(MaterialShapes.Cookie9Sided.toShape())
                            .background(c.primary),
                        contentAlignment = Alignment.Center,
                    ) {
                        val picture = avatar
                        if (picture != null) {
                            Image(
                                picture,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Text(
                                stringResource(S.string.about_avatar_initial),
                                style = MaterialTheme.typography.headlineLarge,
                                fontWeight = FontWeight.Bold,
                                color = c.onPrimary,
                            )
                        }
                    }
                    Text(
                        user?.name ?: DEVELOPER,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(top = Dimens.sm),
                    )
                    Text("@$DEVELOPER", style = MaterialTheme.typography.labelLarge, color = c.primary)
                    Text(
                        user?.bio ?: stringResource(S.string.about_built),
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    user?.let { u ->
                        Text(
                            listOfNotNull(
                                u.location,
                                pluralStringResource(S.plurals.about_followers, u.followers, u.followers),
                                pluralStringResource(S.plurals.about_repos, u.publicRepos, u.publicRepos),
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium,
                            color = c.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            SettingsRow(
                icon = Icons.Rounded.Code,
                title = stringResource(S.string.about_github),
                supporting = GITHUB_URL.removePrefix("https://"),
                modifier = Modifier.clickable(role = Role.Button) { open(GITHUB_URL) },
            ) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null)
            }
            SettingsRow(
                icon = Icons.Rounded.Language,
                title = stringResource(S.string.about_portfolio),
                supporting = PORTFOLIO_URL.removePrefix("https://"),
                last = true,
                modifier = Modifier.clickable(role = Role.Button) { open(PORTFOLIO_URL) },
            ) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null)
            }

            SettingsSection(stringResource(S.string.about_open_source))
            SettingsRow(
                icon = Icons.Rounded.Code,
                title = stringResource(S.string.about_source),
                supporting = SOURCE_URL.removePrefix("https://"),
                first = true,
                modifier = Modifier.clickable(role = Role.Button) { open(SOURCE_URL) },
            ) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null)
            }
            SettingsRow(
                icon = Icons.Rounded.Description,
                title = stringResource(S.string.about_acknowledgements),
                supporting = stringResource(S.string.about_acknowledgements_desc),
                last = true,
                modifier = Modifier.clickable(role = Role.Button, onClick = onOpenAcknowledgements),
            ) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
            }
            Spacer(Modifier.height(Dimens.xl))
        }
    }
}

private data class Library(val name: String, val url: String, val license: String)

private const val APACHE = "Apache License 2.0"

private val libraries = listOf(
    Library("Jetpack Compose", "https://developer.android.com/jetpack/compose", APACHE),
    Library("Material 3 for Compose", "https://developer.android.com/jetpack/androidx/releases/compose-material3", APACHE),
    Library("Kotlin Coroutines", "https://github.com/Kotlin/kotlinx.coroutines", APACHE),
    Library("Rustls", "https://github.com/rustls/rustls", "Apache License 2.0 / MIT / ISC"),
    Library("Tokio", "https://github.com/tokio-rs/tokio", "MIT License"),
    Library("OpenH264", "https://github.com/cisco/openh264", "BSD 2-Clause License"),
    Library("Slint", "https://slint.dev", "GNU GPL v3 / Commercial"),
)

@Composable
fun AcknowledgementsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val open = { url: String ->
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        Unit
    }
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.about_acknowledgements)) },
                subtitle = { Text(stringResource(S.string.about_acknowledgements_subtitle)) },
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
                .padding(top = Dimens.sm)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Dimens.xxs),
        ) {
            libraries.forEachIndexed { index, lib ->
                SettingsRow(
                    icon = null,
                    title = lib.name,
                    supporting = "${lib.license}\n${lib.url.removePrefix("https://")}",
                    first = index == 0,
                    last = index == libraries.lastIndex,
                    modifier = Modifier.clickable(role = Role.Button) { open(lib.url) },
                ) {
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null)
                }
            }
            Spacer(Modifier.height(Dimens.xl))
        }
    }
}
