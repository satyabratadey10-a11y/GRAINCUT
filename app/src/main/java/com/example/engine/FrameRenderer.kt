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
import com.example.model.ColorKeyframe
import com.example.model.EditorLayer
import com.example.model.EffectNode
import com.example.model.EffectType
import com.example.model.EvaluatedLayerState
import com.example.model.GradeAnimProperty
import com.example.model.GradientConfig
import com.example.model.GradientMode
import com.example.model.GradientStop
import com.example.model.KeyframeEngine
import com.example.model.LayerBlendMode
import com.example.model.LayerType
import com.example.model.NodeType
import com.example.model.ShapeProperties
import com.example.model.ShapeType
import com.example.model.TextAlignOption
import com.example.model.VideoProject
import com.example.ui.theme.GrainNoiseCache
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Shared high-precision Canvas frame renderer used by:
 * 1) Live 60fps editor preview
 * 2) Native MCP single-frame & contact-sheet PNG inspection
 * 3) Full-resolution RenderRust H.264 MP4 export
 *
 * Key guarantees:
 * - Full composite ColorGrade pass applies to background gradients, vector shapes, strokes, text, FX, and media.
 * - Topological node graph execution supports duplicate node types (e.g. two GLOW nodes stack in order).
 * - Full color keyframe evaluation for background stops, layer gradient stops, stroke, shadow, text, and split toning.
 */
object FrameRenderer {

    fun isNeutralGrade(grade: ColorGrade): Boolean {
        return abs(grade.exposure) < 0.002f &&
            abs(grade.contrast - 1.0f) < 0.002f &&
            abs(grade.highlights) < 0.002f &&
            abs(grade.shadows) < 0.002f &&
            abs(grade.saturation - 1.0f) < 0.002f &&
            abs(grade.vibrance) < 0.002f &&
            abs(grade.temperature) < 0.002f &&
            abs(grade.tint) < 0.002f &&
            abs(grade.fade) < 0.002f &&
            abs(grade.lift) < 0.002f &&
            abs(grade.gamma - 1.0f) < 0.002f &&
            abs(grade.gain - 1.0f) < 0.002f &&
            grade.splitToneBalance < 0.005f &&
            !grade.monochrome
    }

    fun evaluateColorGradeAt(project: VideoProject, timeMs: Long): ColorGrade {
        var g = project.colorGrade
        if (project.gradeKeyframes.isNotEmpty()) {
            fun eval(prop: GradeAnimProperty, base: Float): Float {
                val keys = project.gradeKeyframes.filter { it.property == prop }.sortedBy { it.timeMs }
                if (keys.isEmpty()) return base
                if (keys.size == 1) return keys.first().value.coerceIn(prop.minValue, prop.maxValue)
                if (timeMs <= keys.first().timeMs) return keys.first().value.coerceIn(prop.minValue, prop.maxValue)
                if (timeMs >= keys.last().timeMs) return keys.last().value.coerceIn(prop.minValue, prop.maxValue)
                for (i in 0 until keys.size - 1) {
                    val a = keys[i]
                    val b = keys[i + 1]
                    if (timeMs in a.timeMs..b.timeMs) {
                        val span = (b.timeMs - a.timeMs).coerceAtLeast(1L).toFloat()
                        val t = KeyframeEngine.applyEasing((timeMs - a.timeMs).toFloat() / span, a.easing, a.curve)
                        return (a.value + (b.value - a.value) * t).coerceIn(prop.minValue, prop.maxValue)
                    }
                }
                return base
            }
            g = g.copy(
                exposure = eval(GradeAnimProperty.EXPOSURE, g.exposure),
                contrast = eval(GradeAnimProperty.CONTRAST, g.contrast),
                highlights = eval(GradeAnimProperty.HIGHLIGHTS, g.highlights),
                shadows = eval(GradeAnimProperty.SHADOWS, g.shadows),
                saturation = eval(GradeAnimProperty.SATURATION, g.saturation),
                vibrance = eval(GradeAnimProperty.VIBRANCE, g.vibrance),
                temperature = eval(GradeAnimProperty.TEMPERATURE, g.temperature),
                tint = eval(GradeAnimProperty.TINT, g.tint),
                fade = eval(GradeAnimProperty.FADE, g.fade),
                grain = eval(GradeAnimProperty.GRAIN, g.grain),
                vignette = eval(GradeAnimProperty.VIGNETTE, g.vignette),
                lift = eval(GradeAnimProperty.LIFT, g.lift),
                gamma = eval(GradeAnimProperty.GAMMA, g.gamma),
                gain = eval(GradeAnimProperty.GAIN, g.gain),
                splitToneBalance = eval(GradeAnimProperty.SPLIT_TONE_BALANCE, g.splitToneBalance)
            )
        }
        val bgKeys = project.backgroundColorKeyframes
        if (bgKeys.isNotEmpty()) {
            val shadowKeys = bgKeys.filter { it.target == "shadow_tint" }
            val hiKeys = bgKeys.filter { it.target == "highlight_tint" }
            if (shadowKeys.isNotEmpty()) {
                g = g.copy(shadowTintArgb = ColorUtil.evaluateColorTrack(shadowKeys, timeMs, g.shadowTintArgb))
            }
            if (hiKeys.isNotEmpty()) {
                g = g.copy(highlightTintArgb = ColorUtil.evaluateColorTrack(hiKeys, timeMs, g.highlightTintArgb))
            }
        }
        return g
    }

