package com.aiyu.relay.feature.pairing

import androidx.compose.animation.AnimatedVisibilityScope
import com.aiyu.relay.core.designsystem.motion.SharedKeys
import com.aiyu.relay.core.designsystem.motion.relaySharedBounds
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aiyu.relay.core.data.CODE_LENGTH
import com.aiyu.relay.core.data.PairOffer
import com.aiyu.relay.core.data.normaliseCode
import com.aiyu.relay.core.designsystem.component.ShapeIcon
import com.aiyu.relay.core.designsystem.theme.Dimens
import com.aiyu.relay.core.designsystem.theme.LocalStatusColors
import com.aiyu.relay.core.link.ACCESS_LOCAL_NETWORK_PERMISSION
import com.aiyu.relay.core.link.LOCAL_NETWORK_API
import com.aiyu.relay.core.model.PairError
import com.aiyu.relay.core.model.PairTarget
import com.aiyu.relay.core.strings.R as S

/**
 * The whole Add a computer flow (doc 08 §5): choose, scan or type, then pair.
 * [offer] starts pairing at once (a scanned or injected `relay://pair` URI).
 */
@Composable
fun PairingRoute(offer: PairOffer?, onClose: (paired: Boolean) -> Unit, vm: PairingViewModel = hiltViewModel()) {
    LaunchedEffect(offer) { offer?.let(vm::pair) }
    LifecycleResumeEffect(Unit) {
        vm.onLocalNetworkPermissionResult()
        onPauseOrDispose {}
    }
    val nearby by vm.nearby.collectAsStateWithLifecycle()
    val localNetworkPermitted by vm.localNetworkPermitted.collectAsStateWithLifecycle()
    val askLocalNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.onLocalNetworkPermissionResult()
    }
    val enter = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val exit = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val ctx = LocalContext.current
    // The first step leaves back to NavHost, so the system's predictive-back preview runs there.
    BackHandler(enabled = vm.step !is Step.Add) { if (!vm.back()) onClose(vm.step is Step.Done || vm.step is Step.Permissions) }
    AnimatedContent(vm.step, transitionSpec = { fadeIn(enter) togetherWith fadeOut(exit) }, contentKey = { it::class }, label = "pairing") { s ->
        // Steps morph from the option that opened them; the nav scope still drives the FAB-to-screen morph.
        val step: AnimatedVisibilityScope = this
        when (s) {
            Step.Add -> AddScreen(
                nearby = nearby,
                localNetworkPermitted = localNetworkPermitted,
                onAllowLocalNetwork = { askLocalNetwork.launch(ACCESS_LOCAL_NETWORK_PERMISSION) },
                onBack = { onClose(false) },
                onScan = { vm.go(Step.Scan) },
                onCode = { vm.go(Step.Code(it)) },
                step = step,
            )
            Step.Scan -> ScanScreen(
                onBack = { vm.back() },
                onCode = { vm.go(Step.Code(null)) },
                onFound = vm::pair,
                modifier = Modifier.relaySharedBounds(SharedKeys.SCAN, visibility = step),
            )
            is Step.Code -> CodeScreen(
                modifier = Modifier.relaySharedBounds(SharedKeys.CODE, visibility = step),
                chosen = s.target,
                nearby = nearby,
                defaultAddress = vm.defaultManualAddress,
                onBack = { vm.back() },
                onPair = vm::pairWithCode,
            )
            is Step.Working -> Working(s.name)
            is Step.Done -> Result(
                icon = Icons.Rounded.Verified,
                title = stringResource(S.string.pair_success, s.result.name),
                body = stringResource(S.string.pair_success_detail),
                fingerprint = s.result.phoneFingerprint,
                positive = true,
                action = stringResource(S.string.action_continue),
            ) {
                if (!anythingMissing(ctx, vm.featurePermissions)) onClose(true) else vm.go(Step.Permissions(s.result.name))
            }
            is Step.Permissions -> PermissionsScreen(computer = s.computer, permissions = vm.featurePermissions) { onClose(true) }
            is Step.Failed -> {
                val canAskLocalNetwork = s.error == PairError.LocalNetworkDenied && Build.VERSION.SDK_INT >= LOCAL_NETWORK_API
                Result(
                    icon = if (s.error == PairError.LocalNetworkDenied) Icons.Rounded.WifiOff else Icons.Rounded.LinkOff,
                    title = stringResource(S.string.pair_failed),
                    body = when (s.error) {
                        PairError.WrongCode -> stringResource(S.string.pair_failed_code)
                        PairError.NotPairing -> stringResource(S.string.pair_failed_not_pairing, s.name)
                        PairError.Unreachable -> stringResource(S.string.pair_failed_unreachable)
                        PairError.Version -> stringResource(S.string.pair_failed_version)
                        PairError.Paused -> stringResource(S.string.pair_failed_paused)
                        PairError.LocalNetworkDenied -> stringResource(S.string.pair_failed_local_network)
                    },
                    fingerprint = null,
                    positive = false,
                    action = stringResource(if (canAskLocalNetwork) S.string.action_allow_local_network else S.string.action_try_again),
                    secondaryAction = if (canAskLocalNetwork) stringResource(S.string.action_try_again) else null,
                    onSecondaryAction = if (canAskLocalNetwork) ({ vm.back() }) else null,
                ) {
                    if (canAskLocalNetwork) {
                        askLocalNetwork.launch(ACCESS_LOCAL_NETWORK_PERMISSION)
                    } else {
                        vm.back()
                    }
                }
            }
        }
    }
}

