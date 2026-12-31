package com.example.model

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow

/**
 * Real-time keyframe interpolation engine evaluating Cubic Bezier, Spring, Linear,
 * EaseIn, EaseOut, EaseInOut, and Hold segments at 60fps.
 */
object KeyframeEngine {

    val curvePresets: List<Pair<String, BezierCurve>> = listOf(
        "Silk" to BezierCurve(0.22f, 1.0f, 0.36f, 1.0f),
        "Snap" to BezierCurve(0.85f, 0.0f, 0.15f, 1.0f),
        "Overshoot" to BezierCurve(0.34f, 1.48f, 0.64f, 1.0f),
        "Expo Out" to BezierCurve(0.16f, 1.0f, 0.30f, 1.0f),
        "Ease In" to BezierCurve(0.64f, 0.0f, 0.78f, 0.0f),
        "Whip" to BezierCurve(0.90f, 0.05f, 0.12f, 0.98f),
        "Linear" to BezierCurve(0.0f, 0.0f, 1.0f, 1.0f)
    )

    fun evaluateBezier(tRaw: Float, curve: BezierCurve): Float {
        val x = tRaw.coerceIn(0f, 1f)
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        val x1 = curve.x1.coerceIn(0f, 1f)
        val x2 = curve.x2.coerceIn(0f, 1f)
        val y1 = curve.y1
        val y2 = curve.y2

        // Solve Bx(u) = x using Newton-Raphson with bisection safeguard
        var u = x
        var lo = 0f
        var hi = 1f
        repeat(8) {
            val bx = sampleBezierAxis(u, x1, x2) - x
            if (abs(bx) < 1e-4f) return@repeat
            if (bx > 0f) hi = u else lo = u
            val dbx = sampleBezierDerivative(u, x1, x2)
            u = if (abs(dbx) > 1e-5f) {
                val next = u - bx / dbx
                if (next in lo..hi) next else (lo + hi) * 0.5f
            } else {
                (lo + hi) * 0.5f
            }
        }
        return sampleBezierAxis(u.coerceIn(0f, 1f), y1, y2)
    }

    private fun sampleBezierAxis(u: Float, p1: Float, p2: Float): Float {
        val inv = 1f - u
        return 3f * inv * inv * u * p1 + 3f * inv * u * u * p2 + u * u * u
    }

    private fun sampleBezierDerivative(u: Float, p1: Float, p2: Float): Float {
        val inv = 1f - u
        return 3f * inv * inv * p1 + 6f * inv * u * (p2 - p1) + 3f * u * u * (1f - p2)
    }

