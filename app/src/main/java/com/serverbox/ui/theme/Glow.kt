package com.serverbox.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement

/**
 * Halo ambiental: dos manchas de luz en las esquinas, arriba a la derecha y abajo a la
 * izquierda. Gris con el servidor parado, color de marca cuando esta en marcha.
 *
 * Es luz detras de la interfaz, no desenfoque: `Modifier.blur()` se apoya en `RenderEffect`
 * y exige API 31, asi que con `minSdk = 26` no pintaria nada en Android 8-11 (el movil de
 * pruebas es Android 10) y sobre una consola que se actualiza a rafagas seria carisimo en un
 * gama baja.
 *
 * Se aplica como `Modifier` sobre la caja que ya existe en lugar de montar un `Canvas` hijo:
 * un nodo de layout menos y, sobre todo, los dos degradados se construyen una vez y se
 * reutilizan. Dentro de un `Canvas` se asignaban dos shaders en cada pasada de dibujado.
 */
@Composable
fun Modifier.ambientGlow(
    active: Boolean,
    base: Color = MaterialTheme.colorScheme.background,
): Modifier {
    val scheme = MaterialTheme.colorScheme
    // Sin servidor la luz es gris y la marca no aparece; al encender se llenan las esquinas
    // del color principal. El color lleva el estado, no hay que duplicarlo en una etiqueta.
    val tint by animateColorAsState(
        targetValue = if (active) scheme.primary else scheme.outline,
        animationSpec = tween(
            durationMillis = NyxMotion.scaled(NyxMotion.DurationLarge, 1f),
            easing = NyxMotion.Standard,
        ),
        label = "ambientGlowTint",
    )
    return this then GlowElement(base, tint, if (active) 0.34f else 0.26f)
}

private class GlowElement(
    private val base: Color,
    private val tint: Color,
    private val strength: Float,
) : ModifierNodeElement<GlowNode>() {
    override fun create() = GlowNode(base, tint, strength)

    override fun update(node: GlowNode) {
        node.base = base
        node.tint = tint
        node.strength = strength
    }

    override fun equals(other: Any?): Boolean = other is GlowElement &&
        other.base == base && other.tint == tint && other.strength == strength

    override fun hashCode(): Int = (31 * base.hashCode() + tint.hashCode()) * 31 + strength.hashCode()
}

private class GlowNode(
    var base: Color,
    var tint: Color,
    var strength: Float,
) : DrawModifierNode, Modifier.Node() {
    private var cacheTint: Color? = null
    private var cacheStrength = Float.NaN
    private var cacheSize = Size.Unspecified
    private var cornerA: Brush? = null
    private var cornerB: Brush? = null
    private var boxA = Rect.Zero
    private var boxB = Rect.Zero

    override fun ContentDrawScope.draw() {
        // Orden: color base, halo y despues el contenido. Si el halo se dibujara despues de
        // drawContent pintaria por encima de las tarjetas.
        drawRect(base)
        var a = cornerA
        var b = cornerB
        if (a == null || b == null || cacheTint != tint || cacheStrength != strength || cacheSize != size) {
            val w = size.width
            val h = size.height
            a = Brush.radialGradient(
                colors = listOf(tint.copy(alpha = strength), Color.Transparent),
                center = Offset(w * 1.02f, h * 0.02f),
                radius = w * 0.90f,
            )
            b = Brush.radialGradient(
                colors = listOf(tint.copy(alpha = strength * 0.85f), Color.Transparent),
                center = Offset(-w * 0.04f, h * 0.66f),
                radius = w,
            )
            // Cada degradado se recorta a la caja de su circulo: pintar los dos sobre todo el
            // lienzo duplicaba el relleno de pantalla completa en una GPU de gama baja, y
            // fuera del radio el pincel ya es transparente, asi que el resultado es identico.
            val rA = w * 0.90f
            val cxA = w * 1.02f
            val cyA = h * 0.02f
            boxA = Rect(
                left = (cxA - rA).coerceAtLeast(0f),
                top = (cyA - rA).coerceAtLeast(0f),
                right = (cxA + rA).coerceAtMost(w),
                bottom = (cyA + rA).coerceAtMost(h),
            )
            val rB = w
            val cxB = -w * 0.04f
            val cyB = h * 0.66f
            boxB = Rect(
                left = (cxB - rB).coerceAtLeast(0f),
                top = (cyB - rB).coerceAtLeast(0f),
                right = (cxB + rB).coerceAtMost(w),
                bottom = (cyB + rB).coerceAtMost(h),
            )
            cornerA = a
            cornerB = b
            cacheTint = tint
            cacheStrength = strength
            cacheSize = size
        }
        drawRect(a, boxA.topLeft, boxA.size)
        drawRect(b, boxB.topLeft, boxB.size)
        drawContent()
    }

    override fun onDetach() {
        cornerA = null
        cornerB = null
        cacheSize = Size.Unspecified
    }
}
