package com.aiyu.relay

import android.graphics.Color
import android.net.Uri
import androidx.activity.SystemBarStyle
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.navigation.NavBackStackEntry
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigation.NavGraphBuilder
import com.aiyu.relay.core.designsystem.motion.LocalNavAnimatedVisibilityScope
import com.aiyu.relay.core.designsystem.motion.LocalSharedTransitionScope
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.aiyu.relay.core.data.PairOffer
import com.aiyu.relay.core.data.ThemeMode
import com.aiyu.relay.core.data.Vault
import com.aiyu.relay.core.data.parsePairUri
import com.aiyu.relay.core.designsystem.theme.RelayTheme
import com.aiyu.relay.core.link.LinkManager
import com.aiyu.relay.core.link.RelayService
import com.aiyu.relay.feature.devices.DevicesScreen
import com.aiyu.relay.feature.onboarding.OnboardingScreen
import com.aiyu.relay.feature.pairing.PairingRoute
import com.aiyu.relay.feature.media.MediaRemoteScreen
import com.aiyu.relay.feature.share.FilesScreen
import com.aiyu.relay.feature.settings.FeaturePermissionChips
import com.aiyu.relay.feature.settings.PermissionsFixCard
import com.aiyu.relay.feature.remote.RemoteScreen
import com.aiyu.relay.feature.settings.AboutScreen
import com.aiyu.relay.feature.settings.UpdatePrompt
import com.aiyu.relay.feature.settings.UpdatesScreen
import com.aiyu.relay.feature.settings.AcknowledgementsScreen
import com.aiyu.relay.feature.settings.NotifAllowListScreen
import com.aiyu.relay.feature.settings.PermissionsScreen
import com.aiyu.relay.feature.settings.SettingsScreen
import com.aiyu.relay.feature.settings.ThemeScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/** `drawable/splash_mark` runs 980ms from process start; onCreate is ~200ms in, so the first frame waits the rest. */
private const val SPLASH_MS = 780L

/** M3 shared-axis travel: a short shift, so the fade does most of the work. */
private val AXIS_SHIFT = 30.dp

/** How far the leaving screen shrinks during back, as in the system's predictive-back animation. */
private const val PREDICTIVE_SCALE = 0.9f

