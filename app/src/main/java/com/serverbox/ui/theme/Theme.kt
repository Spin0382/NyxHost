package com.serverbox.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.serverbox.R

/**
 * "Nyx" (night): near-black plum canvas, heavily darkened lavender surfaces and a saturated
 * orchid accent. The original brand mint is not lost: it moves to `tertiary` and keeps
 * meaning "online / system", which is what mattered visually.
 *
 * The hue was picked in OKLCH (312°) by eye over three candidates, discarding the blue
 * violet: its hue and chroma are those of the Material 3 baseline scheme (#D0BCFF), the
 * colour that gives away a theme generated without a decision behind it.
 *
 * All 30 Material 3 roles are set explicitly. The `darkColorScheme()` defaults are not
 * inherited because they come from the baseline purple palette: any component reading
 * `surfaceContainer`, `outlineVariant`, `tertiary` or `inverse*` ended up painting violet
 * over the app's mint-on-black.
 *
 * The palette is tonal: generated in OKLCH over the brand green hue (147.5°), and surface
 * roles use its very low chroma variant. Tone numbers follow Material 3 dark conventions
 * (primary 80, container 30, onContainer 90) with `background` at tone 0 to keep the
 * deliberate black canvas.
 */
private val ServerBoxColors = darkColorScheme(
    primary                  = Color(0xFFCB8CF1),
    onPrimary                = Color(0xFF250734),
    primaryContainer         = Color(0xFF3F1953),
    onPrimaryContainer       = Color(0xFFEFD6FF),

    secondary                = Color(0xFFCFBBDC),
    onSecondary              = Color(0xFF281C30),
    secondaryContainer       = Color(0xFF3F2D4A),
    onSecondaryContainer     = Color(0xFFE9D5F7),

    tertiary                 = Color(0xFF7ED58A),
    onTertiary               = Color(0xFF002508),
    tertiaryContainer        = Color(0xFF003C11),
    onTertiaryContainer      = Color(0xFFB1F1B8),

    error                    = Color(0xFFFFA096),
    onError                  = Color(0xFF3F0002),
    errorContainer           = Color(0xFF640508),
    onErrorContainer         = Color(0xFFFFD2CC),

    background               = Color(0xFF040008),
    onBackground             = Color(0xFFF1ECF4),
    surface                  = Color(0xFF100617),
    onSurface                = Color(0xFFF1ECF4),
    surfaceVariant           = Color(0xFF231829),
    onSurfaceVariant         = Color(0xFFC0B6C6),

    surfaceDim               = Color(0xFF020004),
    surfaceBright            = Color(0xFF43384A),
    surfaceContainerLowest   = Color(0xFF07010C),
    surfaceContainerLow      = Color(0xFF0A0210),
    surfaceContainer         = Color(0xFF130819),
    surfaceContainerHigh     = Color(0xFF1E1325),
    surfaceContainerHighest  = Color(0xFF2A1F30),

    outline                  = Color(0xFF857C8C),
    outlineVariant           = Color(0xFF3D3443),

    inverseSurface           = Color(0xFFEEE9F1),
    inverseOnSurface         = Color(0xFF170C1E),
    inversePrimary           = Color(0xFF6B3E85),
    scrim                    = Color(0xFF000000),
)

/**
 * Corner radii per component role. Each screen used to declare its own (20, 22 and 24 dp for
 * the same card, 14 dp repeated 20 times), so the radius depended on the screen.
 */
private val ServerBoxShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * Material 3 scale with the weights from the spec: 400 on display/headline/body, 500 on
 * title/label. The UI used to set an explicit `fontWeight` in ~68 calls over the scale
 * (57 of them Bold), so weight had stopped signalling hierarchy: everything weighed the
 * same. Calls no longer touch the weight, they just pick the role.
 */
/**
 * Google Sans instead of the system SansSerif: it sits well with the closed corner curve of
 * the containers. Only Regular and Medium ship, the two weights the scale uses; the family
 * is under SIL OFL (see app/licenses).
 */
private val GoogleSans = FontFamily(
    Font(R.font.google_sans_regular, FontWeight.Normal),
    Font(R.font.google_sans_medium, FontWeight.Medium),
)

/** Google monospace for the console: the rest of the UI is not monospace, and it shows. */
val GoogleSansCode = FontFamily(Font(R.font.google_sans_code_regular))

private fun style(
    weight: FontWeight,
    size: TextUnit,
    lineHeight: TextUnit,
    tracking: TextUnit,
) = TextStyle(
    fontFamily = GoogleSans,
    fontWeight = weight,
    fontSize = size,
    lineHeight = lineHeight,
    letterSpacing = tracking,
)

private val Norm = FontWeight.Normal
private val Med = FontWeight.Medium

private val ServerBoxTypography = Typography(
    displayLarge = style(Norm, 57.sp, 64.sp, (-0.25).sp),
    displayMedium = style(Norm, 45.sp, 52.sp, 0.sp),
    displaySmall = style(Norm, 36.sp, 44.sp, 0.sp),
    headlineLarge = style(Norm, 32.sp, 40.sp, 0.sp),
    headlineMedium = style(Norm, 28.sp, 36.sp, 0.sp),
    headlineSmall = style(Norm, 24.sp, 32.sp, 0.sp),
    titleLarge = style(Norm, 22.sp, 28.sp, 0.sp),
    titleMedium = style(Med, 16.sp, 24.sp, 0.15.sp),
    titleSmall = style(Med, 14.sp, 20.sp, 0.1.sp),
    bodyLarge = style(Norm, 16.sp, 24.sp, 0.5.sp),
    bodyMedium = style(Norm, 14.sp, 20.sp, 0.25.sp),
    bodySmall = style(Norm, 12.sp, 16.sp, 0.4.sp),
    labelLarge = style(Med, 14.sp, 20.sp, 0.1.sp),
    labelMedium = style(Med, 12.sp, 16.sp, 0.5.sp),
    labelSmall = style(Med, 11.sp, 16.sp, 0.5.sp),
)

/**
 * Fully rounded button/chip shape (Material 3's `full` role, which `Shapes` does not expose).
 * Every screen used to keep its own copy of this constant.
 */
val PillShape = RoundedCornerShape(50)

@Composable
fun ServerBoxTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ServerBoxColors,
        shapes = ServerBoxShapes,
        typography = ServerBoxTypography,
    ) {
        // Material3 ships no default content colour, so a bare Text outside a Surface would
        // inherit Compose's black and vanish on the black canvas.
        CompositionLocalProvider(
            LocalContentColor provides ServerBoxColors.onBackground,
            content = content,
        )
    }
}
