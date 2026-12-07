// RianStudio design system · Compose theme template (Android is native Material 3 Expressive).
// Copy into core/designsystem/theme/ together with RianColorSchemes.kt and ONE motion file:
//   RianMotion.kt         material3 1.5.0-beta02+ (MaterialTheme gets the M3 Expressive MotionScheme)
//   stable/RianMotion.kt  material3 1.4.x stable (no MotionScheme API; same springs via RianTheme.motion)
// Verified to compile with both: material3 1.5.0-beta02 and 1.4.0, Kotlin 2.1, AGP 8.11.

package com.rianstudio.designsystem.theme

import android.app.UiModeManager
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Shape
import com.kyant.capsule.ContinuousRoundedRectangle
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import app.rianstudio.norvel.design.R

// ---------------------------------------------------------------- Color
// The light/dark × contrast schemes are generated into RianColorSchemes.kt
// (see scripts/generate_color_schemes.mjs). Never hand-edit a color here.

/** Reads the Android 14+ system contrast setting (-1..1) and buckets it. */
@Composable
private fun systemContrastLevel(): ContrastLevel {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return ContrastLevel.Standard
    val uiModeManager = LocalContext.current.getSystemService(UiModeManager::class.java)
    val contrast = uiModeManager?.contrast ?: 0f
    return when {
        contrast >= 0.75f -> ContrastLevel.High
        contrast >= 0.25f -> ContrastLevel.Medium
        else -> ContrastLevel.Standard
    }
}

/** success / warning and the app's signal roles, which M3's ColorScheme does not have. */
val LocalRianColors = staticCompositionLocalOf { rianExtendedColors(dark = false) }

object RianTheme {
    /** RianTheme.colors.success, .warningContainer, .signal, .signalText, … */
    val colors: RianExtendedColors
        @Composable @ReadOnlyComposable get() = LocalRianColors.current

    /** Springs: RianTheme.motion.defaultSpatial(). Same values on material3 1.4 and 1.5. */
    val motion: RianMotion
        @Composable @ReadOnlyComposable get() = LocalRianMotion.current
}

// ---------------------------------------------------------------- One colour per app (6.0)
// primary is the app's theme colour (the main button, the selected state); primaryContainer and secondaryContainer
// are its soft tone (the home hero card, tonal buttons, the navigation indicator). Text and icons stay ink.
// The app's theme colour is the signal: it marks what is in progress, selected or switched on. Opt in with these.
// Inside the home hero card the meter uses `signalOnTint` instead, generated to read on the tinted card (6.2).

object RianDefaults {
    @Deprecated("primary is the theme colour since 6.0; use onSurface for neutral ink", ReplaceWith("MaterialTheme.colorScheme.onSurface"))
    val quiet: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurface

