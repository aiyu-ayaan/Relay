package com.aiyu.relay.core.designsystem.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** "Connected" green, which the M3 scheme has no role for (doc 10 §1). */
val LocalStatusColors = staticCompositionLocalOf { StatusLight }

/**
 * M3 Expressive type scale with distinct visual weight hierarchy (doc 10 §2).
 *
 * Material3's default `TypographyTokens` leaves display, headline, and titleLarge
 * emphasized styles at `FontWeight.Medium` (500), which renders nearly identical to
 * regular weight on Android's Roboto. Promoting emphasized display/headline/title
 * roles to `Bold` (700) and baseline headlines to `SemiBold` (600) gives crisp hierarchy.
 */
private val RelayTypography: Typography = run {
    val base = Typography()
    Typography(
        displayLarge = base.displayLarge,
        displayMedium = base.displayMedium,
        displaySmall = base.displaySmall,
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Medium),
        titleMedium = base.titleMedium,
        titleSmall = base.titleSmall,
        bodyLarge = base.bodyLarge,
        bodyMedium = base.bodyMedium,
        bodySmall = base.bodySmall,
        labelLarge = base.labelLarge,
        labelMedium = base.labelMedium,
        labelSmall = base.labelSmall,
        displayLargeEmphasized = base.displayLargeEmphasized.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        displayMediumEmphasized = base.displayMediumEmphasized.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.25).sp),
        displaySmallEmphasized = base.displaySmallEmphasized.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.25).sp),
        headlineLargeEmphasized = base.headlineLargeEmphasized.copy(fontWeight = FontWeight.Bold),
        headlineMediumEmphasized = base.headlineMediumEmphasized.copy(fontWeight = FontWeight.Bold),
        headlineSmallEmphasized = base.headlineSmallEmphasized.copy(fontWeight = FontWeight.Bold),
        titleLargeEmphasized = base.titleLargeEmphasized.copy(fontWeight = FontWeight.Bold),
        titleMediumEmphasized = base.titleMediumEmphasized.copy(fontWeight = FontWeight.Bold),
        titleSmallEmphasized = base.titleSmallEmphasized.copy(fontWeight = FontWeight.Bold),
        bodyLargeEmphasized = base.bodyLargeEmphasized.copy(fontWeight = FontWeight.SemiBold),
        bodyMediumEmphasized = base.bodyMediumEmphasized.copy(fontWeight = FontWeight.SemiBold),
        bodySmallEmphasized = base.bodySmallEmphasized.copy(fontWeight = FontWeight.SemiBold),
        labelLargeEmphasized = base.labelLargeEmphasized.copy(fontWeight = FontWeight.Bold),
        labelMediumEmphasized = base.labelMediumEmphasized.copy(fontWeight = FontWeight.Bold),
        labelSmallEmphasized = base.labelSmallEmphasized.copy(fontWeight = FontWeight.Bold),
    )
}

/** Relay's theme: generated violet scheme, or wallpaper colours when [dynamicColor] (minSdk 31 always has them). */
@Composable
fun RelayTheme(dynamicColor: Boolean = false, dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val scheme = when {
        dynamicColor && dark -> dynamicDarkColorScheme(ctx)
        dynamicColor -> dynamicLightColorScheme(ctx)
        dark -> RelayDark
        else -> RelayLight
    }
    CompositionLocalProvider(LocalStatusColors provides if (dark) StatusDark else StatusLight) {
        MaterialExpressiveTheme(
            colorScheme = scheme,
            motionScheme = MotionScheme.expressive(),
            typography = RelayTypography,
            content = content,
        )
    }
}