@Composable
private fun AddScreen(
    nearby: List<PairTarget>,
    localNetworkPermitted: Boolean,
    onAllowLocalNetwork: () -> Unit,
    onBack: () -> Unit,
    onScan: () -> Unit,
    onCode: (PairTarget?) -> Unit,
    step: AnimatedVisibilityScope,
) {
    val cs = MaterialTheme.colorScheme
    val behavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.relaySharedBounds(SharedKeys.ADD).nestedScroll(behavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.pair_title)) },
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
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = Dimens.screen).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Dimens.md),
        ) {
            Text(stringResource(S.string.pair_intro), style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant)
            Spacer(Modifier.height(Dimens.xs))
            Option(Icons.Rounded.QrCodeScanner, cs.primaryContainer, cs.onPrimaryContainer, stringResource(S.string.pair_scan), stringResource(S.string.pair_scan_detail), big = true, modifier = Modifier.relaySharedBounds(SharedKeys.SCAN, MaterialTheme.shapes.extraLarge, step, scaleContent = true), onClick = onScan)
            Option(Icons.Rounded.Keyboard, cs.tertiaryContainer, cs.onTertiaryContainer, stringResource(S.string.pair_enter), stringResource(S.string.pair_enter_detail), big = false, modifier = Modifier.relaySharedBounds(SharedKeys.CODE, MaterialTheme.shapes.extraLarge, step, scaleContent = true)) { onCode(null) }
            Row(Modifier.padding(top = Dimens.lg, start = Dimens.xs), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(S.string.pair_nearby), style = MaterialTheme.typography.titleMediumEmphasized, modifier = Modifier.weight(1f).semantics { heading() })
                if (localNetworkPermitted) LoadingIndicator(Modifier.size(Dimens.xxl))
            }
            if (!localNetworkPermitted) {
                // *verify* (S7): Android 17 fix-it card when ACCESS_LOCAL_NETWORK is denied; typed-address pairing still works.
                LocalNetworkFixItRow(onAllow = onAllowLocalNetwork)
            } else if (nearby.isEmpty()) {
                Text(stringResource(S.string.pair_nearby_empty), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, modifier = Modifier.padding(start = Dimens.xs))
            } else {
                nearby.forEach { t ->
                    Option(Icons.Rounded.Computer, cs.secondaryContainer, cs.onSecondaryContainer, t.name, t.addrs.first(), big = false) { onCode(t) }
                }
            }
            Spacer(Modifier.height(Dimens.xl))
        }
    }
}

@Composable
private fun LocalNetworkFixItRow(onAllow: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = cs.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(Dimens.lg),
            verticalArrangement = Arrangement.spacedBy(Dimens.md),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.lg)) {
                ShapeIcon(
                    Icons.Rounded.WifiOff,
                    size = Dimens.iconContainer - Dimens.sm,
                    container = cs.tertiaryContainer,
                    tint = cs.onTertiaryContainer,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.xxs)) {
                    Text(stringResource(S.string.pair_local_network_title), style = MaterialTheme.typography.titleMediumEmphasized)
                    Text(stringResource(S.string.pair_local_network_body), style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                }
            }
            FilledTonalButton(onClick = onAllow, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(S.string.pair_local_network_allow))
            }
        }
    }
}