    /** Switch on = the theme colour (6.0). The M3 default already takes `primary`; kept so 5.x call sites compile. */
    @Composable fun switchColors() = SwitchDefaults.colors()
    /** The one thing in progress: `LinearProgressIndicator(color = RianDefaults.progress, trackColor = …surfaceContainerHighest)`. */
    val progress: Color
        @Composable @ReadOnlyComposable get() = RianTheme.colors.signal
    @Composable fun sliderColors() = SliderDefaults.colors()
    @Composable fun checkboxColors() = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primary, checkmarkColor = MaterialTheme.colorScheme.onPrimary)
    @Composable fun radioButtonColors() = RadioButtonDefaults.colors(selectedColor = MaterialTheme.colorScheme.primary)
    @Composable fun textButtonColors() = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)
    /** A single secondary action: an outlined capsule with ink text, so it never competes with the coloured main button. */
    @Composable fun outlinedButtonColors() = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
    @Composable fun textFieldColors() = OutlinedTextFieldDefaults.colors()

    /**
     * A top bar on the white page (5.2): the bar is the page's colour and turns card grey once content scrolls under it.
     * Use with `Scaffold(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest)`.
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable fun topAppBarColors() = TopAppBarDefaults.topAppBarColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    )

    @Composable fun hairlineBorder(alpha: Float = 1f) =
        BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = alpha))

    @Composable fun hazeBarStyle() = HazeStyle(
        backgroundColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        tint = HazeTint(MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.80f)),
        blurRadius = 20.dp,
    )
}

// ---------------------------------------------------------------- Motion
// M3 Expressive spring tokens. On material3 1.5+ they equal MaterialTheme.motionScheme; on 1.4 this
// is the only source. Spatial = position, size, shape; effects = colour, opacity (never bounce).

class RianMotion(expressive: Boolean) {
    private val damping = if (expressive) floatArrayOf(0.6f, 0.8f, 0.8f) else floatArrayOf(0.9f, 0.9f, 0.9f)
    private val stiffness = if (expressive) floatArrayOf(800f, 380f, 200f) else floatArrayOf(1400f, 700f, 300f)
    fun <T> fastSpatial(): FiniteAnimationSpec<T> = spring(damping[0], stiffness[0])
    fun <T> defaultSpatial(): FiniteAnimationSpec<T> = spring(damping[1], stiffness[1])
    fun <T> slowSpatial(): FiniteAnimationSpec<T> = spring(damping[2], stiffness[2])
    fun <T> fastEffects(): FiniteAnimationSpec<T> = spring(1f, 3800f)
    fun <T> defaultEffects(): FiniteAnimationSpec<T> = spring(1f, 1600f)
    fun <T> slowEffects(): FiniteAnimationSpec<T> = spring(1f, 800f)
}

val LocalRianMotion = staticCompositionLocalOf { RianMotion(expressive = true) }

// ---------------------------------------------------------------- Type
// Bundle the Roboto Flex variable font as res/font/roboto_flex.ttf and import your module's R.
// Chinese text falls back to the system Noto Sans CJK; no need to bundle a CJK font.

@OptIn(ExperimentalTextApi::class)
private fun flex(weight: Int, width: Float = 100f) = Font(
    resId = R.font.roboto_flex,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.width(width)),
)

val RianFont = FontFamily(flex(300), flex(400), flex(500), flex(600), flex(700))

/** Brand face: weight 800 at width 112. Brand moments only (the top of About); page titles use headlineMedium. */
val RianFontEmphasized = FontFamily(flex(800, 112f))

/**
 * Numeral face (6.1): the wordmark's width (112) at 600 for readouts and at 400 for the figures on a ruler. The brand's
 * mark inside the app is how a number looks. Readouts on a hero card or a result screen only — numbers in list rows
 * stay in the body face, where the wider digits would squeeze the text beside them.
 */
val RianFontMetric = FontFamily(flex(400, 112f), flex(600, 112f))

/** Brand text styles that M3's type scale does not have. Everything else is MaterialTheme.typography. */
object RianType {
    /**
     * Machine values (the technical voice): file sizes, page counts, times, versions, codes, hashes. Monospace with
     * tabular figures. Bundle Roboto Mono as res/font/roboto_mono.ttf and swap FontFamily.Monospace for it if you want
     * the same face on every device.
     */
    val mono = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight(400), fontSize = 14.sp, lineHeight = 20.sp, fontFeatureSettings = "tnum")  // lint-allow: monospace (the machine-value token)
    /** Section labels ("RECENT", "TOOLS"): monospace 11, semibold, tracked; upper-case the string yourself. */
    val label = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight(600), fontSize = 11.sp, lineHeight = 16.sp, letterSpacing = 0.06.em)  // lint-allow: monospace (the label token)
}

/**
 * The M3 type scale (Android is native M3 Expressive; iOS keeps its own text styles) in Roboto Flex at normal width.
 * Headlines are the emphasized weight (600): the large top app bar title is headlineMedium.
 */
val RianTypography = Typography().run {
    copy(
        // Brand moments only (the top of About): Roboto Flex 800 wide.
        displayLarge = TextStyle(fontFamily = RianFontEmphasized, fontWeight = FontWeight(800), fontSize = 57.sp, lineHeight = 60.sp, letterSpacing = (-0.035).em),
        displaySmall = TextStyle(fontFamily = RianFontEmphasized, fontWeight = FontWeight(800), fontSize = 40.sp, lineHeight = 44.sp, letterSpacing = (-0.035).em),
        headlineLarge = headlineLarge.copy(fontFamily = RianFont, fontWeight = FontWeight(600)),
        headlineMedium = headlineMedium.copy(fontFamily = RianFont, fontWeight = FontWeight(600)),
        headlineSmall = headlineSmall.copy(fontFamily = RianFont, fontWeight = FontWeight(600)),
        titleLarge = titleLarge.copy(fontFamily = RianFont, fontWeight = FontWeight(500)),
        titleMedium = titleMedium.copy(fontFamily = RianFont, fontWeight = FontWeight(600)),
        titleSmall = titleSmall.copy(fontFamily = RianFont, fontWeight = FontWeight(600)),
        bodyLarge = bodyLarge.copy(fontFamily = RianFont),
        bodyMedium = bodyMedium.copy(fontFamily = RianFont),
        bodySmall = bodySmall.copy(fontFamily = RianFont),
        labelLarge = labelLarge.copy(fontFamily = RianFont, fontWeight = FontWeight(600)),
        labelMedium = labelMedium.copy(fontFamily = RianFont, fontWeight = FontWeight(600)),
        labelSmall = labelSmall.copy(fontFamily = RianFont, fontWeight = FontWeight(600)),
    )
}

