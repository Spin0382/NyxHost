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
 * Ambient glow: two pools of light in the corners, top right and bottom left. Grey while the
 * server is stopped, brand colour while it runs.
 *
 * This is light behind the UI, not a blur: `Modifier.blur()` relies on `RenderEffect`, needs
 * API 31, and with `minSdk = 26` would draw nothing on Android 8-11 (the test phone is
 * Android 10), and on a console that updates in bursts it would be far too expensive on a
 * low-end GPU.
 *
 * Applied as a `Modifier` on the box that already exists instead of nesting a `Canvas`: one
 * less layout node and, above all, the two gradients are built once and reused. Inside a
 * `Canvas` two shaders were assigned on every draw pass.
 */
@Composable
fun Modifier.ambientGlow(
    active: Boolean,
    base: Color = MaterialTheme.colorScheme.background,
): Modifier {
    val scheme = MaterialTheme.colorScheme
    // With no server the light is grey and the brand colour stays out; on start it fills the
    // corners with the primary colour. Colour carries the state, so no label has to repeat it.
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
        // Order: base colour, glow, then content. Drawn after drawContent the glow would paint
        // over the cards.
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
            // Each gradient is clipped to its own circle box: painting both over the whole
            // canvas doubled full-screen fill on a low-end GPU, and outside the radius the
            // brush is already transparent, so the result is identical.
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
