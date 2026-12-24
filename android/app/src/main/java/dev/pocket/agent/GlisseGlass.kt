package dev.pocket.agent

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min

/**
 * Native Android Compose + AGSL port of Glisse (https://github.com/0kzh/glisse),
 * implementing Glisse's optical bevel refraction profile, directional key/fill specular
 * rim lighting, dark/light glass tokens, and tactile spring press physics.
 */
enum class GlisseVariant {
    /** Glisse regular frosted glass (`--lg-glass`) for docks, bars, buttons, and fields. */
    Regular,
    /** Glisse clear rim-bent glass (`--lg-glass-clear`) for lightweight overlays. */
    Clear,
    /** Glisse accent-filled glass (`--lg-fill`: #0091FF dark / #0088FF light). */
    Filled,
    /** Glisse floating selection lens pill inside tab bars / segmented controls (`--lg-lens`). */
    Lens,
    /** Glisse frosted surface (`--lg-surface`) for bottom sheets and dialogs. */
    Sheet
}

object GlisseTokens {
    // Direct color tokens from 0kzh/glisse src/styles.css
    val GlassDark = Color(0x9E282828)        // rgb(40 40 40 / 0.62)
    val GlassActiveDark = Color(0x9E464646)  // rgb(70 70 70 / 0.62)
    val GlassLight = Color(0xC8FFFFFF)       // rgb(255 255 255 / 0.78) calibrated for solid Android backdrops
    val GlassActiveLight = Color(0xDCECECF0) // rgb(236 236 240 / 0.86)
    val GlassClearDark = Color(0x24FFFFFF)   // rgb(255 255 255 / 0.14)
    val GlassClearLight = Color(0x38FFFFFF)  // rgb(255 255 255 / 0.22)
    val FillDark = Color(0xFF0091FF)         // --lg-fill (dark)
    val FillLight = Color(0xFF0088FF)        // --lg-fill (light)
    val LensDark = Color(0x1EFFFFFF)         // --lg-lens / --lg-selection (dark)
    val LensLight = Color(0x18000000)        // --lg-selection (light)
    val SurfaceDark = Color(0xE61C1C1F)      // rgb(28 28 31 / 0.90)
    val SurfaceLight = Color(0xEEFAFAFC)     // rgb(250 250 252 / 0.93)
    val EdgeDark = Color(0x1EFFFFFF)         // --lg-edge / --lg-surface-edge
    val EdgeLight = Color(0x18000000)        // --lg-edge (light)
}

/**
 * AGSL RuntimeShader porting Glisse's `src/internal/optics.ts` fragment math:
 * - Rounded-box SDF `edge`
 * - Smoothly turned outward bevel normal `out_`
 * - Convex bevel bend `pull = bend * (1.0 - sqrt((2.0 - x) * x))` with subtle chromatic split
 * - Upper-left key light `(-0.7071, -0.7071)` + lower-right fill echo `(+0.7071, +0.7071)`
 * - Under-finger radial specular glow `(touchX, touchY)`
 */