    fun evaluateGradientAt(base: GradientConfig, colorKeyframes: List<ColorKeyframe>, timeMs: Long): GradientConfig {
        if (colorKeyframes.isEmpty()) return base
        val updatedStops = base.stops.mapIndexed { idx, stop ->
            val keys = colorKeyframes.filter { it.target == "gradient_stop:$idx" || it.target == "stop:$idx" }
            if (keys.isEmpty()) stop else stop.copy(colorArgb = ColorUtil.evaluateColorTrack(keys, timeMs, stop.colorArgb))
        }
        return base.copy(stops = updatedStops)
    }

    fun buildColorMatrix(grade: ColorGrade, extraExposure: Float = 0f, extraContrast: Float = 0f): ColorMatrix {
        val effSat = if (grade.monochrome) 0f else (grade.saturation + grade.vibrance * 0.45f).coerceIn(0f, 2.5f)
        val satMatrix = ColorMatrix().apply { setSaturation(effSat) }

        val contrast = (grade.contrast + extraContrast).coerceIn(0.2f, 2.4f)
        val exposureMul = 2.0.pow((grade.exposure + extraExposure).toDouble()).toFloat().coerceIn(0.25f, 4.0f)
        val highlightGain = (1f + grade.highlights * 0.32f).coerceIn(0.6f, 1.55f)
        val gainMul = grade.gain.coerceIn(0.25f, 2.5f)
        val slope = (contrast * exposureMul * highlightGain * gainMul).coerceIn(0.2f, 3.2f)

        val fadeShift = grade.fade.coerceIn(0f, 0.8f) * 95f
        val shadowLift = grade.shadows * 48f
        val liftShift = grade.lift * 120f
        val translate = (-0.5f * contrast + 0.5f) * 255f + fadeShift + shadowLift + liftShift

        // Meaningful visible cool/warm temperature & green/magenta tint shifts
        val temp = grade.temperature.coerceIn(-1f, 1f)
        val tint = grade.tint.coerceIn(-1f, 1f)
        val rScale = (1f + temp * 0.28f + tint * 0.14f).coerceIn(0.45f, 1.65f)
        val gScale = (1f - tint * 0.22f).coerceIn(0.45f, 1.65f)
        val bScale = (1f - temp * 0.32f + tint * 0.14f).coerceIn(0.45f, 1.65f)
        val rBias = temp * 58f + tint * 24f
        val gBias = -tint * 34f
        val bBias = -temp * 64f + tint * 24f

        val ct = ColorMatrix(
            floatArrayOf(
                slope * rScale, 0f, 0f, 0f, translate + rBias,
                0f, slope * gScale, 0f, 0f, translate + gBias,
                0f, 0f, slope * bScale, 0f, translate + bBias,
                0f, 0f, 0f, 1f, 0f
            )
        )
        ct.preConcat(satMatrix)
        return ct
    }

