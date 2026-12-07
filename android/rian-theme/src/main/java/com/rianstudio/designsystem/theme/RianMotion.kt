// RianStudio · motion for material3 1.5.0-beta02+. Use this file OR stable/RianMotion.kt, not both.

package com.rianstudio.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.ui.Modifier

/** MaterialTheme with the M3 Expressive motion scheme, so stock components animate with the brand springs. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun RianMaterialTheme(colorScheme: ColorScheme, expressiveMotion: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = colorScheme,
        motionScheme = if (expressiveMotion) MotionScheme.expressive() else MotionScheme.standard(),
        shapes = RianShapes,
        typography = RianTypography,
        content = content,
    )
}

/**
 * The one task in progress, as a bar: M3 Expressive wavy progress in the signal colour. Same signature in
 * stable/RianMotion.kt (plain linear bar on 1.4), so screens compile on both versions.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RianProgressBar(progress: () -> Float, modifier: Modifier = Modifier) {
    LinearWavyProgressIndicator(
        progress = progress, modifier = modifier,
        color = RianDefaults.progress, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    )
}
