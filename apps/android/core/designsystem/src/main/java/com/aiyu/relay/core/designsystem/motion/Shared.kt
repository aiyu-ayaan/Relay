package com.aiyu.relay.core.designsystem.motion

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SharedTransitionScope.ResizeMode.Companion.RemeasureToBounds
import androidx.compose.animation.SharedTransitionScope.ResizeMode.Companion.scaleToBounds
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape

/**
 * Shared-element motion. `:app` wraps its NavHost in a `SharedTransitionLayout`
 * and provides both scopes; features only use the modifiers below and
 * [SharedKeys], so they never depend on each other. Without the scopes
 * (previews, tests) the modifiers do nothing.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }

/** The destination's own `AnimatedVisibilityScope` (a nav `composable` or an `AnimatedContent` step). */
val LocalNavAnimatedVisibilityScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

object SharedKeys {
    /** Brand mark: onboarding hero to the empty Your devices hero. */
    const val BRAND = "relay.brand"
    /** Onboarding's primary button to the empty state's Add a computer button. */
    const val CTA = "relay.cta"
    /** Add a computer FAB to the Add a computer screen (container transform). */
    const val ADD = "relay.add"
    /** Settings action to the Settings screen (container transform). */
    const val SETTINGS = "relay.settings"
    const val SCAN = "relay.pair.scan"
    const val CODE = "relay.pair.code"
}

/**
 * A container transform between two layouts that stand for the same thing (a
 * FAB and the screen it opens). Bounds follow the spatial spring, contents
 * cross-fade on the effects spring, both from `MaterialTheme.motionScheme`.
 * Small controls ([scaleContent]) scale their content instead of re-laying it
 * out, so a button label never wraps mid-morph; screens remeasure.
 */
@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Modifier.relaySharedBounds(
    key: String,
    shape: Shape = RectangleShape,
    visibility: AnimatedVisibilityScope? = LocalNavAnimatedVisibilityScope.current,
    scaleContent: Boolean = false,
): Modifier {
    val scope = LocalSharedTransitionScope.current ?: return this
    val vis = visibility ?: return this
    val motion = MaterialTheme.motionScheme
    // Container transforms usually end screen-sized: M3 gives large spatial changes the slow spring.
    val spatial = motion.slowSpatialSpec<Rect>()
    val effects = motion.defaultEffectsSpec<Float>()
    return with(scope) {
        this@relaySharedBounds.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = vis,
            enter = fadeIn(effects),
            exit = fadeOut(effects),
            boundsTransform = BoundsTransform { _, _ -> spatial },
            resizeMode = if (scaleContent) scaleToBounds() else RemeasureToBounds,
            clipInOverlayDuringTransition = OverlayClip(shape),
        )
    }
}

/** The same element on both screens (the brand mark): it moves and resizes without a cross-fade. */
@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Modifier.relaySharedElement(
    key: String,
    visibility: AnimatedVisibilityScope? = LocalNavAnimatedVisibilityScope.current,
): Modifier {
    val scope = LocalSharedTransitionScope.current ?: return this
    val vis = visibility ?: return this
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<Rect>()
    return with(scope) {
        this@relaySharedElement.sharedElement(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = vis,
            boundsTransform = BoundsTransform { _, _ -> spatial },
        )
    }
}
