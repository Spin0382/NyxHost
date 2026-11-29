package com.serverbox.ui.theme

import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Material 3 motion tokens. This material3 BOM (1.2.1) does not expose `MotionScheme` yet, so
 * the curves live here with the spec values and transitions use them by name.
 */
object NyxMotion {
    val Emphasized: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    val EmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

    val Standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    val StandardAccelerate: Easing = CubicBezierEasing(0.3f, 0f, 1f, 1f)

    const val DurationShort = 150

    const val DurationSmall = 200

    const val DurationMedium = 300

    const val DurationEnter = 400

    const val DurationLarge = 500

    /** Duration adjusted by the system scale; 0 means "no animation". */
    fun scaled(ms: Int, scale: Float): Int = if (scale <= 0f) 0 else (ms * scale).toInt()

    /**
     * Follows the system animation scale. With "Animations off" in settings this returns 0 and
     * transitions become instant instead of ignoring the setting altogether.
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
