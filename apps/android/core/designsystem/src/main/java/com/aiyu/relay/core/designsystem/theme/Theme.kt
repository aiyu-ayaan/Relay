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

/** "Connected" green, which the M3 scheme has no role for (doc 10 §1). */
val LocalStatusColors = staticCompositionLocalOf { StatusLight }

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
        MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), typography = Typography(), content = content)
    }
}