    /**
     * Applies full final-composite color grading (ColorMatrix + non-linear gamma & split-toning)
     * across EVERY pixel including background gradients, vector shapes, strokes, text, FX, and media.
     */
    private fun applyCompositeColorGrade(
        src: Bitmap,
        grade: ColorGrade,
        extraContrast: Float
    ): Bitmap {
        val matrix = buildColorMatrix(grade, extraContrast = extraContrast)
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(matrix)
        })

        // Apply non-linear gamma and/or shadow/highlight split-toning only when non-neutral
        val needsGamma = abs(grade.gamma - 1.0f) > 0.015f
        val needsSplit = grade.splitToneBalance > 0.01f
        if (needsGamma || needsSplit) {
            val invGamma = (1f / grade.gamma.coerceIn(0.25f, 2.5f))
            val bal = grade.splitToneBalance.coerceIn(0f, 1f)
            val sr = ColorUtil.redF(grade.shadowTintArgb) - 0.5f
            val sg = ColorUtil.greenF(grade.shadowTintArgb) - 0.5f
            val sb = ColorUtil.blueF(grade.shadowTintArgb) - 0.5f
            val hr = ColorUtil.redF(grade.highlightTintArgb) - 0.5f
            val hg = ColorUtil.greenF(grade.highlightTintArgb) - 0.5f
            val hb = ColorUtil.blueF(grade.highlightTintArgb) - 0.5f
            val w = out.width
            val h = out.height
            val pixels = IntArray(w * h)
            out.getPixels(pixels, 0, w, 0, 0, w, h)
            val gammaLut = if (needsGamma) {
                IntArray(256) { i ->
                    ((i / 255f).pow(invGamma) * 255f).roundToInt().coerceIn(0, 255)
                }
            } else null
            for (i in pixels.indices) {
                val px = pixels[i]
                val a = (px ushr 24) and 0xFF
                var r = (px ushr 16) and 0xFF
                var g = (px ushr 8) and 0xFF
                var b = px and 0xFF
                if (gammaLut != null) {
                    r = gammaLut[r]
                    g = gammaLut[g]
                    b = gammaLut[b]
                }
                if (needsSplit) {
                    val lum = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
                    val sW = (1f - lum) * bal * 110f
                    val hW = lum * bal * 110f
                    r = (r + sr * sW + hr * hW).roundToInt().coerceIn(0, 255)
                    g = (g + sg * sW + hg * hW).roundToInt().coerceIn(0, 255)
                    b = (b + sb * sW + hb * hW).roundToInt().coerceIn(0, 255)
                }
                pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            out.setPixels(pixels, 0, w, 0, 0, w, h)
        }
        return out
    }

    fun buildGradientShader(
        gradient: GradientConfig,
        width: Float,
        height: Float,
        angleOverrideDeg: Float? = null
    ): Shader {
        val sorted = gradient.stops.sortedBy { it.position }
        val baseColors = if (sorted.size >= 2) {
            sorted.map { it.colorArgb.toInt() }.toIntArray()
        } else {
            val c = sorted.firstOrNull()?.colorArgb?.toInt() ?: 0xFFECEBE6.toInt()
            intArrayOf(c, c)
        }
        val basePositions = if (sorted.size >= 2) {
            sorted.map { it.position.coerceIn(0f, 1f) }.toFloatArray()
        } else {
            floatArrayOf(0f, 1f)
        }
        val angleDeg = angleOverrideDeg ?: gradient.angleDeg
        val angleRad = Math.toRadians(angleDeg.toDouble())
        val cx = width * gradient.centerX
        val cy = height * gradient.centerY

        return when (gradient.mode) {
            GradientMode.SOLID -> {
                val c = baseColors.first()
                LinearGradient(0f, 0f, 1f, 1f, c, c, Shader.TileMode.CLAMP)
            }
            GradientMode.LINEAR -> {
                val half = min(width, height) * 0.72f
                val dx = cos(angleRad).toFloat() * half
                val dy = sin(angleRad).toFloat() * half
                LinearGradient(cx - dx, cy - dy, cx + dx, cy + dy, baseColors, basePositions, Shader.TileMode.CLAMP)
            }
            GradientMode.RADIAL -> {
                val radius = (min(width, height) * 0.65f * gradient.radiusScale).coerceAtLeast(16f)
                RadialGradient(cx, cy, radius, baseColors, basePositions, Shader.TileMode.CLAMP)
            }
            GradientMode.SWEEP -> {
                val spanFrac = ((gradient.sweepEndDeg - gradient.sweepStartDeg).coerceIn(10f, 360f) / 360f)
                val mappedPos = basePositions.map { (it * spanFrac).coerceIn(0f, 1f) }.toFloatArray()
                val matrix = Matrix().apply {
                    postRotate(angleDeg + gradient.sweepStartDeg, cx, cy)
                }
                SweepGradient(cx, cy, baseColors, mappedPos).apply { setLocalMatrix(matrix) }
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

    /**
     * Resolves the ordered list of active non-bypassed nodes reachable along the DAG.
     * Supports duplicate node types (e.g., two GLOW nodes both execute in order!).
     */
    fun resolveActiveNodeChain(project: VideoProject): List<EffectNode> {
        if (project.nodes.isEmpty()) return emptyList()
        val byId = project.nodes.associateBy { it.id }
        val adjacency = mutableMapOf<String, MutableList<String>>()
        val inDegree = mutableMapOf<String, Int>()
        project.nodes.forEach { inDegree[it.id] = 0 }
        for (conn in project.nodeConnections) {
            if (conn.fromNodeId in byId && conn.toNodeId in byId) {
                adjacency.getOrPut(conn.fromNodeId) { mutableListOf() }.add(conn.toNodeId)
                inDegree[conn.toNodeId] = (inDegree[conn.toNodeId] ?: 0) + 1
            }
        }

        val inputNode = project.nodes.firstOrNull { it.type == NodeType.MEDIA_INPUT }
        val reachable = mutableSetOf<String>()
        if (inputNode != null && project.nodeConnections.isNotEmpty()) {
            val queue = ArrayDeque<String>()
            queue.add(inputNode.id)
            reachable.add(inputNode.id)
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                adjacency[cur]?.forEach { nxt ->
                    if (reachable.add(nxt)) queue.add(nxt)
                }
            }
        }

        // If no explicit path connects input -> output, fall back to all non-bypassed nodes in list order
        val candidates = if (reachable.size > 1) {
            project.nodes.filter { it.id in reachable }
        } else {
            project.nodes
        }

        // Kahn topological sort among candidates for deterministic stacking order
        val candIds = candidates.map { it.id }.toSet()
        val deg = candidates.associate { n ->
            n.id to project.nodeConnections.count { it.fromNodeId in candIds && it.toNodeId == n.id }
        }.toMutableMap()
        val queue = ArrayDeque<EffectNode>()
        candidates.filter { (deg[it.id] ?: 0) == 0 }.forEach { queue.add(it) }
        val sorted = mutableListOf<EffectNode>()
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            sorted.add(node)
            adjacency[node.id]?.forEach { nxtId ->
                if (nxtId in candIds) {
                    val d = (deg[nxtId] ?: 1) - 1
                    deg[nxtId] = d
                    if (d == 0) byId[nxtId]?.let { queue.add(it) }
                }
            }
        }
        // Append any cycle leftovers safely
        val seen = sorted.map { it.id }.toSet()
        candidates.forEach { if (it.id !in seen) sorted.add(it) }
        return sorted.filter { !it.bypassed }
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
        val evalGrade = evaluateColorGradeAt(project, timeMs)
        val evalBg = evaluateGradientAt(project.backgroundGradient, project.backgroundColorKeyframes, timeMs)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = buildGradientShader(evalBg, width, height)
        }

        // Walk connected non-bypassed nodes in DAG order (duplicate types ALL stack!)
        val activeNodes = resolveActiveNodeChain(project)
        val nodeTransforms = activeNodes.filter { it.type == NodeType.TRANSFORM }
        val nodeGrades = activeNodes.filter { it.type == NodeType.COLOR_GRADE }
        val nodeGlows = activeNodes.filter { it.type == NodeType.GLOW }
        val nodeBlurs = activeNodes.filter { it.type == NodeType.BLUR }
        val nodeChromatics = activeNodes.filter { it.type == NodeType.CHROMATIC }
        val nodeHalftones = activeNodes.filter { it.type == NodeType.HALFTONE }
        val nodeGrains = activeNodes.filter { it.type == NodeType.FILM_GRAIN }
        val nodeVigs = activeNodes.filter { it.type == NodeType.VIGNETTE }
        val nodeOutputs = activeNodes.filter { it.type == NodeType.OUTPUT }

        val nodeContrastBoost = nodeGrades.sumOf { ((it.paramValue - 0.5f) * 0.9f).toDouble() }.toFloat()
        val activeMasterFx = project.effects.filter { it.enabled }.map { EffectsRenderer.evaluateEffectAt(it, timeMs) }.filter { it.intensity > 0.01f }
        val needsFxPostPass = activeMasterFx.any {
            it.type != EffectType.SHAKE && it.type != EffectType.S_SHAKE
        }
        val blurAmount = nodeBlurs.sumOf { it.paramValue.coerceIn(0f, 1f).toDouble() }.toFloat().coerceIn(0f, 1f)
        val totalNodeGlow = nodeGlows.sumOf { it.paramValue.toDouble() }.toFloat()
        val needsFullGradePass = !isNeutralGrade(evalGrade) || abs(nodeContrastBoost) > 0.005f
        val needsCompositeBuffer = (blurAmount > 0.03f || needsFxPostPass || needsFullGradePass || nodeGlows.isNotEmpty() || nodeChromatics.isNotEmpty()) && width >= 32f && height >= 32f

        val orderedLayers = project.layers.sortedBy { it.zIndex }

        if (!needsCompositeBuffer) {
            // Fast zero-allocation direct path when neutral grade & no post FX
            val saveCount = canvas.save()
            canvas.drawRect(0f, 0f, width, height, bgPaint)
            nodeTransforms.forEach { nt ->
                val s = 0.7f + nt.paramValue * 0.6f
                canvas.scale(s, s, width * 0.5f, height * 0.5f)
            }
            if (activeMasterFx.isNotEmpty()) {
                EffectsRenderer.applyTransformEffects(canvas, width, height, activeMasterFx, timeMs, project.durationMs)
            }
            for (layer in orderedLayers) {
                if (!KeyframeEngine.isLayerActiveAt(layer, timeMs)) continue
                if (layer.type == LayerType.AUDIO) continue
                val eval = KeyframeEngine.evaluateLayerAt(layer, timeMs)
                drawLayerWithEffects(
                    canvas, width, height, layer, eval, evalGrade,
                    0f, bitmapLookup(layer), timeMs, project.durationMs, highQualityExport
                )
            }
            canvas.restoreToCount(saveCount)
        } else {
            val maxDim = if (highQualityExport) maxOf(width, height).coerceAtMost(3840f) else 640f
            val blurScale = if (blurAmount > 0.03f) (1f - blurAmount * 0.85f).coerceIn(0.08f, 0.78f) else 1f
            val baseScale = min(1f, maxDim / maxOf(width, height))
            val bw = (width * baseScale * blurScale).toInt().coerceAtLeast(16)
            val bh = (height * baseScale * blurScale).toInt().coerceAtLeast(16)

            val sceneBmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            var workingBmp = sceneBmp
            try {
                val sceneCanvas = Canvas(sceneBmp)
                sceneCanvas.scale(bw / width, bh / height)
                sceneCanvas.drawRect(0f, 0f, width, height, bgPaint)
                sceneCanvas.save()
                nodeTransforms.forEach { nt ->
                    val s = 0.7f + nt.paramValue * 0.6f
                    sceneCanvas.scale(s, s, width * 0.5f, height * 0.5f)
                }
                if (activeMasterFx.isNotEmpty()) {
                    EffectsRenderer.applyTransformEffects(sceneCanvas, width, height, activeMasterFx, timeMs, project.durationMs)
                }
                for (layer in orderedLayers) {
                    if (!KeyframeEngine.isLayerActiveAt(layer, timeMs)) continue
                    if (layer.type == LayerType.AUDIO) continue
                    val eval = KeyframeEngine.evaluateLayerAt(layer, timeMs)
                    drawLayerWithEffects(
                        sceneCanvas, width, height, layer, eval, evalGrade,
                        totalNodeGlow.coerceAtMost(0f), bitmapLookup(layer), timeMs, project.durationMs, highQualityExport
                    )
                }
                sceneCanvas.restore()

                // Apply master post FX into a clean buffer if needed
                if (needsFxPostPass) {
                    val fxBmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                    val fxCanvas = Canvas(fxBmp)
                    EffectsRenderer.applyPostEffects(fxCanvas, bw.toFloat(), bh.toFloat(), workingBmp, activeMasterFx, timeMs)
                    if (workingBmp !== fxBmp) workingBmp.recycle()
                    workingBmp = fxBmp
                }

                // Execute EVERY active GLOW node in order so duplicates visibly stack!
                if (nodeGlows.isNotEmpty()) {
                    val glowCanvas = Canvas(workingBmp)
                    for (gn in nodeGlows) {
                        val p = gn.paramValue.coerceIn(0f, 1f)
                        if (p > 0.01f) {
                            EffectsRenderer.drawTintedMultiPassBloom(
                                canvas = glowCanvas,
                                source = workingBmp,
                                width = bw.toFloat(),
                                height = bh.toFloat(),
                                intensity = p,
                                radiusParam = (0.35f + p * 0.5f).coerceIn(0.1f, 1f),
                                exposureParam = 0.45f + p * 0.45f,
                                softnessParam = 0.7f,
                                thresholdParam = 0.25f,
                                tintArgb = 0xFFFFFFFF,
                                blendMode = LayerBlendMode.SCREEN,
                                passes = 3
                            )
                        }
                    }
                }

                // Execute EVERY active CHROMATIC node in order
                if (nodeChromatics.isNotEmpty()) {
                    val cCanvas = Canvas(workingBmp)
                    for (cn in nodeChromatics) {
                        val p = cn.paramValue.coerceIn(0f, 1f)
                        if (p > 0.02f) {
                            val offset = p * bw * 0.022f
                            val rPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                                colorFilter = ColorMatrixColorFilter(
                                    ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
                                )
                                xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                                alpha = (p * 170f).toInt().coerceIn(25, 195)
                            }
                            val bPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                                colorFilter = ColorMatrixColorFilter(
                                    ColorMatrix(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0.2f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))
                                )
                                xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
                                alpha = (p * 170f).toInt().coerceIn(25, 195)
                            }
                            cCanvas.drawBitmap(workingBmp, null, RectF(offset, 0f, bw + offset, bh.toFloat()), rPaint)
                            cCanvas.drawBitmap(workingBmp, null, RectF(-offset, 0f, bw - offset, bh.toFloat()), bPaint)
                        }
                    }
                }

                // Apply FULL composite ColorGrade to background, vector shapes, strokes, text, FX & media!
                if (needsFullGradePass) {
                    val graded = applyCompositeColorGrade(workingBmp, evalGrade, nodeContrastBoost)
                    if (workingBmp !== graded) workingBmp.recycle()
                    workingBmp = graded
                }

                canvas.drawBitmap(
                    workingBmp,
                    null,
                    RectF(0f, 0f, width, height),
                    Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                )
            } finally {
                if (!workingBmp.isRecycled) workingBmp.recycle()
                if (workingBmp !== sceneBmp && !sceneBmp.isRecycled) sceneBmp.recycle()
            }
        }

        // Halftone print screen overlays (stacking)
        for (nodeHalftone in nodeHalftones) {
            if (nodeHalftone.paramValue > 0.05f) {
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
        }

        // Analog 35mm film grain overlay
        val nodeGrainSum = nodeGrains.sumOf { it.paramValue.toDouble() }.toFloat()
        val grainStrength = (evalGrade.grain * 0.6f + nodeGrainSum * 0.55f).coerceIn(0f, 1f)
        if (grainStrength > 0.02f) {
            val grainBmp = GrainNoiseCache.getOrCreate()
            val shader = BitmapShader(grainBmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            val shiftX = ((timeMs * 37L) % grainBmp.width).toFloat()
            val shiftY = ((timeMs * 53L) % grainBmp.height).toFloat()
            shader.setLocalMatrix(Matrix().apply { setTranslate(shiftX, shiftY) })
            val grainPaint = Paint().apply {
                this.shader = shader
                alpha = (grainStrength * 140f).toInt().coerceIn(0, 165)
            }
            canvas.drawRect(0f, 0f, width, height, grainPaint)
        }

        // Edge vignette
        val nodeVigSum = nodeVigs.sumOf { it.paramValue.toDouble() }.toFloat()
        val vigStrength = (evalGrade.vignette * 0.65f + nodeVigSum * 0.48f).coerceIn(0f, 1f)
        if (vigStrength > 0.02f) {
            val radius = (min(width, height) * 0.85f).coerceAtLeast(32f)
            val vigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    width * 0.5f, height * 0.5f, radius,
                    intArrayOf(Color.TRANSPARENT, Color.argb((vigStrength * 195f).toInt().coerceIn(0, 220), 10, 10, 12)),
                    floatArrayOf(0.42f, 1.0f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width, height, vigPaint)
        }

        // Master Out mix fade
        val nodeOutput = nodeOutputs.lastOrNull()
        if (nodeOutput != null && nodeOutput.paramValue < 0.99f) {
            val dimAlpha = ((1f - nodeOutput.paramValue.coerceIn(0f, 1f)) * 255f).toInt().coerceIn(0, 255)
            val dimPaint = Paint().apply { color = Color.argb(dimAlpha, 14, 14, 16) }
            canvas.drawRect(0f, 0f, width, height, dimPaint)
        }
    }

    private fun drawLayerWithEffects(
        canvas: Canvas,
        canvasW: Float,
        canvasH: Float,
        layer: EditorLayer,
        eval: EvaluatedLayerState,
        grade: ColorGrade,
        glowAmount: Float,
        bitmap: Bitmap?,
        timeMs: Long,
        durationMs: Long,
        highQualityExport: Boolean
    ) {
        val localTime = (timeMs - layer.startMs).coerceAtLeast(0L)
        val activeFx = layer.effects.filter { it.enabled }.map { EffectsRenderer.evaluateEffectAt(it, localTime) }.filter { it.intensity > 0.01f }
        if (activeFx.isEmpty()) {
            drawLayer(canvas, canvasW, canvasH, layer, eval, grade, glowAmount, bitmap, localTime)
            return
        }
        val needsOffscreen = activeFx.any {
            it.type != EffectType.SHAKE && it.type != EffectType.S_SHAKE
        }
        val save = canvas.save()
        EffectsRenderer.applyTransformEffects(canvas, canvasW, canvasH, activeFx, localTime, durationMs)
        if (needsOffscreen && canvasW >= 32f && canvasH >= 32f) {
            val maxDim = if (highQualityExport) maxOf(canvasW, canvasH).coerceAtMost(3840f) else 600f
            val baseScale = min(1f, maxDim / maxOf(canvasW, canvasH))
            val bw = (canvasW * baseScale).toInt().coerceAtLeast(16)
            val bh = (canvasH * baseScale).toInt().coerceAtLeast(16)
            val offBmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            try {
                val offCanvas = Canvas(offBmp)
                offCanvas.scale(bw / canvasW, bh / canvasH)
                drawLayer(offCanvas, canvasW, canvasH, layer, eval, grade, glowAmount, bitmap, localTime)
                EffectsRenderer.applyPostEffects(canvas, canvasW, canvasH, offBmp, activeFx, localTime)
            } finally {
                offBmp.recycle()
            }
        } else {
            drawLayer(canvas, canvasW, canvasH, layer, eval, grade, glowAmount, bitmap, localTime)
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
        glowAmount: Float,
        bitmap: Bitmap?,
        localTimeMs: Long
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

        // Per-layer exposure keyframe filter only (full master ColorGrade is applied to final composite!)
        val localExposureFilter = if (abs(eval.exposureOffset) > 0.005f) {
            ColorMatrixColorFilter(buildColorMatrix(ColorGrade(exposure = eval.exposureOffset)))
        } else null

        val evalGradient = evaluateGradientAt(layer.gradient, layer.colorKeyframes, localTimeMs)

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
                        colorFilter = localExposureFilter
                        xfermode = xfer
                    }
                    canvas.drawBitmap(bitmap, null, RectF(-drawW * 0.5f, -drawH * 0.5f, drawW * 0.5f, drawH * 0.5f), paint)
                } else if (layer.type == LayerType.VIDEO) {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        alpha = alphaInt
                        color = Color.rgb(20, 20, 24)
                        xfermode = xfer
                    }
                    canvas.drawRect(-canvasW * 0.5f, -canvasH * 0.5f, canvasW * 0.5f, canvasH * 0.5f, paint)
                } else {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        alpha = alphaInt
                        shader = buildGradientShader(evalGradient, canvasW * 0.8f, canvasH * 0.8f, eval.gradientAngleDeg)
                        colorFilter = localExposureFilter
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

                val strokeColorKeys = layer.colorKeyframes.filter { it.target == "stroke_color" }
                val shadowColorKeys = layer.colorKeyframes.filter { it.target == "shadow_color" }
                val effectiveStrokeColor = if (strokeColorKeys.isNotEmpty()) {
                    ColorUtil.evaluateColorTrack(strokeColorKeys, localTimeMs, layer.shape.strokeColorArgb)
                } else layer.shape.strokeColorArgb
                val effectiveShadowColor = if (shadowColorKeys.isNotEmpty()) {
                    ColorUtil.evaluateColorTrack(shadowColorKeys, localTimeMs, layer.shape.shadowColorArgb)
                } else layer.shape.shadowColorArgb

                if (glowAmount > 0.05f || layer.shape.shadowBlur > 1f) {
                    val sc = effectiveShadowColor.toInt()
                    val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        color = Color.argb(
                            (eval.opacity * (32f + glowAmount * 52f)).toInt().coerceIn(0, 120),
                            Color.red(sc), Color.green(sc), Color.blue(sc)
                        )
                        colorFilter = localExposureFilter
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
                        shader = buildGradientShader(evalGradient, sw, sh, eval.gradientAngleDeg)
                        colorFilter = localExposureFilter
                        xfermode = xfer
                    }
                    canvas.drawPath(path, fillPaint)
                }

                if (layer.shape.strokeWidth > 0.2f) {
                    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = layer.shape.strokeWidth * (baseDim / 420f).coerceAtLeast(1f)
                        color = effectiveStrokeColor.toInt()
                        alpha = alphaInt
                        strokeJoin = Paint.Join.ROUND
                        strokeCap = Paint.Cap.ROUND
                        if (layer.shape.dashEnabled) {
                            val dLen = layer.shape.dashLength.coerceAtLeast(2f)
                            val dGap = layer.shape.dashGap.coerceAtLeast(2f)
                            pathEffect = DashPathEffect(floatArrayOf(dLen, dGap), 0f)
                        }
                        colorFilter = localExposureFilter
                        xfermode = xfer
                    }
                    canvas.drawPath(path, strokePaint)
                }
            }
            LayerType.TEXT -> {
                val baseDim = min(canvasW, canvasH)
                val ts = layer.textStyle
                val isCaptionLike = layer.textContent.contains(' ') || layer.textContent.length > 12 || layer.name.startsWith("CC:", ignoreCase = true)
                val basePx = if (isCaptionLike) baseDim * 0.068f else baseDim * 0.115f
                val textSizePx = (basePx * ts.sizeScale.coerceIn(0.3f, 3.0f))

                val textColorKeys = layer.colorKeyframes.filter { it.target == "text_color" }
                val baseTextColor = ts.colorArgb ?: layer.accentTone
                val effectiveTextColor = if (textColorKeys.isNotEmpty()) {
                    ColorUtil.evaluateColorTrack(textColorKeys, localTimeMs, baseTextColor)
                } else baseTextColor

                val family = when (ts.fontFamily.lowercase()) {
                    "serif" -> Typeface.SERIF
                    "mono", "monospace" -> Typeface.MONOSPACE
                    else -> Typeface.SANS_SERIF
                }
                val styleBits = when {
                    ts.bold && ts.italic -> Typeface.BOLD_ITALIC
                    ts.bold -> Typeface.BOLD
                    ts.italic -> Typeface.ITALIC
                    else -> Typeface.NORMAL
                }
                val align = when (ts.alignment) {
                    TextAlignOption.LEFT -> Paint.Align.LEFT
                    TextAlignOption.CENTER -> Paint.Align.CENTER
                    TextAlignOption.RIGHT -> Paint.Align.RIGHT
                }
                val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = effectiveTextColor.toInt()
                    alpha = alphaInt
                    textSize = textSizePx
                    textAlign = align
                    letterSpacing = ts.letterSpacing.coerceIn(-0.1f, 1.0f)
                    typeface = Typeface.create(family, styleBits)
                    if (ts.useGradient) {
                        shader = buildGradientShader(evalGradient, canvasW * 0.8f, textSizePx * 2f, eval.gradientAngleDeg)
                    }
                    setShadowLayer(glowAmount * 20f + 8f, 0f, 4f, Color.argb(185, 8, 8, 10))
                    colorFilter = localExposureFilter
                    xfermode = xfer
                }
                val effectiveOutlineWidth = if (ts.outlineWidth > 0.1f) ts.outlineWidth * (baseDim / 420f).coerceAtLeast(1f)
                else if (isCaptionLike) (textSizePx * 0.14f).coerceAtLeast(3f) else 0f

                val outlinePaint = Paint(textPaint).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = effectiveOutlineWidth
                    strokeJoin = Paint.Join.ROUND
                    strokeCap = Paint.Cap.ROUND
                    shader = null
                    color = ts.outlineColorArgb.toInt()
                    alpha = (eval.opacity * Color.alpha(ts.outlineColorArgb.toInt())).toInt().coerceIn(0, 255)
                    clearShadowLayer()
                }
                val maxLineWidth = canvasW * 0.84f
                val lines = wrapCaptionLines(layer.textContent, textPaint, maxLineWidth)
                val lineHeight = textSizePx * 1.24f
                val blockHeight = lines.size * lineHeight
                val firstBaselineY = -blockHeight * 0.5f + lineHeight * 0.78f
                val xAnchor = when (ts.alignment) {
                    TextAlignOption.LEFT -> -canvasW * 0.42f
                    TextAlignOption.CENTER -> 0f
                    TextAlignOption.RIGHT -> canvasW * 0.42f
                }
                lines.forEachIndexed { idx, line ->
                    val y = firstBaselineY + idx * lineHeight
                    if (effectiveOutlineWidth > 0.1f) {
                        canvas.drawText(line, xAnchor, y, outlinePaint)
                    }
                    canvas.drawText(line, xAnchor, y, textPaint)
                }
            }
            LayerType.AUDIO -> Unit
        }
        canvas.restoreToCount(save)
    }

    /**
     * Renders a single frame directly to a Bitmap for MCP visual inspection.
     */
    fun renderFrameToBitmap(
        project: VideoProject,
        timeMs: Long,
        targetWidth: Int,
        bitmapLookup: (EditorLayer) -> Bitmap?
    ): Bitmap {
        val safeW = targetWidth.coerceIn(64, 1920).let { if (it % 2 == 1) it + 1 else it }
        val ratio = project.aspectRatio
        val safeH = ((safeW.toFloat() * ratio.baseH) / ratio.baseW).roundToInt().coerceIn(64, 1920).let { if (it % 2 == 1) it + 1 else it }
        val bmp = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        renderProjectFrame(
            canvas = c,
            width = safeW.toFloat(),
            height = safeH.toFloat(),
            project = project,
            timeMs = timeMs.coerceAtLeast(0L),
            bitmapLookup = bitmapLookup,
            highQualityExport = safeW >= 720
        )
        return bmp
    }

    /**
     * Renders a labeled multi-frame contact sheet grid so any AI agent can inspect
     * animation, color transitions, bloom, and shake across the entire timeline in one call.
     */
    fun renderContactSheetBitmap(
        project: VideoProject,
        timesMs: List<Long>,
        columns: Int = 3,
        cellWidth: Int = 360,
        bitmapLookup: (EditorLayer) -> Bitmap?
    ): Bitmap {
        val safeTimes = timesMs.ifEmpty { listOf(0L) }
        val cols = columns.coerceIn(1, 6).coerceAtMost(safeTimes.size)
        val rows = ((safeTimes.size + cols - 1) / cols).coerceAtLeast(1)
        val cellW = cellWidth.coerceIn(160, 640)
        val cellH = ((cellW.toFloat() * project.aspectRatio.baseH) / project.aspectRatio.baseW).roundToInt().coerceIn(90, 640)
        val pad = 12
        val headerH = 26
        val sheetW = cols * cellW + (cols + 1) * pad
        val sheetH = rows * (cellH + headerH) + (rows + 1) * pad
        val sheet = Bitmap.createBitmap(sheetW, sheetH, Bitmap.Config.ARGB_8888)
        val sc = Canvas(sheet)
        sc.drawColor(Color.rgb(16, 16, 18))

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(236, 235, 230)
            textSize = 16f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val borderPaint = Paint().apply {
            color = Color.rgb(58, 58, 62)
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        }

        safeTimes.forEachIndexed { idx, tMs ->
            val col = idx % cols
            val row = idx / cols
            val x = pad + col * (cellW + pad)
            val y = pad + row * (cellH + headerH + pad)
            val tc = KeyframeEngine.formatTimecode(tMs, project.fps)
            sc.drawText("#${idx + 1} · ${tMs}ms ($tc)", x.toFloat(), (y + 18).toFloat(), labelPaint)
            val frame = renderFrameToBitmap(project, tMs, cellW, bitmapLookup)
            val dst = RectF(x.toFloat(), (y + headerH).toFloat(), (x + cellW).toFloat(), (y + headerH + cellH).toFloat())
            sc.drawBitmap(frame, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
            sc.drawRect(dst, borderPaint)
            frame.recycle()
        }
        return sheet
    }

    fun writeBitmapPng(bitmap: Bitmap, outFile: File): File {
        outFile.parentFile?.mkdirs()
        FileOutputStream(outFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
            fos.flush()
        }
        return outFile
    }

    private fun wrapCaptionLines(text: String, paint: Paint, maxWidth: Float): List<String> {
        val rawParagraphs = text.trim().split('\n')
        val out = mutableListOf<String>()
        for (para in rawParagraphs) {
            val words = para.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) continue
            var line = words.first()
            for (i in 1 until words.size) {
                val candidate = "$line ${words[i]}"
                if (paint.measureText(candidate) <= maxWidth) {
                    line = candidate
                } else {
                    out.add(line)
                    line = words[i]
                }
            }
            out.add(line)
        }
        return if (out.isEmpty()) listOf(text) else out.take(4)
    }
}