private const val GLISSE_AGSL_SHADER = """
uniform float2 uSize;
uniform float uRadius;
uniform float uDepth;
uniform float uBend;
uniform float uRimShine;
uniform float4 uTint;
uniform float4 uEdgeTint;
uniform float2 uTouch;
uniform float uPress;
uniform float uDark;

float sdfRoundBox(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - halfSize + float2(r);
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 fragCoord) {
    float2 halfSize = max(uSize * 0.5, float2(1.0));
    float r = clamp(uRadius, 1.0, min(halfSize.x, halfSize.y));
    float2 from = fragCoord - halfSize;
    float edge = sdfRoundBox(from, halfSize, r);

    // Outward bevel normal turned smoothly around corners (Glisse optics.ts)
    float turn = max(r, 1.0);
    float2 corner = abs(from) - halfSize + float2(turn);
    float2 outN = (corner.x > 0.0 && corner.y > 0.0)
        ? sign(from) * normalize(max(corner, float2(1e-4)))
        : (corner.x > corner.y ? float2(sign(from.x), 0.0) : float2(0.0, sign(from.y)));

    // Glisse bevel refraction profile: bend * (1 - sqrt((2 - x) * x))
    float x = clamp(-edge / max(uDepth, 1.0), 0.0, 1.0);
    float bevel = 1.0 - sqrt(max(0.0, (2.0 - x) * x));
    float pull = uBend * bevel;

    // Subtle internal optical luminance gradient + chromatic bevel edge dispersion
    float2 uv = fragCoord / max(uSize, float2(1.0));
    float diag = clamp(1.0 - (uv.x * 0.45 + uv.y * 0.55), 0.0, 1.0);
    float3 baseRgb = uTint.rgb;
    float ambientLift = mix(0.04, 0.11, diag) * (uDark > 0.5 ? 1.0 : 0.65);

    // Chromatic rim dispersion along the bent bevel (warm outer, cool inner)
    float3 chroma = float3(
        0.045 * bevel * clamp(dot(outN, float2(-0.8, -0.6)), 0.0, 1.0),
        0.030 * bevel * (1.0 - x),
        0.055 * bevel * clamp(dot(outN, float2(0.6, 0.8)), 0.0, 1.0)
    );
    float3 col = baseRgb + float3(ambientLift) + chroma * (0.65 + 0.35 * pull);

    // Glisse directional key (-0.7071, -0.7071) and fill (+0.7071, +0.7071) rim highlights
    float lineW = max(1.35, min(uSize.x, uSize.y) * 0.022);
    float glowW = max(6.5, uDepth * 0.58);
    float line = clamp(1.0 + edge / lineW, 0.0, 1.0);
    float glow = clamp(1.0 + edge / glowW, 0.0, 1.0);
    float key = clamp(dot(outN, float2(-0.7071, -0.7071)), 0.0, 1.0);
    float fill = clamp(dot(outN, float2(0.7071, 0.7071)), 0.0, 1.0);
    float lit = uRimShine * (0.30 + 0.70 * max(key, 0.60 * fill)) * max(line * line, 0.42 * glow * glow);

    // Under-finger Glisse interactive radial specular highlight (--lg-x / --lg-y)
    float touchDist = length(fragCoord - uTouch);
    float touchRadius = max(72.0, max(uSize.x, uSize.y) * 0.55);
    float touchGlow = uPress * (1.0 - smoothstep(0.0, touchRadius, touchDist)) * (uDark > 0.5 ? 0.16 : 0.12);

    // Hairline outer edge definition (--lg-edge)
    float hairline = clamp(1.0 + edge / 1.2, 0.0, 1.0) * uEdgeTint.a;
    col = mix(col, uEdgeTint.rgb, hairline * 0.6);
    col = clamp(col + float3(lit + touchGlow), 0.0, 1.0);

    float alpha = clamp(uTint.a + lit * 0.55 + touchGlow * 0.35, 0.0, 1.0);
    float mask = clamp(0.5 - edge, 0.0, 1.0);
    return half4(col * alpha * mask, alpha * mask);
}
"""

/**
 * Applies Glisse Liquid Glass (https://github.com/0kzh/glisse) to any Compose Modifier:
 * AGSL GPU optical bevel refraction + key/fill specular rim on Android 13+, with a matched
 * multi-layer Compose Canvas fallback on Android 8–12, plus Glisse's spring press grow physics.
 */
