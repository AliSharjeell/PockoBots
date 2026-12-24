package dev.pocket.agent

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Native Android View rendering both BuaBot open-bot-avatar characters (21 SVG shapes)
 * and classic Bloub shapes with Flat, Fluffy (3D plush fur), and Glass (3D translucent crystal)
 * materials, adjustable 3D depth (0..14), and expressive animated eyes.
 */
class BloubView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var shapeId: String = "cat"
        set(value) {
            if (field != value) {
                field = value
                invalidateBodyCache()
                invalidate()
            }
        }

    var colorHex: String = "#ff6a1a"
        set(value) {
            if (field != value) {
                field = value
                invalidateBodyCache()
                invalidate()
            }
        }

    var expressionId: String = "heureux"
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var materialId: String = "flat"
        set(value) {
            val normalized = when (value.lowercase()) {
                "fluffy" -> "fluffy"
                "glass" -> "glass"
                else -> "flat"
            }
            if (field != normalized) {
                field = normalized
                invalidateBodyCache()
                invalidate()
            }
        }

    var depthLevel: Int = 7
        set(value) {
            val clamped = value.coerceIn(0, 14)
            if (field != clamped) {
                field = clamped
                invalidateBodyCache()
                invalidate()
            }
        }

    var workBlink: Float = 1f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Parses legacy `bloub:shape:expr` and extended `bloub:shape:expr:material:depth`. */
    fun applyAvatarSpec(spec: String?, accentHex: String?) {
        val accent = if (!accentHex.isNullOrBlank()) accentHex else "#3b93f0"
        colorHex = accent
        if (spec != null && spec.startsWith("bloub:")) {
            val parts = spec.split(":")
            shapeId = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "cercle"
            expressionId = parts.getOrNull(2)?.takeIf { it.isNotBlank() } ?: "neutre"
            materialId = parts.getOrNull(3)?.takeIf { it.isNotBlank() } ?: "flat"
            depthLevel = parts.getOrNull(4)?.toIntOrNull()?.coerceIn(0, 14) ?: 7
        }
    }

    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(215, 255, 255, 255)
    }

    private var cachedBody: Bitmap? = null
    private var cacheKey: String = ""
    private var eyeCenterX: Float = 0f
    private var eyeCenterY: Float = 0f
    private var eyeScaleRadius: Float = 0f
    private var eyeSpacingPx: Float = 0f

    private fun invalidateBodyCache() {
        cachedBody?.recycle()
        cachedBody = null
        cacheKey = ""
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        invalidateBodyCache()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        val key = "$w:$h:$shapeId:$colorHex:$materialId:$depthLevel:$paddingLeft:$paddingTop:$paddingRight:$paddingBottom"
        if (cachedBody == null || cacheKey != key) {
            rebuildBodyCache(w, h)
            cacheKey = key
        }

        cachedBody?.let { bmp ->
            canvas.drawBitmap(bmp, 0f, 0f, null)
        }

        val parsedColor = parseColorSafe(colorHex)
        val luminance = ColorUtils.calculateLuminance(parsedColor)
        // BuaBot fluffy/glass avatars use crisp dark eyes on bright/saturated colors and bright eyes on dark Ink.
        eyePaint.color = when {
            materialId == "fluffy" || materialId == "glass" ->
                if (luminance > 0.14) 0xFF151518.toInt() else 0xFFF8FAFC.toInt()
            else ->
                if (luminance > 0.55) 0xFF0A0A0C.toInt() else 0xFFFFFFFF.toInt()
        }

        canvas.save()
        canvas.scale(1f, workBlink, eyeCenterX, eyeCenterY)
        drawEyes(canvas, eyeCenterX, eyeCenterY, eyeScaleRadius, eyeSpacingPx)
        canvas.restore()
    }

    private fun rebuildBodyCache(w: Int, h: Int) {
        invalidateBodyCache()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)

        val availW = (w - paddingLeft - paddingRight).coerceAtLeast(1).toFloat()
        val availH = (h - paddingTop - paddingBottom).coerceAtLeast(1).toFloat()
        val size = min(availW, availH)
        val marginFrac = when (materialId) {
            "fluffy" -> 0.11f
            "glass" -> 0.08f
            else -> 0.06f
        }
        val boxSize = size * (1f - marginFrac * 2f)
        val left = paddingLeft + (availW - boxSize) / 2f
        val top = paddingTop + (availH - boxSize) / 2f
        val cx = left + boxSize / 2f
        val cy = top + boxSize / 2f

        val preset = OPEN_AVATAR_MAP[shapeId.lowercase()]
        val bodyPath = Path()
        if (preset != null) {
            try {
                val parsed = PathParser.createPathFromPathData(preset.path)
                val matrix = Matrix()
                val s = boxSize / 100f
                matrix.setScale(s, s)
                matrix.postTranslate(left, top)
                parsed.transform(matrix, bodyPath)
            } catch (_: Exception) {
                bodyPath.addCircle(cx, cy, boxSize * 0.42f, Path.Direction.CW)
            }
            val s = boxSize / 100f
            eyeCenterX = left + preset.eyeX * s
            eyeCenterY = top + preset.eyeY * s
            eyeSpacingPx = preset.eyeSpacing * 0.5f * s
            eyeScaleRadius = boxSize * 0.25f * preset.eyeScale
        } else {
            val extent = when (shapeId.lowercase()) {
                "capsule", "droplet", "goutte" -> 1.18f
                "pebble", "galet", "triangle" -> 1.10f
                else -> 1f
            }
            val r = boxSize * 0.45f / extent
            buildClassicBloubPath(bodyPath, shapeId, cx, cy, r)
            eyeCenterX = cx
            eyeCenterY = cy
            eyeSpacingPx = r * 0.38f
            eyeScaleRadius = r * 0.92f
        }

        val baseColor = parseColorSafe(colorHex)
        when (materialId) {
            "fluffy" -> renderFluffyBody(c, bodyPath, baseColor, left, top, boxSize)
            "glass" -> renderGlassBody(c, bodyPath, baseColor, left, top, boxSize)
            else -> renderFlatBody(c, bodyPath, baseColor, left, top, boxSize)
        }
        cachedBody = bmp
    }

    private fun renderFlatBody(canvas: Canvas, bodyPath: Path, baseColor: Int, left: Float, top: Float, boxSize: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        if (depthLevel > 0) {
            val depthPx = boxSize * 0.006f * depthLevel
            val shadowColor = darken(baseColor, 0.32f)
            paint.color = shadowColor
            val steps = max(2, depthLevel / 2)
            for (i in steps downTo 1) {
                val frac = i.toFloat() / steps
                canvas.save()
                canvas.translate(0f, depthPx * frac)
                canvas.drawPath(bodyPath, paint)
                canvas.restore()
            }
        }
        paint.color = baseColor
        canvas.drawPath(bodyPath, paint)
    }

    private fun renderFluffyBody(canvas: Canvas, bodyPath: Path, baseColor: Int, left: Float, top: Float, boxSize: Float) {
        val deepShadow = darken(baseColor, 0.42f)
        val midShadow = darken(baseColor, 0.22f)
        val litColor = lighten(baseColor, 0.32f)
        val highlightTip = lighten(baseColor, 0.50f)

        // 1. Plush 3D depth extrusion underneath
        if (depthLevel > 0) {
            val depthPx = boxSize * 0.0075f * depthLevel
            val depthPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = deepShadow
            }
            val steps = max(3, (depthLevel * 0.8f).toInt())
            for (i in steps downTo 1) {
                val frac = i.toFloat() / steps
                depthPaint.color = ColorUtils.blendARGB(midShadow, deepShadow, frac)
                canvas.save()
                canvas.translate(depthPx * 0.15f * frac, depthPx * frac)
                canvas.drawPath(bodyPath, depthPaint)
                canvas.restore()
            }
        }

        // 2. Soft fuzzy outer fur fringe along the path contour
        val pm = PathMeasure(bodyPath, false)
        val tuftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        val pos = FloatArray(2)
        val tan = FloatArray(2)
        val tuftBaseLen = max(1.6f, boxSize * 0.048f)
        val tuftStep = max(1.8f, boxSize * 0.022f)
        val strokeW = max(1.3f, boxSize * 0.026f)
        tuftPaint.strokeWidth = strokeW

        var contourIdx = 0
        do {
            val len = pm.length
            if (len > 4f) {
                var d = 0f
                var sample = 0
                while (d < len) {
                    if (pm.getPosTan(d, pos, tan)) {
                        // Outward normal (both directions lightly covered, outward dominates)
                        val nx = tan[1]
                        val ny = -tan[0]
                        val hash = hash01(contourIdx * 997 + sample * 37)
                        val angleJitter = (hash - 0.5f) * 0.55f
                        val cAng = cos(angleJitter)
                        val sAng = sin(angleJitter)
                        val dx = nx * cAng - ny * sAng
                        val dy = nx * sAng + ny * cAng
                        val tLen = tuftBaseLen * (0.68f + hash * 0.58f)

                        // Light comes from top-left (-0.7, -0.7)
                        val lightDot = (-dx * 0.7f - dy * 0.7f).coerceIn(-1f, 1f)
                        tuftPaint.color = when {
                            lightDot > 0.25f -> ColorUtils.blendARGB(baseColor, highlightTip, lightDot * 0.7f)
                            lightDot < -0.2f -> ColorUtils.blendARGB(baseColor, deepShadow, (-lightDot) * 0.75f)
                            else -> baseColor
                        }
                        canvas.drawLine(
                            pos[0] - dx * tLen * 0.25f,
                            pos[1] - dy * tLen * 0.25f,
                            pos[0] + dx * tLen,
                            pos[1] + dy * tLen,
                            tuftPaint
                        )
                    }
                    d += tuftStep
                    sample++
                }
            }
            contourIdx++
        } while (pm.nextContour())

        // 3. Plush radial dome fill
        val domePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = RadialGradient(
                left + boxSize * 0.34f,
                top + boxSize * 0.28f,
                boxSize * 0.78f,
                intArrayOf(litColor, baseColor, midShadow),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(bodyPath, domePaint)

        // 4. Inner velvet nap texture clipped inside body
        canvas.save()
        canvas.clipPath(bodyPath)
        val napPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = max(1f, boxSize * 0.015f)
        }
        val grid = max(6, (boxSize / 9f).toInt().coerceAtMost(14))
        val cell = boxSize / grid
        for (gx in 0 until grid) {
            for (gy in 0 until grid) {
                val h1 = hash01(gx * 73 + gy * 151 + 11)
                val h2 = hash01(gx * 131 + gy * 47 + 29)
                val px = left + (gx + 0.15f + h1 * 0.7f) * cell
                val py = top + (gy + 0.15f + h2 * 0.7f) * cell
                val ang = -0.65f + (h1 - 0.5f) * 0.9f
                val l = max(1.5f, boxSize * 0.032f)
                val bright = (gx + gy) < grid
                napPaint.color = if (bright) {
                    ColorUtils.setAlphaComponent(highlightTip, 64)
                } else {
                    ColorUtils.setAlphaComponent(deepShadow, 64)
                }
                canvas.drawLine(px, py, px + cos(ang) * l, py + sin(ang) * l, napPaint)
            }
        }
        // Subtle soft plush rim highlight along top-left edge
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1.4f, boxSize * 0.035f)
            shader = LinearGradient(
                left, top, left + boxSize, top + boxSize,
                ColorUtils.setAlphaComponent(highlightTip, 130),
                ColorUtils.setAlphaComponent(deepShadow, 110),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(bodyPath, rimPaint)
        canvas.restore()
    }

    private fun renderGlassBody(canvas: Canvas, bodyPath: Path, baseColor: Int, left: Float, top: Float, boxSize: Float) {
        val deepTint = darken(baseColor, 0.45f)
        val brightTint = lighten(baseColor, 0.42f)
        val causticTint = lighten(baseColor, 0.55f)

        // 1. Refractive 3D crystal depth edge
        if (depthLevel > 0) {
            val depthPx = boxSize * 0.008f * depthLevel
            val extrudePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            val steps = max(3, (depthLevel * 0.75f).toInt())
            for (i in steps downTo 1) {
                val frac = i.toFloat() / steps
                extrudePaint.color = ColorUtils.setAlphaComponent(
                    ColorUtils.blendARGB(baseColor, deepTint, 0.45f + frac * 0.5f),
                    (170 - frac * 45).toInt()
                )
                canvas.save()
                canvas.translate(depthPx * 0.2f * frac, depthPx * frac)
                canvas.drawPath(bodyPath, extrudePaint)
                canvas.restore()
            }
        }

        // 2. Translucent multi-stop glass fill with bottom-right caustic glow
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                left + boxSize * 0.1f,
                top,
                left + boxSize * 0.9f,
                top + boxSize,
                intArrayOf(
                    ColorUtils.setAlphaComponent(brightTint, 224),
                    ColorUtils.setAlphaComponent(baseColor, 198),
                    ColorUtils.setAlphaComponent(causticTint, 228)
                ),
                floatArrayOf(0f, 0.56f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(bodyPath, bodyPaint)

        // 3. Clipped internal refraction glow + glossy specular crescent highlight
        canvas.save()
        canvas.clipPath(bodyPath)

        // Lower caustic bounce light
        val causticPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = RadialGradient(
                left + boxSize * 0.66f,
                top + boxSize * 0.82f,
                boxSize * 0.48f,
                ColorUtils.setAlphaComponent(Color.WHITE, 120),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(left, top, left + boxSize, top + boxSize, causticPaint)

        // Curved top-left specular glass reflection
        val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            shader = LinearGradient(
                left + boxSize * 0.15f,
                top + boxSize * 0.04f,
                left + boxSize * 0.52f,
                top + boxSize * 0.48f,
                ColorUtils.setAlphaComponent(Color.WHITE, 195),
                ColorUtils.setAlphaComponent(Color.WHITE, 0),
                Shader.TileMode.CLAMP
            )
        }
        canvas.save()
        canvas.rotate(-22f, left + boxSize * 0.36f, top + boxSize * 0.25f)
        canvas.drawOval(
            RectF(
                left + boxSize * 0.14f,
                top + boxSize * 0.10f,
                left + boxSize * 0.62f,
                top + boxSize * 0.34f
            ),
            glossPaint
        )
        canvas.restore()

        // Small crisp specular glint dot
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ColorUtils.setAlphaComponent(Color.WHITE, 175)
        }
        canvas.drawCircle(left + boxSize * 0.28f, top + boxSize * 0.23f, max(1.4f, boxSize * 0.042f), dotPaint)

        // Inner bevel shadow for physical thickness
        val innerRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1.5f, boxSize * 0.042f)
            shader = LinearGradient(
                left, top, left + boxSize, top + boxSize,
                ColorUtils.setAlphaComponent(Color.WHITE, 185),
                ColorUtils.setAlphaComponent(deepTint, 115),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(bodyPath, innerRim)
        canvas.restore()

        // 4. Crisp outer Fresnel glass rim
        val fresnel = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1f, boxSize * 0.018f)
            shader = LinearGradient(
                left, top, left + boxSize, top + boxSize,
                ColorUtils.setAlphaComponent(Color.WHITE, 210),
                ColorUtils.setAlphaComponent(brightTint, 150),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawPath(bodyPath, fresnel)
    }

    private fun buildClassicBloubPath(path: Path, shape: String, cx: Float, cy: Float, r: Float) {
        path.reset()
        when (shape.lowercase()) {
            "cercle", "circle" -> path.addCircle(cx, cy, r, Path.Direction.CW)
            "squircle" -> path.addRoundRect(RectF(cx - r, cy - r, cx + r, cy + r), r * 0.55f, r * 0.55f, Path.Direction.CW)
            "galet", "pebble" -> {
                val left = cx - r * 1.02f
                val top = cy - r * 0.94f
                val right = cx + r * 1.02f
                val bottom = cy + r * 1.04f
                path.moveTo(cx, top)
                path.cubicTo(right + r * 0.05f, top + r * 0.2f, right, bottom - r * 0.2f, cx + r * 0.1f, bottom)
                path.cubicTo(left + r * 0.1f, bottom + r * 0.05f, left - r * 0.05f, cy, left + r * 0.1f, top + r * 0.3f)
                path.close()
            }
            "capsule" -> {
                val left = cx - r * 1.15f
                val top = cy - r * 0.72f
                val right = cx + r * 1.15f
                val bottom = cy + r * 0.72f
                val corner = (bottom - top) / 2f
                path.addRoundRect(RectF(left, top, right, bottom), corner, corner, Path.Direction.CW)
            }
            "triangle" -> {
                // Smooth rounded triangle using quadratic corners
                val p0x = cx; val p0y = cy - r * 1.04f
                val p1x = cx + r * 1.04f; val p1y = cy + r * 0.84f
                val p2x = cx - r * 1.04f; val p2y = cy + r * 0.84f
                val t = 0.22f
                path.moveTo(lerp(p0x, p1x, t), lerp(p0y, p1y, t))
                path.lineTo(lerp(p1x, p0x, t), lerp(p1y, p0y, t))
                path.quadTo(p1x, p1y, lerp(p1x, p2x, t), lerp(p1y, p2y, t))
                path.lineTo(lerp(p2x, p1x, t), lerp(p2y, p1y, t))
                path.quadTo(p2x, p2y, lerp(p2x, p0x, t), lerp(p2y, p0y, t))
                path.lineTo(lerp(p0x, p2x, t), lerp(p0y, p2y, t))
                path.quadTo(p0x, p0y, lerp(p0x, p1x, t), lerp(p0y, p1y, t))
                path.close()
            }
            "hexagone", "hexagon" -> {
                val pts = Array(6) { i ->
                    val angle = (i * 60.0 - 30.0) * Math.PI / 180.0
                    floatArrayOf((cx + r * 1.02f * cos(angle)).toFloat(), (cy + r * 1.02f * sin(angle)).toFloat())
                }
                val t = 0.22f
                for (i in 0 until 6) {
                    val prev = pts[(i + 5) % 6]
                    val curr = pts[i]
                    val next = pts[(i + 1) % 6]
                    val sx = lerp(curr[0], prev[0], t)
                    val sy = lerp(curr[1], prev[1], t)
                    val ex = lerp(curr[0], next[0], t)
                    val ey = lerp(curr[1], next[1], t)
                    if (i == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
                    path.quadTo(curr[0], curr[1], ex, ey)
                }
                path.close()
            }
            "goutte", "droplet" -> {
                path.moveTo(cx, cy - r * 1.15f)
                path.cubicTo(cx + r * 0.2f, cy - r * 0.5f, cx + r, cy + r * 0.1f, cx + r * 0.95f, cy + r * 0.45f)
                path.cubicTo(cx + r * 0.9f, cy + r, cx - r * 0.9f, cy + r, cx - r * 0.95f, cy + r * 0.45f)
                path.cubicTo(cx - r, cy + r * 0.1f, cx - r * 0.2f, cy - r * 0.5f, cx, cy - r * 1.15f)
                path.close()
            }
            else -> path.addCircle(cx, cy, r, Path.Direction.CW)
        }
    }

    private fun drawEyes(canvas: Canvas, cx: Float, cy: Float, r: Float, baseSplit: Float) {
        val baseW = r * 0.23f
        val baseH = r * 0.46f

        var wFac = 1.0f
        var hFac = 1.0f
        var tiltL = 0f
        var tiltR = 0f
        var yOff = 0f
        var splitFac = 1.0f
        var lidOpen = 1.0f
        var eyeAsym = false
        var rightEyeHFac = 1.0f

        when (expressionId.lowercase()) {
            "neutre", "neutral" -> {}
            "attentif", "attentive" -> { wFac = 0.95f; hFac = 1.05f; splitFac = 0.95f; yOff = -0.04f }
            "surpris", "surprised" -> { wFac = 1.38f; hFac = 1.28f; splitFac = 1.12f; yOff = -0.08f }
            "excite", "excited" -> { wFac = 1.25f; hFac = 1.32f; tiltL = 12f; tiltR = -12f; splitFac = 1.14f; yOff = -0.10f }
            "heureux", "happy" -> { wFac = 1.15f; hFac = 0.58f; tiltL = -14f; tiltR = 14f; yOff = -0.02f }
            "hilare", "laughing" -> { wFac = 1.22f; hFac = 0.42f; tiltL = -20f; tiltR = 20f; yOff = 0.04f }
            "colere", "angry" -> { wFac = 1.15f; hFac = 0.70f; tiltL = 28f; tiltR = -28f; yOff = 0.02f }
            "triste", "sad" -> { wFac = 0.95f; hFac = 0.90f; tiltL = -26f; tiltR = 26f; yOff = 0.06f }
            "effraye", "scared" -> { wFac = 1.22f; hFac = 1.40f; splitFac = 1.18f; yOff = -0.12f }
            "mefiant", "suspicious" -> { eyeAsym = true; wFac = 0.95f; hFac = 0.95f; rightEyeHFac = 0.42f; tiltL = 4f; tiltR = -4f }
            "confus", "confused" -> { eyeAsym = true; wFac = 0.90f; hFac = 1.10f; rightEyeHFac = 0.50f; tiltL = 16f; tiltR = 12f }
            "curieux", "curious" -> { wFac = 1.10f; hFac = 1.10f; tiltL = 14f; tiltR = 14f; yOff = -0.06f }
            "fier", "proud" -> { wFac = 1.15f; hFac = 0.60f; tiltL = -18f; tiltR = 18f; yOff = -0.08f }
            "timide", "shy" -> { wFac = 0.78f; hFac = 0.72f; splitFac = 0.86f; yOff = 0.10f }
            "blase", "unamused" -> { wFac = 1.20f; hFac = 0.34f; yOff = 0.02f }
            "somnolent", "sleepy" -> { wFac = 0.92f; hFac = 0.95f; lidOpen = 0.44f; yOff = 0.05f }
        }

        val lx = cx - baseSplit * splitFac
        val rx = cx + baseSplit * splitFac
        val ey = cy + r * yOff
        val eyeW = baseW * wFac
        val eyeHL = baseH * hFac * lidOpen
        val eyeHR = baseH * (if (eyeAsym) rightEyeHFac else hFac) * lidOpen
        val showGlint = (materialId == "fluffy" || materialId == "glass") && eyeHL > 4f && eyePaint.color == 0xFF151518.toInt()

        canvas.save()
        canvas.rotate(tiltL, lx, ey)
        val lRect = RectF(lx - eyeW / 2f, ey - eyeHL / 2f, lx + eyeW / 2f, ey + eyeHL / 2f)
        canvas.drawRoundRect(lRect, eyeW / 2f, eyeW / 2f, eyePaint)
        if (showGlint) canvas.drawCircle(lx - eyeW * 0.16f, ey - eyeHL * 0.22f, max(1f, eyeW * 0.18f), glintPaint)
        canvas.restore()

        canvas.save()
        canvas.rotate(tiltR, rx, ey)
        val rRect = RectF(rx - eyeW / 2f, ey - eyeHR / 2f, rx + eyeW / 2f, ey + eyeHR / 2f)
        canvas.drawRoundRect(rRect, eyeW / 2f, eyeW / 2f, eyePaint)
        if (showGlint) canvas.drawCircle(rx - eyeW * 0.16f, ey - eyeHR * 0.22f, max(1f, eyeW * 0.18f), glintPaint)
        canvas.restore()
    }

    private fun parseColorSafe(hex: String): Int =
        try { Color.parseColor(hex) } catch (_: Exception) { 0xFF3B93F0.toInt() }

    private fun darken(color: Int, amount: Float): Int =
        ColorUtils.blendARGB(color, Color.BLACK, amount.coerceIn(0f, 1f))

    private fun lighten(color: Int, amount: Float): Int =
        ColorUtils.blendARGB(color, Color.WHITE, amount.coerceIn(0f, 1f))

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun hash01(seed: Int): Float {
        var x = seed
        x = (x xor (x shl 13))
        x = (x xor (x ushr 17))
        x = (x xor (x shl 5))
        return ((x and 0x7FFFFFFF) % 1000) / 1000f
    }

    companion object {
        data class ShapeOption(val id: String, val label: String, val icon: String)
        data class ColorOption(val id: String, val hex: String, val label: String)
        data class ExpressionOption(val id: String, val label: String, val emoji: String)
        data class MaterialOption(val id: String, val label: String)
        internal data class OpenAvatarPreset(
            val id: String,
            val name: String,
            val path: String,
            val eyeX: Float,
            val eyeY: Float,
            val eyeSpacing: Float,
            val eyeScale: Float
        )

        @JvmStatic
        fun encodeAvatarSpec(shape: String, expression: String, material: String, depth: Int): String =
            "bloub:${shape.ifBlank { "cat" }}:${expression.ifBlank { "heureux" }}:${material.ifBlank { "fluffy" }}:${depth.coerceIn(0, 14)}"

        internal val OPEN_AVATAR_PRESETS = listOf(
            OpenAvatarPreset("cat", "Cat",
                "M50 23C68 23 82 30 82 45C82 58 68 65 50 65C32 65 18 58 18 45C18 30 32 23 50 23ZM24 42C21 32 20 22 22 15C23 11 26 10 29 12C34 16 39 21 44 28L36 42ZM64 42L56 28C61 21 66 16 71 12C74 10 77 11 78 15C80 22 79 32 76 42ZM38 56L62 56C70 56 74 66 74 76C74 83 70 86 63 86L37 86C30 86 26 83 26 76C26 66 30 56 38 56ZM70 72C77 74 81 70 80 64C79 60 81 57 84 58C87 59 88.5 63 88 68C87 77 80 83 70 81Z",
                50f, 43f, 17f, 1.1f),
            OpenAvatarPreset("rocket", "Rocket",
                "M46 10C48 8.5 52 8.5 54 10C64 17 71 29 71 44V69C71 74 68 77 63 77H37C32 77 29 74 29 69V44C29 29 36 17 46 10ZM65 50L70.5 52C79 57 87 68 87 81C87 85.5 84 88 80.5 86.5L65 76ZM35 76L19.5 86.5C16 88 13 85.5 13 81C13 68 21 57 29.5 52L35 50ZM41 74H59C60 82 56 88 50 91C44 88 40 82 41 74Z",
                50f, 46f, 15f, 1.05f),
            OpenAvatarPreset("ghost", "Ghost",
                "M24 50C24 28 35 12 50 12C65 12 76 28 76 50L77 80C77 85 73 88 68 88C63 88 61 84 59 81C57 84 54 88 50 88C46 88 43 84 41 81C39 84 37 88 32 88C27 88 23 85 23 80Z",
                50f, 42f, 16f, 1.15f),
            OpenAvatarPreset("brain", "Brain",
                "M14 50C10 42 14 32 22 30C24 21 34 17 41 21C46 15 56 15 61 20C68 16 78 20 79 28C87 30 91 39 88 47C92 54 89 64 81 66C80 71 76 74 71 73C67 75 64 74 62 72C61 74 61 76 61.5 78C62 81 59 82.5 57 81.5C55.5 80.5 55 78 54 76C53 74 50 72.5 47 72.5C42 74 38 72 36 70C30 73 20 71 18 64C12 62 10 56 14 50Z",
                50f, 45f, 17f, 1.15f),
            OpenAvatarPreset("bunny", "Bunny",
                "M50 40C68 40 80 50 80 64C80 78 68 86 50 86C32 86 20 78 20 64C20 50 32 40 50 40ZM30 46C26 36 24 24 26 16C28 10 34 10 37 15C40 22 42 34 42 44ZM58 44C58 34 61 22 66 15C69 10 76 11 76 17C76 25 74 36 70 46Z",
                50f, 62f, 17f, 1.15f),
            OpenAvatarPreset("cloud", "Cloud",
                "M24 76C14 76 9 69 9 61C9 52 15 46 23 45.5C25 33 36 24 49 24C61 24 70 31 73 41C83 41 91 49 91 59C91 69 83 76 74 76Z",
                50f, 54f, 17f, 1.15f),
            OpenAvatarPreset("star", "Star",
                "M53.7 17.95L62 31.2Q64.1 34.6 68 35.6L83.1 39.3Q89.9 41 85.4 46.4L75.4 58.3Q72.8 61.4 73.1 65.4L74.2 81Q74.7 88 68.2 85.4L53.7 79.5Q50 78 46.3 79.5L31.8 85.4Q25.3 88 25.8 81L26.9 65.4Q27.2 61.4 24.6 58.3L14.6 46.4Q10.1 41 16.9 39.3L32 35.6Q35.9 34.6 38 31.2L46.3 17.95Q50 12 53.7 17.95Z",
                50f, 52f, 16f, 1.1f),
            OpenAvatarPreset("shield", "Shield",
                "M50 14C60 18 72 18 82 16Q86 16 86 20L86 46C86 64 72 78 54 86.5Q50 88.5 46 86.5C28 78 14 64 14 46L14 20Q14 16 18 16C28 18 40 18 50 14Z",
                50f, 42f, 17f, 1.15f),
            OpenAvatarPreset("camera", "Camera",
                "M17 34H20V31C20 29 21 28 23 28H27C29 28 30 29 30 31V34H36L40 23C41 21 42 20 44 20H56C58 20 59 21 60 23L64 34H83C87.5 34 91 37.5 91 42V72C91 76.5 87.5 80 83 80H17C12.5 80 9 76.5 9 72V42C9 37.5 12.5 34 17 34Z",
                50f, 54f, 17f, 1.1f),
            OpenAvatarPreset("book", "Book",
                "M12 32C12 29 14 27 17 26C30 21.5 42 23 50 31C58 23 70 21.5 83 26C86 27 88 29 88 32V64H89C90.7 64 92 65.3 92 67V75C92 77 90.5 78 88.5 77.5C76 75 60 76 50 84C40 76 24 75 11.5 77.5C9.5 78 8 77 8 75V67C8 65.3 9.3 64 11 64H12Z",
                50f, 51f, 18f, 1.1f),
            OpenAvatarPreset("egg", "Egg",
                "M50 10C66 10 82 34 82 58C82 76 68 88 50 88C32 88 18 76 18 58C18 34 34 10 50 10Z",
                50f, 54f, 17f, 1.2f),
            OpenAvatarPreset("magnifier", "Magnifier",
                "M41 12A29 29 0 0 1 64.44 58.08L68.50 62.13A8 8 0 0 1 75.65 64.33L87.67 76.36A8 8 0 0 1 76.36 87.67L64.33 75.65A8 8 0 0 1 62.13 68.50L58.08 64.44A29 29 0 1 1 41 12Z",
                41f, 40f, 17f, 1.15f),
            OpenAvatarPreset("palette", "Palette",
                "M46 18C70 16 90 28 90 48C90 68 74 84 52 84C42 84 36 80 34 74C32 68 36 64 32 60C28 56 22 62 16 58C10 54 10 46 12 40C16 26 30 19 46 18ZM20 42A6.5 8 0 1 0 33 42A6.5 8 0 1 0 20 42Z",
                58f, 46f, 17f, 1.15f),
            OpenAvatarPreset("witch-hat", "Witch Hat",
                "M50 72C72 72 92 75 92 80C92 85 72 87 50 87C28 87 8 85 8 80C8 75 28 72 50 72ZM50 14.73C60.78 18.98 67.14 27.15 69.44 38L77.5 76Q78 80 74 80L26 80Q22 80 22.5 76L30.56 38C32.86 27.15 39.22 18.98 50 14.73ZM41.58 19.5C44.5 17.2 47.97 15.34 52 14C62 10.5 72 9 81 11A3.2 3.2 0 0 1 81 17.4C75.5 18.2 67.96 31 69.44 38L64 30L56 22L48 20Z",
                50f, 54f, 15f, 1.05f),
            OpenAvatarPreset("controller", "Controller",
                "M28 22C38 20 44 23 50 23C56 23 62 20 72 22C84 24 90 34 91 48C92 62 91 76 82 80C75 83 69 78 66 72C63 67 58 66 50 66C42 66 37 67 34 72C31 78 25 83 18 80C9 76 8 62 9 48C10 34 16 24 28 22Z",
                50f, 42f, 16f, 1.05f),
            OpenAvatarPreset("barbell", "Barbell",
                "M12 41H12A4 4 0 0 1 16 45V55A4 4 0 0 1 12 59H12A4 4 0 0 1 8 55V45A4 4 0 0 1 12 41ZM18 29H18A4 4 0 0 1 22 33V67A4 4 0 0 1 18 71H18A4 4 0 0 1 14 67V33A4 4 0 0 1 18 29ZM26 17H26A5 5 0 0 1 31 22V78A5 5 0 0 1 26 83H26A5 5 0 0 1 21 78V22A5 5 0 0 1 26 17ZM38 33H62A10 10 0 0 1 72 43V57A10 10 0 0 1 62 67H38A10 10 0 0 1 28 57V43A10 10 0 0 1 38 33ZM74 17H74A5 5 0 0 1 79 22V78A5 5 0 0 1 74 83H74A5 5 0 0 1 69 78V22A5 5 0 0 1 74 17ZM82 29H82A4 4 0 0 1 86 33V67A4 4 0 0 1 82 71H82A4 4 0 0 1 78 67V33A4 4 0 0 1 82 29ZM88 41H88A4 4 0 0 1 92 45V55A4 4 0 0 1 88 59H88A4 4 0 0 1 84 55V45A4 4 0 0 1 88 41Z",
                50f, 50f, 15f, 1.05f),
            OpenAvatarPreset("mug", "Mug",
                "M22 20H62C67 20 70 23 70 28V72C70 80 64 86 56 86H28C20 86 14 80 14 72V28C14 23 17 20 22 20ZM68 36C80 34 87 42 87 53C87 64 80 72 68 70ZM69 45L69 61C75.5 62 79 58.5 79 53C79 47.5 76 44 69 45Z",
                42f, 49f, 16f, 1.15f),
            OpenAvatarPreset("lightbulb", "Lightbulb",
                "M36 72V66C36 60 18 55 18 40A32 32 0 0 1 82 40C82 55 64 60 64 66V72ZM36 68H64V77A4 4 0 0 1 60 81H40A4 4 0 0 1 36 77ZM43 78H57V84A4 4 0 0 1 53 88H47A4 4 0 0 1 43 84Z",
                50f, 40f, 17f, 1.2f),
            OpenAvatarPreset("chat", "Chat",
                "M28 14H72C82 14 90 22 90 32V54C90 64 82 72 72 72H42L25 86C23.5 87.3 21.5 86 22.3 84L27 71.5C17 70 10 63 10 54V32C10 22 18 14 28 14Z",
                50f, 42f, 18f, 1.25f),
            OpenAvatarPreset("sprout", "Sprout",
                "M49.5 19H50.5A3 3 0 0 1 53.5 22V46H46.5V22A3 3 0 0 1 49.5 19ZM49 38C36 41 22.5 36 17.6 23.4A1.4 1.4 0 0 1 18.4 21.6C29 17.5 41.5 21.5 49 34ZM51 30C57 14.5 72 8.5 82.6 11.8A1.4 1.4 0 0 1 83.5 13.4C80.5 27.5 66 35.5 51 34ZM24 44H76A4 4 0 0 1 80 48V54A4 4 0 0 1 76 58H24A4 4 0 0 1 20 54V48A4 4 0 0 1 24 44ZM24 56H76L71 84C70.4 87.5 68 90 64.5 90H35.5C32 90 29.6 87.5 29 84Z",
                50f, 71f, 16f, 1.05f),
            OpenAvatarPreset("watering-can", "Watering Can",
                "M32 38H62C68 38 71 41 72 47L74 76C74.5 82 70 86 64 86H30C24 86 19.5 82 20 76L22 47C23 41 26 38 32 38ZM23 63C14 63 8.5 57 8.5 48C8.5 37 13 30.5 19 30.5C25 30.5 28.5 34 30 39.5L26 52ZM23.5 42C22 38 20 36 17.5 36C15 36 14 41 14 48C14 54 16 57.5 22 58L23.5 47ZM69 66C75 61 78 55 80 46.5L88 49.5C85 62 80 73 72 81ZM78.7 43A7 4.5 25 0 1 91.3 49A7 4.5 25 0 1 78.7 43Z",
                47f, 61f, 16f, 1.15f)
        )

        private val OPEN_AVATAR_MAP: Map<String, OpenAvatarPreset> =
            OPEN_AVATAR_PRESETS.associateBy { it.id } + ("nuage" to OPEN_AVATAR_PRESETS.first { it.id == "cloud" })

        val MATERIALS = listOf(
            MaterialOption("fluffy", "Fluffy"),
            MaterialOption("glass", "Glass"),
            MaterialOption("flat", "Flat")
        )

        val SHAPES = OPEN_AVATAR_PRESETS.map { ShapeOption(it.id, it.name, "●") } + listOf(
            ShapeOption("cercle", "Circle", "●"),
            ShapeOption("pebble", "Pebble", "◌"),
            ShapeOption("squircle", "Squircle", "■"),
            ShapeOption("capsule", "Capsule", "⬭"),
            ShapeOption("triangle", "Triangle", "▲"),
            ShapeOption("hexagon", "Hexagon", "⬡"),
            ShapeOption("droplet", "Droplet", "💧")
        )

        val COLORS = listOf(
            ColorOption("orange", "#ff6a1a", "Orange"),
            ColorOption("blue", "#3b82f6", "Blue"),
            ColorOption("emerald", "#10b981", "Emerald"),
            ColorOption("violet", "#8b5cf6", "Violet"),
            ColorOption("pink", "#ec4899", "Pink"),
            ColorOption("amber", "#f59e0b", "Amber"),
            ColorOption("cyan", "#06b6d4", "Cyan"),
            ColorOption("red", "#ef4444", "Red"),
            ColorOption("lime", "#84cc16", "Lime"),
            ColorOption("indigo", "#6366f1", "Indigo"),
            ColorOption("teal", "#14b8a6", "Teal"),
            ColorOption("silver", "#e4e4e7", "Silver"),
            ColorOption("encre", "#0a0a0c", "Ink")
        )

        val EXPRESSIONS = listOf(
            ExpressionOption("heureux", "Happy", "😊"),
            ExpressionOption("neutre", "Neutral", "😐"),
            ExpressionOption("excite", "Excited", "🤩"),
            ExpressionOption("curieux", "Curious", "🤔"),
            ExpressionOption("attentif", "Attentive", "🧐"),
            ExpressionOption("hilare", "Laughing", "😄"),
            ExpressionOption("fier", "Proud", "😎"),
            ExpressionOption("surpris", "Surprised", "😲"),
            ExpressionOption("confus", "Confused", "🤨"),
            ExpressionOption("mefiant", "Suspicious", "😏"),
            ExpressionOption("timide", "Shy", "🥺"),
            ExpressionOption("colere", "Angry", "😠"),
            ExpressionOption("triste", "Sad", "😢"),
            ExpressionOption("effraye", "Scared", "😨"),
            ExpressionOption("somnolent", "Sleepy", "😴"),
            ExpressionOption("blase", "Unamused", "😑")
        )
    }
}
