package com.example.engine

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import com.example.model.ColorGrade
import com.example.model.EditorLayer
import com.example.model.EffectType
import com.example.model.EvaluatedLayerState
import com.example.model.GradientConfig
import com.example.model.GradientMode
import com.example.model.KeyframeEngine
import com.example.model.LayerBlendMode
import com.example.model.LayerType
import com.example.model.NodeType
import com.example.model.ShapeProperties
import com.example.model.ShapeType
import com.example.model.VideoProject
import com.example.ui.theme.GrainNoiseCache
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Shared high-precision Canvas frame renderer used by BOTH the live 60fps editor preview
 * AND the offline MediaCodec hardware MP4 exporter (guaranteed WYSIWYG, zero watermark).
 */
object FrameRenderer {

    fun buildColorMatrix(grade: ColorGrade, extraExposure: Float = 0f, extraContrast: Float = 0f): ColorMatrix {
        val sat = if (grade.monochrome) 0f else grade.saturation.coerceIn(0f, 2f)
        val satMatrix = ColorMatrix().apply { setSaturation(sat) }

        val contrast = (grade.contrast + extraContrast).coerceIn(0.2f, 2.4f)
        val exposure = (grade.exposure + extraExposure) * 115f
        val fadeShift = grade.fade.coerceIn(0f, 0.5f) * 70f
        // Highlights modulate upper-range slope while shadows lift/crush the black floor
        val highlightGain = (1f + grade.highlights * 0.28f).coerceIn(0.65f, 1.45f)
        val shadowLift = grade.shadows * 38f
        val effectiveSlope = (contrast * highlightGain).coerceIn(0.25f, 2.6f)
        val translate = (-0.5f * effectiveSlope + 0.5f) * 255f + exposure + fadeShift + shadowLift

        val temp = grade.temperature * 24f
        val tint = grade.tint * 18f

        val ct = ColorMatrix(
            floatArrayOf(
                effectiveSlope, 0f, 0f, 0f, translate + temp + tint * 0.4f,
                0f, effectiveSlope, 0f, 0f, translate - tint * 0.6f,
                0f, 0f, effectiveSlope, 0f, translate - temp + tint * 0.4f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        ct.preConcat(satMatrix)
        return ct
    }

    fun buildGradientShader(
        gradient: GradientConfig,
        width: Float,
        height: Float,
        angleOverrideDeg: Float? = null
    ): Shader {
        val sorted = gradient.stops.sortedBy { it.position }
        val colors = if (sorted.size >= 2) {
            sorted.map { it.colorArgb.toInt() }.toIntArray()
        } else {
            val c = sorted.firstOrNull()?.colorArgb?.toInt() ?: 0xFFECEBE6.toInt()
            intArrayOf(c, c)
        }
        val positions = if (sorted.size >= 2) {
            sorted.map { it.position.coerceIn(0f, 1f) }.toFloatArray()
        } else {
            floatArrayOf(0f, 1f)
        }
        val angleRad = Math.toRadians((angleOverrideDeg ?: gradient.angleDeg).toDouble())
        val cx = width * gradient.centerX
        val cy = height * gradient.centerY

        return when (gradient.mode) {
            GradientMode.SOLID -> {
                val c = colors.first()
                LinearGradient(0f, 0f, 1f, 1f, c, c, Shader.TileMode.CLAMP)
            }
            GradientMode.LINEAR -> {
                val half = min(width, height) * 0.72f
                val dx = cos(angleRad).toFloat() * half
                val dy = sin(angleRad).toFloat() * half
                LinearGradient(cx - dx, cy - dy, cx + dx, cy + dy, colors, positions, Shader.TileMode.CLAMP)
            }
            GradientMode.RADIAL -> {
                val radius = (min(width, height) * 0.65f * gradient.radiusScale).coerceAtLeast(16f)
                RadialGradient(cx, cy, radius, colors, positions, Shader.TileMode.CLAMP)
            }
            GradientMode.SWEEP -> {
                val matrix = Matrix().apply {
                    postRotate((angleOverrideDeg ?: gradient.angleDeg), cx, cy)
                }
                SweepGradient(cx, cy, colors, positions).apply { setLocalMatrix(matrix) }
            }
        }
    }

    fun buildShapePath(shape: ShapeProperties, w: Float, h: Float, cornerOverride: Float? = null): Path {
        val path = Path()
        val halfW = w * 0.5f
        val halfH = h * 0.5f
        val r = min(halfW, halfH)
        val corner = (cornerOverride ?: shape.cornerRadius).coerceIn(0f, 1f) * r * 0.85f

        when (shape.shapeType) {
            ShapeType.ROUNDED_RECT -> {
                path.addRoundRect(RectF(-halfW, -halfH, halfW, halfH), corner, corner, Path.Direction.CW)
            }
            ShapeType.CIRCLE -> {
                path.addOval(RectF(-r, -r, r, r), Path.Direction.CW)
            }
            ShapeType.CAPSULE -> {
                val cap = halfH
                path.addRoundRect(RectF(-halfW, -halfH * 0.58f, halfW, halfH * 0.58f), cap, cap, Path.Direction.CW)
            }
            ShapeType.DIAMOND -> {
                path.moveTo(0f, -halfH)
                path.lineTo(halfW, 0f)
                path.lineTo(0f, halfH)
                path.lineTo(-halfW, 0f)
                path.close()
            }
            ShapeType.TRIANGLE -> {
                path.moveTo(0f, -halfH)
                path.lineTo(halfW, halfH * 0.86f)
                path.lineTo(-halfW, halfH * 0.86f)
                path.close()
            }
            ShapeType.POLYGON -> {
                val sides = shape.sides.coerceIn(3, 16)
                for (i in 0 until sides) {
                    val theta = -PI / 2.0 + i * (2.0 * PI / sides)
                    val px = (cos(theta) * halfW).toFloat()
                    val py = (sin(theta) * halfH).toFloat()
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                path.close()
            }
            ShapeType.STAR -> {
                val points = shape.sides.coerceIn(3, 16)
                val inner = shape.innerRadius.coerceIn(0.15f, 0.9f)
                val total = points * 2
                for (i in 0 until total) {
                    val theta = -PI / 2.0 + i * (PI / points)
                    val scale = if (i % 2 == 0) 1f else inner
                    val px = (cos(theta) * halfW * scale).toFloat()
                    val py = (sin(theta) * halfH * scale).toFloat()
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                path.close()
            }
            ShapeType.RING -> {
                path.fillType = Path.FillType.EVEN_ODD
                path.addCircle(0f, 0f, r, Path.Direction.CW)
                path.addCircle(0f, 0f, r * shape.innerRadius.coerceIn(0.25f, 0.92f), Path.Direction.CW)
            }
            ShapeType.CROSS -> {
                val arm = (0.24f + corner / (r * 2f) * 0.14f).coerceIn(0.14f, 0.45f)
                val aw = halfW * arm
                val ah = halfH * arm
                path.moveTo(-aw, -halfH)
                path.lineTo(aw, -halfH)
                path.lineTo(aw, -ah)
                path.lineTo(halfW, -ah)
                path.lineTo(halfW, ah)
                path.lineTo(aw, ah)
                path.lineTo(aw, halfH)
                path.lineTo(-aw, halfH)
                path.lineTo(-aw, ah)
                path.lineTo(-halfW, ah)
                path.lineTo(-halfW, -ah)
                path.lineTo(-aw, -ah)
                path.close()
            }
            ShapeType.WAVE -> {
                val steps = 40
                val amp = halfH * 0.45f
                val cycles = (shape.sides.coerceIn(2, 8)) * 0.5f
                for (i in 0..steps) {
                    val u = i.toFloat() / steps
                    val px = -halfW + u * w
                    val py = sin(u * cycles * 2f * PI).toFloat() * amp
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                for (i in steps downTo 0) {
                    val u = i.toFloat() / steps
                    val px = -halfW + u * w
                    val py = sin(u * cycles * 2f * PI).toFloat() * amp + halfH * 0.34f
                    path.lineTo(px, py)
                }
                path.close()
            }
        }
        return path
    }

    fun renderProjectFrame(
        canvas: Canvas,
        width: Float,
        height: Float,
        project: VideoProject,
        timeMs: Long,
        bitmapLookup: (EditorLayer) -> Bitmap?,
        highQualityExport: Boolean = false
    ) {
        // 1. Background gradient
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = buildGradientShader(project.backgroundGradient, width, height)
        }
        canvas.drawRect(0f, 0f, width, height, bgPaint)

        // Check active node overrides
        val nodeGrade = project.nodes.firstOrNull { it.type == NodeType.COLOR_GRADE && !it.bypassed }
        val nodeGrain = project.nodes.firstOrNull { it.type == NodeType.FILM_GRAIN && !it.bypassed }
        val nodeVig = project.nodes.firstOrNull { it.type == NodeType.VIGNETTE && !it.bypassed }
        val nodeHalftone = project.nodes.firstOrNull { it.type == NodeType.HALFTONE && !it.bypassed }
        val nodeChromatic = project.nodes.firstOrNull { it.type == NodeType.CHROMATIC && !it.bypassed }
        val nodeGlow = project.nodes.firstOrNull { it.type == NodeType.GLOW && !it.bypassed }
        val nodeTransform = project.nodes.firstOrNull { it.type == NodeType.TRANSFORM && !it.bypassed }
        val nodeBlur = project.nodes.firstOrNull { it.type == NodeType.BLUR && !it.bypassed }
        val nodeOutput = project.nodes.firstOrNull { it.type == NodeType.OUTPUT && !it.bypassed }

        val nodeContrastBoost = nodeGrade?.let { (it.paramValue - 0.5f) * 0.9f } ?: 0f
        val gradeMatrix = buildColorMatrix(project.colorGrade, extraContrast = nodeContrastBoost)

        val saveCount = canvas.save()
        if (nodeTransform != null) {
            val s = 0.7f + nodeTransform.paramValue * 0.6f
            canvas.scale(s, s, width * 0.5f, height * 0.5f)
        }

        val activeMasterFx = project.effects.filter { it.enabled && it.intensity > 0.01f }
        val needsPostPass = activeMasterFx.any {
            it.type != EffectType.SHAKE && it.type != EffectType.S_SHAKE
        }
        val orderedLayers = project.layers.sortedBy { it.zIndex }
        val blurAmount = nodeBlur?.paramValue?.coerceIn(0f, 1f) ?: 0f

        if (activeMasterFx.isNotEmpty()) {
            EffectsRenderer.applyTransformEffects(canvas, width, height, activeMasterFx, timeMs)
        }

        // 2. Render each active layer sorted by zIndex (offscreen when Lens Blur or master post FX active)
        if ((blurAmount > 0.03f || needsPostPass) && width >= 32f && height >= 32f) {
            val maxDim = if (highQualityExport) maxOf(width, height).coerceAtMost(3840f) else 480f
            val blurScale = if (blurAmount > 0.03f) (1f - blurAmount * 0.88f).coerceIn(0.08f, 0.75f) else 1f
            val baseScale = min(1f, maxDim / maxOf(width, height))
            val bw = (width * baseScale * blurScale).toInt().coerceAtLeast(16)
            val bh = (height * baseScale * blurScale).toInt().coerceAtLeast(16)
            val offBmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            try {
                val offCanvas = Canvas(offBmp)
                offCanvas.scale(bw / width, bh / height)
                // Include background inside offscreen pass so shakes/glows/glitches blend seamlessly
                offCanvas.drawRect(0f, 0f, width, height, bgPaint)
                for (layer in orderedLayers) {
                    if (!KeyframeEngine.isLayerActiveAt(layer, timeMs)) continue
                    if (layer.type == LayerType.AUDIO) continue
                    val eval = KeyframeEngine.evaluateLayerAt(layer, timeMs)
                    drawLayerWithEffects(
                        offCanvas, width, height, layer, eval, project.colorGrade,
                        gradeMatrix, nodeGlow?.paramValue ?: 0f, bitmapLookup(layer), timeMs,
                        highQualityExport = highQualityExport
                    )
                }
                if (needsPostPass) {
                    EffectsRenderer.applyPostEffects(canvas, width, height, offBmp, activeMasterFx, timeMs)
                } else {
                    canvas.drawBitmap(offBmp, null, RectF(0f, 0f, width, height), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                }
            } finally {
                offBmp.recycle()
            }
        } else {
            for (layer in orderedLayers) {
                if (!KeyframeEngine.isLayerActiveAt(layer, timeMs)) continue
                if (layer.type == LayerType.AUDIO) continue
                val eval = KeyframeEngine.evaluateLayerAt(layer, timeMs)
                drawLayerWithEffects(
                    canvas, width, height, layer, eval, project.colorGrade,
                    gradeMatrix, nodeGlow?.paramValue ?: 0f, bitmapLookup(layer), timeMs,
                    highQualityExport = highQualityExport
                )
            }
        }
        canvas.restoreToCount(saveCount)

        // Apply Master Out mix level cleanly (1.0 = full output, 0.0 = fade to matte black)
        if (nodeOutput != null && nodeOutput.paramValue < 0.99f) {
            val dimAlpha = ((1f - nodeOutput.paramValue.coerceIn(0f, 1f)) * 255f).toInt().coerceIn(0, 255)
            val dimPaint = Paint().apply { color = Color.argb(dimAlpha, 14, 14, 16) }
            canvas.drawRect(0f, 0f, width, height, dimPaint)
        }

        // 3. Post-process Node Effects: Chromatic subtle rim split lines
        if (nodeChromatic != null && nodeChromatic.paramValue > 0.05f) {
            val alpha = (nodeChromatic.paramValue * 28f).toInt().coerceIn(0, 42)
            val tintPaint = Paint().apply {
                color = Color.argb(alpha, 236, 235, 230)
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
            }
            val offset = nodeChromatic.paramValue * width * 0.008f
            canvas.drawRect(offset, 0f, offset + 2f, height, tintPaint)
            canvas.drawRect(width - offset - 2f, 0f, width - offset, height, tintPaint)
        }

        // 4. Halftone print screen overlay (monochrome dot grid)
        if (nodeHalftone != null && nodeHalftone.paramValue > 0.05f) {
            val step = (14f + (1f - nodeHalftone.paramValue) * 14f).coerceAtLeast(10f)
            val dotR = step * 0.14f * nodeHalftone.paramValue.coerceIn(0.2f, 1f)
            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb((nodeHalftone.paramValue * 48f).toInt().coerceIn(0, 58), 18, 18, 20)
            }
            var y = step * 0.5f
            while (y < height) {
                var x = step * 0.5f
                while (x < width) {
                    canvas.drawCircle(x, y, dotR, dotPaint)
                    x += step
                }
                y += step
            }
        }

        // 5. Analog 35mm film grain overlay
        val grainStrength = (project.colorGrade.grain * 0.6f + (nodeGrain?.paramValue ?: 0f) * 0.55f).coerceIn(0f, 1f)
        if (grainStrength > 0.02f) {
            val grainBmp = GrainNoiseCache.getOrCreate()
            val shader = BitmapShader(grainBmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            // Shift grain slightly per frame for living analog film feel
            val shiftX = ((timeMs * 37L) % grainBmp.width).toFloat()
            val shiftY = ((timeMs * 53L) % grainBmp.height).toFloat()
            shader.setLocalMatrix(Matrix().apply { setTranslate(shiftX, shiftY) })
            val grainPaint = Paint().apply {
                this.shader = shader
                alpha = (grainStrength * 140f).toInt().coerceIn(0, 165)
            }
            canvas.drawRect(0f, 0f, width, height, grainPaint)
        }

        // 6. Edge vignette
        val vigStrength = (project.colorGrade.vignette * 0.65f + (nodeVig?.paramValue ?: 0f) * 0.48f).coerceIn(0f, 1f)
        if (vigStrength > 0.02f) {
            val radius = (min(width, height) * 0.85f).coerceAtLeast(32f)
            val vigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    width * 0.5f,
                    height * 0.5f,
                    radius,
                    intArrayOf(Color.TRANSPARENT, Color.argb((vigStrength * 195f).toInt().coerceIn(0, 220), 10, 10, 12)),
                    floatArrayOf(0.42f, 1.0f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width, height, vigPaint)
        }
    }

    private fun drawLayerWithEffects(
        canvas: Canvas,
        canvasW: Float,
        canvasH: Float,
        layer: EditorLayer,
        eval: EvaluatedLayerState,
        grade: ColorGrade,
        gradeMatrix: ColorMatrix,
        glowAmount: Float,
        bitmap: Bitmap?,
        timeMs: Long,
        highQualityExport: Boolean = false
    ) {
        val activeFx = layer.effects.filter { it.enabled && it.intensity > 0.01f }
        if (activeFx.isEmpty()) {
            drawLayer(canvas, canvasW, canvasH, layer, eval, grade, gradeMatrix, glowAmount, bitmap)
            return
        }
        val needsOffscreen = activeFx.any {
            it.type != com.example.model.EffectType.SHAKE && it.type != com.example.model.EffectType.S_SHAKE
        }
        val save = canvas.save()
        EffectsRenderer.applyTransformEffects(canvas, canvasW, canvasH, activeFx, timeMs)
        if (needsOffscreen && canvasW >= 32f && canvasH >= 32f) {
            val maxDim = if (highQualityExport) maxOf(canvasW, canvasH).coerceAtMost(3840f) else 440f
            val baseScale = min(1f, maxDim / maxOf(canvasW, canvasH))
            val bw = (canvasW * baseScale).toInt().coerceAtLeast(16)
            val bh = (canvasH * baseScale).toInt().coerceAtLeast(16)
            val offBmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            try {
                val offCanvas = Canvas(offBmp)
                offCanvas.scale(bw / canvasW, bh / canvasH)
                drawLayer(offCanvas, canvasW, canvasH, layer, eval, grade, gradeMatrix, glowAmount, bitmap)
                EffectsRenderer.applyPostEffects(canvas, canvasW, canvasH, offBmp, activeFx, timeMs)
            } finally {
                offBmp.recycle()
            }
        } else {
            drawLayer(canvas, canvasW, canvasH, layer, eval, grade, gradeMatrix, glowAmount, bitmap)
        }
        canvas.restoreToCount(save)
    }

    private fun drawLayer(
        canvas: Canvas,
        canvasW: Float,
        canvasH: Float,
        layer: EditorLayer,
        eval: EvaluatedLayerState,
        grade: ColorGrade,
        gradeMatrix: ColorMatrix,
        glowAmount: Float,
        bitmap: Bitmap?
    ) {
        val save = canvas.save()
        val cx = canvasW * 0.5f + eval.positionX * canvasW * 0.5f
        val cy = canvasH * 0.5f + eval.positionY * canvasH * 0.5f
        canvas.translate(cx, cy)
        canvas.rotate(eval.rotationDeg)
        canvas.scale(eval.scale, eval.scale)

        val alphaInt = (eval.opacity * 255f).toInt().coerceIn(0, 255)
        val xfer = when (layer.blendMode) {
            LayerBlendMode.NORMAL -> null
            LayerBlendMode.SCREEN -> PorterDuffXfermode(PorterDuff.Mode.SCREEN)
            LayerBlendMode.MULTIPLY -> PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
            LayerBlendMode.OVERLAY -> PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
            LayerBlendMode.ADD -> PorterDuffXfermode(PorterDuff.Mode.ADD)
            LayerBlendMode.DIFFERENCE -> PorterDuffXfermode(PorterDuff.Mode.LIGHTEN)
        }

        val activeFilter = if (eval.exposureOffset != 0f) {
            ColorMatrixColorFilter(buildColorMatrix(grade, extraExposure = eval.exposureOffset))
        } else {
            ColorMatrixColorFilter(gradeMatrix)
        }

        when (layer.type) {
            LayerType.IMAGE, LayerType.VIDEO -> {
                if (bitmap != null && !bitmap.isRecycled) {
                    val bmpAspect = bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1)
                    val dstAspect = canvasW / canvasH.coerceAtLeast(1f)
                    val drawW: Float
                    val drawH: Float
                    if (bmpAspect > dstAspect) {
                        drawH = canvasH
                        drawW = canvasH * bmpAspect
                    } else {
                        drawW = canvasW
                        drawH = canvasW / bmpAspect
                    }
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                        alpha = alphaInt
                        colorFilter = activeFilter
                        xfermode = xfer
                    }
                    canvas.drawBitmap(bitmap, null, RectF(-drawW * 0.5f, -drawH * 0.5f, drawW * 0.5f, drawH * 0.5f), paint)
                } else {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        alpha = alphaInt
                        shader = buildGradientShader(layer.gradient, canvasW * 0.8f, canvasH * 0.8f, eval.gradientAngleDeg)
                        xfermode = xfer
                    }
                    canvas.drawRect(-canvasW * 0.35f, -canvasH * 0.35f, canvasW * 0.35f, canvasH * 0.35f, paint)
                }
            }
            LayerType.SHAPE -> {
                val baseDim = min(canvasW, canvasH)
                val sw = baseDim * layer.shape.widthRatio
                val sh = baseDim * layer.shape.heightRatio
                val path = buildShapePath(layer.shape, sw, sh, eval.cornerRadius)

                if (glowAmount > 0.05f || layer.shape.shadowBlur > 1f) {
                    val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        color = Color.argb((eval.opacity * (30f + glowAmount * 52f)).toInt().coerceIn(0, 95), 236, 235, 230)
                    }
                    canvas.save()
                    canvas.scale(1.06f + glowAmount * 0.08f, 1.06f + glowAmount * 0.08f)
                    canvas.drawPath(path, glowPaint)
                    canvas.restore()
                }

                if (layer.shape.filled) {
                    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        alpha = alphaInt
                        shader = buildGradientShader(layer.gradient, sw, sh, eval.gradientAngleDeg)
                        xfermode = xfer
                    }
                    canvas.drawPath(path, fillPaint)
                }

                if (layer.shape.strokeWidth > 0.2f) {
                    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = layer.shape.strokeWidth * (baseDim / 420f).coerceAtLeast(1f)
                        color = layer.shape.strokeColorArgb.toInt()
                        alpha = alphaInt
                        strokeJoin = Paint.Join.ROUND
                        strokeCap = Paint.Cap.ROUND
                        if (layer.shape.dashEnabled) {
                            pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
                        }
                        xfermode = xfer
                    }
                    canvas.drawPath(path, strokePaint)
                }
            }
            LayerType.TEXT -> {
                val baseDim = min(canvasW, canvasH)
                val textSizePx = baseDim * 0.115f
                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = layer.accentTone.toInt()
                    alpha = alphaInt
                    textSize = textSizePx
                    textAlign = Paint.Align.CENTER
                    letterSpacing = 0.24f
                    typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                    setShadowLayer(glowAmount * 20f + 6f, 0f, 4f, Color.argb(140, 12, 12, 14))
                    xfermode = xfer
                }
                val yOffset = (textPaint.descent() + textPaint.ascent()) * 0.5f
                canvas.drawText(layer.textContent, 0f, -yOffset, textPaint)
            }
            LayerType.AUDIO -> Unit
        }
        canvas.restoreToCount(save)
    }
}