private val MORPH_ROUTES = setOf("onboarding", "pair")

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var vault: Vault
    @Inject lateinit var links: LinkManager

    /** A `relay://pair` link (debug builds only, see the debug manifest). */
    private var offer by mutableStateOf<PairOffer?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        val splashUntil = if (savedInstanceState == null) SystemClock.uptimeMillis() + SPLASH_MS else 0L
        splash.setKeepOnScreenCondition {
            vault.data.value == null || SystemClock.uptimeMillis() < splashUntil
        }
        enableEdgeToEdge()
        offer = intent.pairOffer()
        // Keep the service running whenever Relay is on and has someone to reach.
        lifecycleScope.launch {
            val d = vault.ready()
            if (d.enabled && d.computers.isNotEmpty()) RelayService.start(this@MainActivity)
        }
        setContent {
            val data by vault.data.collectAsStateWithLifecycle()
            val themeMode = data?.themeMode ?: ThemeMode.System
            val isDark = when (themeMode) {
                ThemeMode.System -> isSystemInDarkTheme()
                ThemeMode.Light -> false
                ThemeMode.Dark -> true
            }
            LaunchedEffect(isDark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { isDark },
                    navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { isDark },
                )
            }
            RelayTheme(dynamicColor = data?.dynamicColor ?: false, dark = isDark) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                    data?.let {
                        App(onboarded = it.onboarded)
                        if (it.onboarded) {
                            UpdatePrompt(it.updateChannel, it.skippedUpdate) { version -> vault.update { d -> d.copy(skippedUpdate = version) } }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Reset reconnect backoff on app resume (doc 05 §2).
        links.onAppForeground()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.pairOffer()?.let { offer = it }
    }

    private fun Intent.pairOffer(): PairOffer? = data?.toString()?.let(::parsePairUri)

    @OptIn(ExperimentalSharedTransitionApi::class)
    @Composable
    private fun App(onboarded: Boolean) {
        val nav = rememberNavController()
        val start = if (onboarded) "devices" else "onboarding"
        LaunchedEffect(offer) { if (offer != null && onboarded) nav.navigate("pair") { launchSingleTop = true } }
        val motion = MaterialTheme.motionScheme
        val enter = motion.defaultEffectsSpec<Float>()
        val exit = motion.fastEffectsSpec<Float>()
        val slide = motion.defaultSpatialSpec<IntOffset>()
        val axis = with(LocalDensity.current) { AXIS_SHIFT.roundToPx() }
        // Routes whose own shared element carries the motion (the FAB morph into Add a computer, the brand mark
        // from onboarding): the screens only cross-fade so the morph reads alone.
        fun AnimatedContentTransitionScope<NavBackStackEntry>.morph() =
            initialState.destination.route in MORPH_ROUTES || targetState.destination.route in MORPH_ROUTES
        SharedTransitionLayout {
            CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                // Everything else is hierarchical: M3 shared axis X, forward slides in from the end, back reverses.
                // NavHost seeks the pop pair with the predictive back gesture, so the preview follows the finger.
                NavHost(
                    nav,
                    startDestination = start,
                    enterTransition = {
                        if (morph()) fadeIn(enter) else slideInHorizontally(slide) { axis } + fadeIn(enter)
                    },
                    exitTransition = {
                        if (morph()) fadeOut(exit) else slideOutHorizontally(slide) { -axis } + fadeOut(exit)
                    },
                    popEnterTransition = {
                        if (morph()) fadeIn(enter) else slideInHorizontally(slide) { -axis } + fadeIn(enter)
                    },
                    // The leaving screen shrinks like a card as the back gesture pulls it away (M3 predictive back).
                    popExitTransition = {
                        if (morph()) {
                            fadeOut(exit)
                        } else {
                            scaleOut(motion.defaultSpatialSpec(), PREDICTIVE_SCALE) +
                                slideOutHorizontally(slide) { axis } + fadeOut(motion.slowEffectsSpec())
                        }
                    },
                ) {
                    screen("onboarding") {
                        OnboardingScreen(onDone = {
                            vault.update { it.copy(onboarded = true) }
                            nav.navigate("devices") { popUpTo("onboarding") { inclusive = true } }
                        })
                    }
                    screen("devices") {
                        DevicesScreen(
                            onAdd = { nav.navigate("pair") },
                            onSettings = { nav.navigate("settings") },
                            onFiles = { nav.navigate("files") },
                            onMedia = { id -> nav.navigate("media/${Uri.encode(id)}") },
                            onControl = { id -> nav.navigate("remote/${Uri.encode(id)}") },
                            banner = { PermissionsFixCard(onSeeAll = { nav.navigate("settings/permissions") }) },
                            chips = { FeaturePermissionChips() },
                        )
                    }
                    screen("pair") {
                        PairingRoute(offer, onClose = { paired ->
                            offer = null
                            if (paired) RelayService.start(this@MainActivity)
                            nav.popBackStack()
                        })
                    }
                    screen("settings") {
                        SettingsScreen(
                            onBack = { nav.popBackStack() },
                            onTheme = { nav.navigate("settings/theme") },
                            onNotifApps = { nav.navigate("settings/notifications") },
                            onPermissions = { nav.navigate("settings/permissions") },
                            onUpdates = { nav.navigate("settings/updates") },
                            onAbout = { nav.navigate("settings/about") },
                        )
                    }
                    screen("files") {
                        FilesScreen(onBack = { nav.popBackStack() })
                    }
                    screen("settings/theme") {
                        ThemeScreen(onBack = { nav.popBackStack() })
                    }
                    screen("settings/notifications") {
                        NotifAllowListScreen(onBack = { nav.popBackStack() })
                    }
                    screen("settings/permissions") {
                        PermissionsScreen(onBack = { nav.popBackStack() })
                    }
                    screen("settings/updates") {
                        UpdatesScreen(onBack = { nav.popBackStack() })
                    }
                    screen("settings/about") {
                        AboutScreen(
                            onBack = { nav.popBackStack() },
                            onOpenAcknowledgements = { nav.navigate("settings/about/acknowledgements") },
                        )
                    }
                    screen("settings/about/acknowledgements") {
                        AcknowledgementsScreen(onBack = { nav.popBackStack() })
                    }
                    composable("media/{id}") { entry ->
                        MediaRemoteScreen(entry.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() })
                    }
                    composable("remote/{id}") { entry ->
                        RemoteScreen(entry.arguments?.getString("id").orEmpty(), onBack = { nav.popBackStack() })
                    }
                }
            }
        }
    }

    /** A destination that hands its own visibility scope to shared-element modifiers in features. */
    private fun NavGraphBuilder.screen(route: String, content: @Composable () -> Unit) = composable(route) {
        CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) { content() }
    }
}
