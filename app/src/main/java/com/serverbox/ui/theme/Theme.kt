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
 * "Nyx" (noche): canvas ciruela casi negro, superficies lavanda muy oscurecida y acento
 * orquidea saturado. El menta de la marca original no se pierde: pasa a `tertiary` y sigue
 * significando "en linea / sistema", que es lo que importaba visualmente.
 *
 * Se eligio el matiz en OKLCH (312°) comparando a ojo tres candidatos y descartando el
 * violeta azulado: su tono y croma son los del esquema baseline de Material 3 (#D0BCFF),
 * que es el color que delata un tema generado sin decision detras.
 *
 * Los 30 roles del esquema Material 3 están definidos explícitamente. No se heredan los
 * valores por defecto de `darkColorScheme()` porque son de la paleta púrpura baseline:
 * cualquier componente que consuma `surfaceContainer`, `outlineVariant`, `tertiary` o
 * `inverse*` acababa pintando en violeta sobre el negro menta de la app.
 *
 * La paleta es tonal: se generó en OKLCH sobre el matiz del verde de marca (147.5°) y los
 * roles de superficie usan su variante de muy bajo croma. Los números de tono siguen las
 * convenciones de Material 3 en modo oscuro (primary 80, container 30, onContainer 90) con
 * `background` en tono 0 para mantener el canvas negro deliberado.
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
 * Radios por rol de componente. Antes cada pantalla declaraba el suyo (20, 22 y 24 dp para
 * la misma tarjeta, y 14 dp repetido 20 veces), así que el radio dependía de la pantalla.
 */
private val ServerBoxShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * Escala Material 3 con los pesos de la spec: 400 en display/headline/body, 500 en
 * title/label. La UI fijaba un `fontWeight` explícito en ~68 llamadas por encima de la
 * escala (57 de ellos Bold), así que el peso había dejado de señalar jerarquía: todo pesaba
 * igual. Las llamadas ya no tienen que tocar el peso, solo elegir el rol.
 */
/**
 * Google Sans en lugar de la SansSerif del sistema: es la que se lleva bien con la curva
 * cerrada de los contenedores. Solo se empaquetan Regular y Medium, que son los dos pesos
 * que usa la escala; la familia esta bajo SIL OFL (ver app/licenses).
 */
private val GoogleSans = FontFamily(
    Font(R.font.google_sans_regular, FontWeight.Normal),
    Font(R.font.google_sans_medium, FontWeight.Medium),
)

/** Monoespacada de Google para la consola: el resto de la UI no es monoespacada y se nota. */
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
 * Forma de botón/chip totalmente redondeada (el rol `full` de Material 3, que `Shapes` no
 * expone como propiedad). Cada pantalla tenía su propia copia de esta constante.
 */
val PillShape = RoundedCornerShape(50)

@Composable
fun ServerBoxTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ServerBoxColors,
        shapes = ServerBoxShapes,
        typography = ServerBoxTypography,
    ) {
        // Material3 no provee un content color por defecto, así que un Text suelto fuera de
        // una Surface heredaría el negro de Compose y desaparecería sobre el canvas negro.
        CompositionLocalProvider(
            LocalContentColor provides ServerBoxColors.onBackground,
            content = content,
        )
    }
}