fun Modifier.glisseGlass(
    dark: Boolean,
    corner: Dp,
    variant: GlisseVariant = GlisseVariant.Regular,
    pressed: Boolean = false,
    touchX: Float = -1f,
    touchY: Float = -1f,
    interactiveScale: Boolean = true,
    topOnly: Boolean = false
): Modifier = composed {
    val pressProgress by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = tween(durationMillis = if (pressed) 110 else 220),
        label = "glissePress"
    )
    // Glisse press physics: gentle spring grow while pressed, snapping cleanly back on release.
    val scale by animateFloatAsState(
        targetValue = if (pressed && interactiveScale) 1.028f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = 460f
        ),
        label = "glisseScale"
    )

    val tint = when (variant) {
        GlisseVariant.Filled -> if (dark) GlisseTokens.FillDark else GlisseTokens.FillLight
        GlisseVariant.Clear -> if (dark) GlisseTokens.GlassClearDark else GlisseTokens.GlassClearLight
        GlisseVariant.Lens -> if (dark) GlisseTokens.LensDark else GlisseTokens.LensLight
        GlisseVariant.Sheet -> if (dark) GlisseTokens.SurfaceDark else GlisseTokens.SurfaceLight
        GlisseVariant.Regular -> when {
            pressed && dark -> GlisseTokens.GlassActiveDark
            pressed && !dark -> GlisseTokens.GlassActiveLight
            dark -> GlisseTokens.GlassDark
            else -> GlisseTokens.GlassLight
        }
    }

    val edgeTint = when (variant) {
        GlisseVariant.Filled -> Color(0x40FFFFFF)
        else -> if (dark) GlisseTokens.EdgeDark else GlisseTokens.EdgeLight
    }

    val rimShine = when (variant) {
        GlisseVariant.Filled -> 0.42f
        GlisseVariant.Lens -> if (dark) 0.24f else 0.34f
        GlisseVariant.Sheet -> if (dark) 0.16f else 0.26f
        GlisseVariant.Clear -> if (dark) 0.26f else 0.38f
        GlisseVariant.Regular -> if (dark) 0.22f else 0.36f
    }

    val shader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try { RuntimeShader(GLISSE_AGSL_SHADER) } catch (_: Throwable) { null }
        } else null
    }

    val shape = if (topOnly) RoundedCornerShape(topStart = corner, topEnd = corner) else RoundedCornerShape(corner)
    this
        .graphicsLayer {
            if (interactiveScale && scale != 1f) {
                scaleX = scale
                scaleY = scale
            }
        }
        .clip(shape)
        .drawBehind {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@drawBehind

            val rPx = min(corner.toPx(), min(w, h) * 0.5f)
            val tx = if (touchX >= 0f) touchX else w * 0.5f
            val ty = if (touchY >= 0f) touchY else h * 0.5f

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
                val depthPx = when (variant) {
                    GlisseVariant.Lens -> min(w, h) * 0.48f
                    GlisseVariant.Sheet -> 24.dp.toPx()
                    else -> min(20.dp.toPx(), min(w, h) * 0.42f)
                }
                shader.setFloatUniform("uSize", w, h)
                shader.setFloatUniform("uRadius", rPx)
                shader.setFloatUniform("uDepth", max(4f, depthPx))
                shader.setFloatUniform("uBend", if (variant == GlisseVariant.Lens) 1.35f else 1.0f)
                shader.setFloatUniform("uRimShine", rimShine + pressProgress * 0.08f)
                shader.setFloatUniform("uTint", tint.red, tint.green, tint.blue, tint.alpha)
                shader.setFloatUniform("uEdgeTint", edgeTint.red, edgeTint.green, edgeTint.blue, edgeTint.alpha)
                shader.setFloatUniform("uTouch", tx, ty)
                shader.setFloatUniform("uPress", pressProgress)
                shader.setFloatUniform("uDark", if (dark) 1f else 0f)
                drawRect(brush = ShaderBrush(shader), size = size)
            } else {
                // Matched API 26–32 Glisse optical fallback
                val cr = CornerRadius(rPx, rPx)
                drawRoundRect(color = tint, cornerRadius = cr, size = size)

                // Subtle diagonal internal glass gloss
                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color.White.copy(alpha = (if (dark) 0.10f else 0.24f) + pressProgress * 0.06f),
                            Color.Transparent,
                            Color.White.copy(alpha = if (dark) 0.04f else 0.12f)
                        ),
                        start = Offset.Zero,
                        end = Offset(w, h)
                    ),
                    cornerRadius = cr,
                    size = size
                )

                // Under-finger Glisse press glow
                if (pressProgress > 0.01f) {
                    drawRoundRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = pressProgress * (if (dark) 0.16f else 0.14f)),
                                Color.Transparent
                            ),
                            center = Offset(tx, ty),
                            radius = max(w, h) * 0.65f
                        ),
                        cornerRadius = cr,
                        size = size
                    )
                }

                // Directional Glisse key (-45°) & fill (+135°) specular rim
                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color.White.copy(alpha = rimShine * 0.95f),
                            edgeTint,
                            Color.White.copy(alpha = rimShine * 0.55f)
                        ),
                        start = Offset.Zero,
                        end = Offset(w, h)
                    ),
                    cornerRadius = cr,
                    size = size,
                    style = Stroke(width = 1.dp.toPx())
                )
            }
        }
}