@Composable
private fun Option(icon: ImageVector, container: androidx.compose.ui.graphics.Color, tint: androidx.compose.ui.graphics.Color, title: String, detail: String, big: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.extraLarge,
        color = if (big) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(if (big) Dimens.xl else Dimens.lg), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.lg)) {
            ShapeIcon(icon, size = if (big) Dimens.iconContainerLarge else Dimens.iconContainer - Dimens.sm, container = container, tint = tint)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.xxs)) {
                Text(title, style = if (big) MaterialTheme.typography.titleLargeEmphasized else MaterialTheme.typography.titleMedium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CodeScreen(
    modifier: Modifier,
    chosen: PairTarget?,
    nearby: List<PairTarget>,
    defaultAddress: String,
    onBack: () -> Unit,
    onPair: (PairTarget?, String, String) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var target by androidx.compose.runtime.remember { mutableStateOf(chosen) }
    var code by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf(defaultAddress) }
    val ready = normaliseCode(code).length == CODE_LENGTH && (target != null || address.isNotBlank())
    Scaffold(
        modifier = modifier,
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(S.string.pair_code_title)) },
                navigationIcon = {
                    val backDesc = stringResource(S.string.action_back)
                    IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = backDesc }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = Dimens.screen).navigationBarsPadding().imePadding(),
            verticalArrangement = Arrangement.spacedBy(Dimens.lg),
        ) {
            OutlinedTextField(
                value = code,
                onValueChange = { code = normaliseCode(it).take(CODE_LENGTH) },
                visualTransformation = GroupedCode,
                label = { Text(stringResource(S.string.pair_code_label)) },
                supportingText = { Text(stringResource(S.string.pair_code_hint)) },
                singleLine = true,
                textStyle = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace, letterSpacing = 2.sp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (ready) onPair(target, address, code) }),
                modifier = Modifier.fillMaxWidth(),
            )
            if (nearby.isNotEmpty()) {
                Text(stringResource(S.string.pair_code_computer), style = MaterialTheme.typography.titleSmall, color = cs.onSurfaceVariant)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Dimens.sm),
                    verticalArrangement = Arrangement.spacedBy(Dimens.xs),
                ) {
                    nearby.forEach { t ->
                        FilterChip(selected = target?.id == t.id, onClick = { target = if (target?.id == t.id) null else t }, label = { Text(t.name) })
                    }
                }
            }
            if (target == null) {
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it.filter { c -> !c.isWhitespace() }.take(64) },
                    label = { Text(stringResource(S.string.pair_address_label)) },
                    supportingText = { Text(stringResource(S.string.pair_address_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Button(onClick = { onPair(target, address, code) }, enabled = ready, modifier = Modifier.fillMaxWidth().height(Dimens.buttonHeight)) {
                Text(stringResource(S.string.pair_connect), style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(Dimens.md))
        }
    }
}

/** Shows `AB3D9KQ2XYZ4` as `AB3D-9KQ2-XYZ4`, like the computer, while the field holds the raw code. */
private object GroupedCode : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val shown = raw.chunked(4).joinToString("-")
        return TransformedText(
            AnnotatedString(shown),
            object : OffsetMapping {
                override fun originalToTransformed(offset: Int) = offset + (if (offset == 0) 0 else (offset - 1) / 4)
                override fun transformedToOriginal(offset: Int) = (offset - offset / 5).coerceIn(0, raw.length)
            },
        )
    }
}

@Composable
private fun Working(name: String) {
    Column(Modifier.fillMaxSize().padding(Dimens.xxl), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        ContainedLoadingIndicator(Modifier.size(Dimens.illustration))
        Spacer(Modifier.height(Dimens.xxl))
        Text(stringResource(S.string.pair_working, name), style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Dimens.sm))
        Text(stringResource(S.string.pair_working_detail), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Result(
    icon: ImageVector,
    title: String,
    body: String,
    fingerprint: String?,
    positive: Boolean,
    action: String,
    secondaryAction: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    onAction: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val status = LocalStatusColors.current
    Scaffold(
        bottomBar = {
            Surface(color = cs.surface) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = Dimens.screen, vertical = Dimens.md),
                    verticalArrangement = Arrangement.spacedBy(Dimens.sm),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (secondaryAction != null && onSecondaryAction != null) {
                        TextButton(onClick = onSecondaryAction) {
                            Text(secondaryAction, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    Button(
                        onClick = onAction,
                        modifier = Modifier.widthIn(max = Dimens.maxContent).fillMaxWidth().height(Dimens.buttonHeight),
                    ) {
                        Text(action, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .widthIn(max = Dimens.maxContent)
                    .verticalScroll(rememberScrollState())
                    .padding(Dimens.xxl),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ShapeIcon(
                    icon,
                    size = Dimens.illustration,
                    container = if (positive) status.successContainer else cs.errorContainer,
                    tint = if (positive) status.onSuccessContainer else cs.onErrorContainer,
                )
                Spacer(Modifier.height(Dimens.xl))
                Text(title, style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center)
                Spacer(Modifier.height(Dimens.sm))
                Text(body, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, textAlign = TextAlign.Center)
                if (fingerprint != null) {
                    Spacer(Modifier.height(Dimens.xl))
                    Surface(shape = MaterialTheme.shapes.large, color = cs.surfaceContainerHigh) {
                        Text(
                            fingerprint,
                            style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace, letterSpacing = 1.sp),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = Dimens.xl, vertical = Dimens.md),
                        )
                    }
                }
            }
        }
    }
}