    fun applyEasing(tRaw: Float, easing: EasingType, curve: BezierCurve): Float {
        val t = tRaw.coerceIn(0f, 1f)
        return when (easing) {
            EasingType.LINEAR -> t
            EasingType.HOLD -> if (t < 1f) 0f else 1f
            EasingType.EASE_IN -> t * t * t
            EasingType.EASE_OUT -> 1f - (1f - t).pow(3)
            EasingType.EASE_IN_OUT -> if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).pow(3) / 2f
            EasingType.BEZIER -> evaluateBezier(t, curve)
            EasingType.SPRING -> {
                if (t == 0f || t == 1f) t
                else 1f - exp(-6.0f * t) * cos(12.5f * t)
            }
        }
    }

    fun evaluateProperty(
        layer: EditorLayer,
        property: AnimatableProperty,
        timeMs: Long,
        baseValue: Float
    ): Float {
        val keys = layer.keyframes
            .asSequence()
            .filter { it.property == property }
            .sortedBy { it.timeMs }
            .toList()
        if (keys.isEmpty()) return baseValue
        if (keys.size == 1) return keys.first().value
        if (timeMs <= keys.first().timeMs) return keys.first().value
        if (timeMs >= keys.last().timeMs) return keys.last().value

        for (i in 0 until keys.size - 1) {
            val a = keys[i]
            val b = keys[i + 1]
            if (timeMs in a.timeMs..b.timeMs) {
                val span = (b.timeMs - a.timeMs).coerceAtLeast(1L).toFloat()
                val progress = (timeMs - a.timeMs).toFloat() / span
                val eased = applyEasing(progress, a.easing, a.curve)
                return a.value + (b.value - a.value) * eased
            }
        }
        return baseValue
    }

    fun evaluateLayerAt(layer: EditorLayer, timeMs: Long): EvaluatedLayerState {
        val localTime = (timeMs - layer.startMs).coerceAtLeast(0L)
        return EvaluatedLayerState(
            positionX = evaluateProperty(layer, AnimatableProperty.POSITION_X, localTime, layer.positionX),
            positionY = evaluateProperty(layer, AnimatableProperty.POSITION_Y, localTime, layer.positionY),
            scale = evaluateProperty(layer, AnimatableProperty.SCALE, localTime, layer.scale).coerceIn(0.05f, 5f),
            rotationDeg = evaluateProperty(layer, AnimatableProperty.ROTATION, localTime, layer.rotationDeg),
            opacity = evaluateProperty(layer, AnimatableProperty.OPACITY, localTime, layer.opacity).coerceIn(0f, 1f),
            cornerRadius = evaluateProperty(layer, AnimatableProperty.CORNER_RADIUS, localTime, layer.shape.cornerRadius).coerceIn(0f, 1f),
            gradientAngleDeg = evaluateProperty(layer, AnimatableProperty.GRADIENT_ANGLE, localTime, layer.gradient.angleDeg),
            exposureOffset = evaluateProperty(layer, AnimatableProperty.EXPOSURE, localTime, 0f)
        )
    }

    fun baseValueFor(layer: EditorLayer, property: AnimatableProperty): Float = when (property) {
        AnimatableProperty.POSITION_X -> layer.positionX
        AnimatableProperty.POSITION_Y -> layer.positionY
        AnimatableProperty.SCALE -> layer.scale
        AnimatableProperty.ROTATION -> layer.rotationDeg
        AnimatableProperty.OPACITY -> layer.opacity
        AnimatableProperty.CORNER_RADIUS -> layer.shape.cornerRadius
        AnimatableProperty.GRADIENT_ANGLE -> layer.gradient.angleDeg
        AnimatableProperty.EXPOSURE -> 0f
    }

    fun isLayerActiveAt(layer: EditorLayer, timeMs: Long): Boolean =
        layer.visible && timeMs in layer.startMs..(layer.startMs + layer.durationMs)

    /**
     * Starter projects ship with real keyframes, speed curves, gradients, custom shapes,
     * and wired effect nodes so pressing Play immediately shows silky 60fps keyframe motion.
     */
    fun createStarterProjects(): List<VideoProject> {
        val prismNodeIn = EffectNode("n_in_1", NodeType.MEDIA_INPUT, "Source Feed", 36f, 92f, 1f)
        val prismNodeGrade = EffectNode("n_gr_1", NodeType.COLOR_GRADE, "Tri-X Grade", 210f, 38f, 0.64f)
        val prismNodeGrain = EffectNode("n_gn_1", NodeType.FILM_GRAIN, "35mm Grain", 210f, 152f, 0.38f)
        val prismNodeGlow = EffectNode("n_gl_1", NodeType.GLOW, "Silver Bloom", 392f, 92f, 0.42f)
        val prismNodeOut = EffectNode("n_out_1", NodeType.OUTPUT, "Master Out", 568f, 92f, 1f)

        val kineticProject = VideoProject(
            id = "proj_kinetic_01",
            title = "Kinetic Monolith",
            aspectRatio = AspectRatioPreset.LANDSCAPE_16_9,
            fps = 60,
            durationMs = 5000L,
            updatedAtMs = System.currentTimeMillis() - 120_000L,
            thumbnailResName = "img_clip_kinetic",
            colorGrade = ColorGrade(
                exposure = 0.04f,
                contrast = 1.16f,
                grain = 0.36f,
                vignette = 0.42f,
                saturation = 0.08f
            ),
            layers = listOf(
                EditorLayer(
                    id = "l_bg_still",
                    name = "Steel Plate BG",
                    type = LayerType.IMAGE,
                    startMs = 0L,
                    durationMs = 5000L,
                    zIndex = 0,
                    drawableResName = "img_clip_kinetic",
                    scale = 1.08f,
                    opacity = 0.85f,
                    keyframes = listOf(
                        Keyframe("kf_bg_1", AnimatableProperty.SCALE, 0L, 1.02f, EasingType.BEZIER, BezierCurve(0.25f, 0.1f, 0.25f, 1f)),
                        Keyframe("kf_bg_2", AnimatableProperty.SCALE, 2500L, 1.18f, EasingType.BEZIER, BezierCurve(0.25f, 0.1f, 0.25f, 1f)),
                        Keyframe("kf_bg_3", AnimatableProperty.SCALE, 5000L, 1.05f, EasingType.BEZIER, BezierCurve(0.22f, 1f, 0.36f, 1f))
                    )
                ),
                EditorLayer(
                    id = "l_ring_frame",
                    name = "Aperture Ring",
                    type = LayerType.SHAPE,
                    startMs = 0L,
                    durationMs = 5000L,
                    zIndex = 1,
                    blendMode = LayerBlendMode.SCREEN,
                    shape = ShapeProperties(
                        shapeType = ShapeType.RING,
                        innerRadius = 0.72f,
                        strokeWidth = 3f,
                        dashEnabled = true,
                        filled = true,
                        widthRatio = 0.62f,
                        heightRatio = 0.62f
                    ),
                    gradient = GradientConfig(
                        mode = GradientMode.SWEEP,
                        angleDeg = 0f,
                        stops = listOf(
                            GradientStop(0f, 0xFFECEBE6),
                            GradientStop(0.45f, 0xFF5A5A5E),
                            GradientStop(1f, 0xFFECEBE6)
                        )
                    ),
                    keyframes = listOf(
                        Keyframe("kf_r_rot1", AnimatableProperty.ROTATION, 0L, 0f, EasingType.BEZIER, BezierCurve(0.22f, 1f, 0.36f, 1f)),
                        Keyframe("kf_r_rot2", AnimatableProperty.ROTATION, 2500L, 180f, EasingType.BEZIER, BezierCurve(0.85f, 0f, 0.15f, 1f)),
                        Keyframe("kf_r_rot3", AnimatableProperty.ROTATION, 5000L, 360f, EasingType.BEZIER, BezierCurve(0.22f, 1f, 0.36f, 1f)),
                        Keyframe("kf_r_scl1", AnimatableProperty.SCALE, 0L, 0.76f, EasingType.BEZIER, BezierCurve(0.34f, 1.48f, 0.64f, 1f)),
                        Keyframe("kf_r_scl2", AnimatableProperty.SCALE, 1400L, 1.1f, EasingType.BEZIER, BezierCurve(0.22f, 1f, 0.36f, 1f)),
                        Keyframe("kf_r_scl3", AnimatableProperty.SCALE, 3800L, 0.92f, EasingType.BEZIER, BezierCurve(0.22f, 1f, 0.36f, 1f)),
                        Keyframe("kf_r_scl4", AnimatableProperty.SCALE, 5000L, 0.76f, EasingType.LINEAR)
                    )
                ),
                EditorLayer(
                    id = "l_core_diamond",
                    name = "Keyframe Prism",
                    type = LayerType.SHAPE,
                    startMs = 0L,
                    durationMs = 5000L,
                    zIndex = 2,
                    shape = ShapeProperties(
                        shapeType = ShapeType.DIAMOND,
                        cornerRadius = 0.18f,
                        strokeWidth = 2.5f,
                        filled = true,
                        shadowBlur = 24f,
                        widthRatio = 0.30f,
                        heightRatio = 0.30f
                    ),
                    gradient = GradientConfig(
                        mode = GradientMode.LINEAR,
                        angleDeg = 35f,
                        stops = listOf(
                            GradientStop(0f, 0xFFF2F1EC),
                            GradientStop(0.55f, 0xFF9C9B94),
                            GradientStop(1f, 0xFF1F1F22)
                        )
                    ),
                    keyframes = listOf(
                        Keyframe("kf_d_x1", AnimatableProperty.POSITION_X, 0L, -0.34f, EasingType.BEZIER, BezierCurve(0.34f, 1.48f, 0.64f, 1f)),
                        Keyframe("kf_d_x2", AnimatableProperty.POSITION_X, 1600L, 0f, EasingType.BEZIER, BezierCurve(0.85f, 0f, 0.15f, 1f)),
                        Keyframe("kf_d_x3", AnimatableProperty.POSITION_X, 3400L, 0.34f, EasingType.BEZIER, BezierCurve(0.22f, 1f, 0.36f, 1f)),
                        Keyframe("kf_d_x4", AnimatableProperty.POSITION_X, 5000L, -0.34f, EasingType.BEZIER, BezierCurve(0.22f, 1f, 0.36f, 1f)),
                        Keyframe("kf_d_r1", AnimatableProperty.ROTATION, 0L, -25f, EasingType.BEZIER, BezierCurve(0.22f, 1f, 0.36f, 1f)),
                        Keyframe("kf_d_r2", AnimatableProperty.ROTATION, 2500L, 90f, EasingType.BEZIER, BezierCurve(0.85f, 0f, 0.15f, 1f)),
                        Keyframe("kf_d_r3", AnimatableProperty.ROTATION, 5000L, 335f, EasingType.BEZIER, BezierCurve(0.22f, 1f, 0.36f, 1f)),
                        Keyframe("kf_d_g1", AnimatableProperty.GRADIENT_ANGLE, 0L, 15f, EasingType.LINEAR),
                        Keyframe("kf_d_g2", AnimatableProperty.GRADIENT_ANGLE, 5000L, 375f, EasingType.LINEAR)
                    )
                ),
                EditorLayer(
                    id = "l_title",
                    name = "Title Plate",
                    type = LayerType.TEXT,
                    startMs = 250L,
                    durationMs = 4500L,
                    zIndex = 3,
                    textContent = "GRAINCUT",
                    positionY = 0.34f,
                    scale = 0.9f,
                    keyframes = listOf(
                        Keyframe("kf_t_o1", AnimatableProperty.OPACITY, 0L, 0f, EasingType.BEZIER, BezierCurve(0.16f, 1f, 0.3f, 1f)),
                        Keyframe("kf_t_o2", AnimatableProperty.OPACITY, 700L, 1f, EasingType.LINEAR),
                        Keyframe("kf_t_o3", AnimatableProperty.OPACITY, 3800L, 1f, EasingType.EASE_IN),
                        Keyframe("kf_t_o4", AnimatableProperty.OPACITY, 4500L, 0.25f, EasingType.EASE_OUT),
                        Keyframe("kf_t_y1", AnimatableProperty.POSITION_Y, 0L, 0.44f, EasingType.BEZIER, BezierCurve(0.16f, 1f, 0.3f, 1f)),
                        Keyframe("kf_t_y2", AnimatableProperty.POSITION_Y, 900L, 0.32f, EasingType.BEZIER, BezierCurve(0.22f, 1f, 0.36f, 1f))
                    )
                )
            ),
            nodes = listOf(prismNodeIn, prismNodeGrade, prismNodeGrain, prismNodeGlow, prismNodeOut),
            nodeConnections = listOf(
                NodeConnection("nc_1", prismNodeIn.id, prismNodeGrade.id),
                NodeConnection("nc_2", prismNodeGrade.id, prismNodeGlow.id),
                NodeConnection("nc_3", prismNodeIn.id, prismNodeGrain.id),
                NodeConnection("nc_4", prismNodeGrain.id, prismNodeGlow.id),
                NodeConnection("nc_5", prismNodeGlow.id, prismNodeOut.id)
            )
        )

        val noirNodeIn = EffectNode("n2_in", NodeType.MEDIA_INPUT, "Concrete Plate", 36f, 92f, 1f)
        val noirNodeVig = EffectNode("n2_vig", NodeType.VIGNETTE, "Deep Vignette", 220f, 92f, 0.62f)
        val noirNodeHalf = EffectNode("n2_hf", NodeType.HALFTONE, "Print Screen", 400f, 92f, 0.26f, bypassed = true)
        val noirNodeOut = EffectNode("n2_out", NodeType.OUTPUT, "Master Out", 568f, 92f, 1f)

        val noirProject = VideoProject(
            id = "proj_noir_02",
            title = "Concrete Light Study",
            aspectRatio = AspectRatioPreset.LANDSCAPE_16_9,
            fps = 60,
            durationMs = 4500L,
            updatedAtMs = System.currentTimeMillis() - 900_000L,
            thumbnailResName = "img_clip_noir",
            colorGrade = ColorGrade(
                exposure = -0.05f,
                contrast = 1.24f,
                grain = 0.44f,
                vignette = 0.56f,
                saturation = 0.0f,
                monochrome = true
            ),
            layers = listOf(
                EditorLayer(
                    id = "l_noir_bg",
                    name = "Brutalist Hall",
                    type = LayerType.IMAGE,
                    startMs = 0L,
                    durationMs = 4500L,
                    zIndex = 0,
                    drawableResName = "img_clip_noir",
                    keyframes = listOf(
                        Keyframe("kf_nb_1", AnimatableProperty.POSITION_X, 0L, -0.06f, EasingType.EASE_IN_OUT),
                        Keyframe("kf_nb_2", AnimatableProperty.POSITION_X, 4500L, 0.06f, EasingType.EASE_IN_OUT),
                        Keyframe("kf_nb_3", AnimatableProperty.SCALE, 0L, 1.06f, EasingType.EASE_IN_OUT),
                        Keyframe("kf_nb_4", AnimatableProperty.SCALE, 4500L, 1.15f, EasingType.EASE_IN_OUT)
                    )
                ),
                EditorLayer(
                    id = "l_noir_star",
                    name = "Sunburst Star",
                    type = LayerType.SHAPE,
                    startMs = 0L,
                    durationMs = 4500L,
                    zIndex = 1,
                    blendMode = LayerBlendMode.SCREEN,
                    shape = ShapeProperties(
                        shapeType = ShapeType.STAR,
                        sides = 8,
                        innerRadius = 0.36f,
                        strokeWidth = 2f,
                        filled = true,
                        widthRatio = 0.28f,
                        heightRatio = 0.28f
                    ),
                    gradient = GradientConfig(
                        mode = GradientMode.RADIAL,
                        stops = listOf(
                            GradientStop(0f, 0xFFF2F1EC),
                            GradientStop(0.55f, 0xFF8C8B85),
                            GradientStop(1f, 0x00141416)
                        )
                    ),
                    keyframes = listOf(
                        Keyframe("kf_ns_1", AnimatableProperty.ROTATION, 0L, 0f, EasingType.LINEAR),
                        Keyframe("kf_ns_2", AnimatableProperty.ROTATION, 4500L, 180f, EasingType.LINEAR),
                        Keyframe("kf_ns_3", AnimatableProperty.OPACITY, 0L, 0.3f, EasingType.BEZIER, BezierCurve(0.22f, 1f, 0.36f, 1f)),
                        Keyframe("kf_ns_4", AnimatableProperty.OPACITY, 2250L, 0.92f, EasingType.BEZIER, BezierCurve(0.22f, 1f, 0.36f, 1f)),
                        Keyframe("kf_ns_5", AnimatableProperty.OPACITY, 4500L, 0.3f, EasingType.BEZIER)
                    )
                )
            ),
            nodes = listOf(noirNodeIn, noirNodeVig, noirNodeHalf, noirNodeOut),
            nodeConnections = listOf(
                NodeConnection("nc2_1", noirNodeIn.id, noirNodeVig.id),
                NodeConnection("nc2_2", noirNodeVig.id, noirNodeHalf.id),
                NodeConnection("nc2_3", noirNodeHalf.id, noirNodeOut.id)
            )
        )

        return listOf(kineticProject, noirProject)
    }

    fun formatTimecode(timeMs: Long, fps: Int = 60): String {
        val safeMs = timeMs.coerceAtLeast(0L)
        val totalSeconds = safeMs / 1000L
        val minutes = totalSeconds / 60L
        val seconds = totalSeconds % 60L
        val frame = ((safeMs % 1000L) * fps / 1000L).coerceIn(0L, (fps - 1).toLong())
        return "%02d:%02d:%02d".format(minutes, seconds, frame)
    }
}