// ---------------------------------------------------------------- Shape
// The M3 Expressive corner scale. Buttons, FABs' pill variants, switches and the navigation indicator stay
// fully rounded (the component defaults); there are no organic shapes (no MaterialShapes cookies or flowers).

val RianShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** Large photos, illustrations and the readout card; small ones use CircleShape. */
val MediaShape: Shape = ContinuousRoundedRectangle(24.dp)

/** Page margin on phones; 24 on medium and expanded windows. */
val RianMargin = 16.dp

/**
 * M3 Expressive segmented list: items of one group are separate containers 2 dp apart, the outer corners smooth (18),
 * the inner ones subtle (6), with G² continuous curvature via Capsule.
 */
fun rianSegmentShape(index: Int, count: Int): Shape {
    val outer = 18.dp
    val inner = 6.dp
    return ContinuousRoundedRectangle(
        topStart = if (index == 0) outer else inner,
        topEnd = if (index == 0) outer else inner,
        bottomStart = if (index == count - 1) outer else inner,
        bottomEnd = if (index == count - 1) outer else inner,
    )
}

// ---------------------------------------------------------------- Theme

@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
private fun supportsDynamicColor() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/**
 * @param product the RianStudio app: Studio's signal is signal orange; each tool brings its own theme colour
 *   (RianTheme.colors.signal*) and the tertiary built from it. Since 6.0 the theme colour is also the primary: the main button and the selected state.
 * @param followWallpaper user opt-in to Material You; off by default because Ink and
 *   signal orange are the brand.
 * @param contrast follows the system contrast setting (Android 14+) by default.
 * @param expressiveMotion product screens use the expressive springs (slight bounce);
 *   pass false for dense, tool-like screens.
 */
@Composable
fun RianTheme(
    product: Product = Product.Studio,
    darkTheme: Boolean = isSystemInDarkTheme(),
    followWallpaper: Boolean = false,
    contrast: ContrastLevel = systemContrastLevel(),
    expressiveMotion: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        followWallpaper && supportsDynamicColor() -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        else -> rianColorScheme(darkTheme, contrast, product)
    }
    CompositionLocalProvider(
        LocalRianColors provides rianExtendedColors(darkTheme, contrast, product),
        LocalRianMotion provides RianMotion(expressiveMotion),
    ) {
        RianMaterialTheme(colorScheme, expressiveMotion, content)  // from RianMotion.kt (1.5) or stable/RianMotion.kt (1.4)
    }
}

// ---------------------------------------------------------------- Paper (5.2)

/**
 * The one resting shadow: paper lying on the white page (document thumbnails, folder pictures, reader pages).
 * Cards, lists and buttons stay flat. In dark mode a shadow can't show, so the paper gets a hairline instead.
 * Single secondary buttons are `OutlinedButton` (an outlined capsule), not tonal: grey fill reads as a disabled primary.
 */
@Composable
fun Modifier.rianPaperShadow(width: Dp, shape: Shape = RoundedCornerShape(4.dp)): Modifier {
    val colors = MaterialTheme.colorScheme
    return if (colors.surface.luminance() < 0.5f) {
        border(0.5.dp, colors.outlineVariant, shape)
    } else {
        // lint-allow: resting-shadow (paper on the white page)
        shadow(elevation = (width * 0.07f).coerceAtLeast(2.dp), shape = shape, ambientColor = Color.Black.copy(alpha = 0.14f), spotColor = Color.Black.copy(alpha = 0.14f))
    }
}
