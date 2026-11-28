package com.serverbox.ui.theme

import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Fichas de movimiento de Material 3. El paquete `material3` de este BOM (1.2.1) aun no
 * expone `MotionScheme`, asi que las curvas se declaran aqui con los valores de la spec y se
 * usan explicitamente en las transiciones.
 */
object NyxMotion {
    /** Empieza y termina en pantalla. */
    val Emphasized: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** Entra en pantalla. */
    val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** Sale para siempre. */
    val EmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    /** Utilitaria: pequenos cambios de color, rellenos, elevacion. */
    val Standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** Sale temporalmente (vuelve en la misma interaccion). */
    val StandardAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 1f, 1f)

    /** Micro-interaccion. */
    const val DurationShort = 150

    /** Cambio pequeno de estado. */
    const val DurationSmall = 200

    /** Transicion estandar. */
    const val DurationMedium = 300

    /** Elemento que entra en pantalla. */
    const val DurationEnter = 400

    /** Transicion grande con enfasis. */
    const val DurationLarge = 500

    /** Duracion ajustada por la escala del sistema; 0 significa "sin animacion". */
    fun scaled(ms: Int, scale: Float): Int = if (scale <= 0f) 0 else (ms * scale).toInt()

    /**
     * Respeta la escala de animaciones del sistema. Un usuario con "Animaciones desactivadas"
     * en ajustes obtiene 0 y las transiciones se vuelven instantaneas en lugar de ignorar el
     * ajuste por completo.
     */
    @Composable
    fun durationScale(): Float {
        val context = LocalContext.current
        return remember(context) {
            val scale = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            if (scale.isNaN()) 1f else scale
        }
    }
}
