package com.example.data

import com.example.model.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lossless JSON codec for persisting full VideoProject graphs inside Room
 * and exposing structured project/timeline state over the local MCP server.
 */
object ProjectJsonCodec {

    fun encode(project: VideoProject): String = toJson(project).toString()

    fun toJson(p: VideoProject): JSONObject = JSONObject().apply {
        put("id", p.id)
        put("title", p.title)
        put("aspectRatio", p.aspectRatio.name)
        put("fps", p.fps)
        put("durationMs", p.durationMs)
        put("updatedAtMs", p.updatedAtMs)
        put("thumbnailResName", p.thumbnailResName)
        put("backgroundGradient", encodeGradient(p.backgroundGradient))
        put("colorGrade", encodeColorGrade(p.colorGrade))
        put("layers", JSONArray().apply { p.layers.forEach { put(encodeLayer(it)) } })
        put("effects", JSONArray().apply { p.effects.forEach { put(encodeEffect(it)) } })
        put("nodes", JSONArray().apply { p.nodes.forEach { put(encodeNode(it)) } })
        put("nodeConnections", JSONArray().apply { p.nodeConnections.forEach { put(encodeConnection(it)) } })
    }

    fun decode(jsonStr: String): VideoProject? = runCatching {
        val o = JSONObject(jsonStr)
        VideoProject(
            id = o.getString("id"),
            title = o.getString("title"),
            aspectRatio = enumOr(o.optString("aspectRatio"), AspectRatioPreset.LANDSCAPE_16_9),
            fps = o.optInt("fps", 60),
            durationMs = o.optLong("durationMs", 5000L),
            updatedAtMs = o.optLong("updatedAtMs", System.currentTimeMillis()),
            thumbnailResName = o.optString("thumbnailResName", "img_clip_kinetic"),
            backgroundGradient = o.optJSONObject("backgroundGradient")?.let(::decodeGradient)
                ?: GradientConfig(mode = GradientMode.SOLID, stops = listOf(GradientStop(0f, 0xFF000000), GradientStop(1f, 0xFF000000))),
            colorGrade = o.optJSONObject("colorGrade")?.let(::decodeColorGrade) ?: ColorGrade(),
            layers = o.optJSONArray("layers")?.let { arr ->
                (0 until arr.length()).map { decodeLayer(arr.getJSONObject(it)) }
            } ?: emptyList(),
            effects = o.optJSONArray("effects")?.let { arr ->
                (0 until arr.length()).mapNotNull { decodeEffect(arr.getJSONObject(it)) }
            } ?: emptyList(),
            nodes = o.optJSONArray("nodes")?.let { arr ->
                (0 until arr.length()).map { decodeNode(arr.getJSONObject(it)) }
            } ?: emptyList(),
            nodeConnections = o.optJSONArray("nodeConnections")?.let { arr ->
                (0 until arr.length()).map { decodeConnection(arr.getJSONObject(it)) }
            } ?: emptyList()
        )
    }.getOrNull()

    private fun encodeLayer(l: EditorLayer): JSONObject = JSONObject().apply {
        put("id", l.id)
        put("name", l.name)
        put("type", l.type.name)
        put("startMs", l.startMs)
        put("durationMs", l.durationMs)
        put("visible", l.visible)
        put("locked", l.locked)
        put("muted", l.muted)
        put("zIndex", l.zIndex)
        put("mediaUri", l.mediaUri ?: JSONObject.NULL)
        put("drawableResName", l.drawableResName ?: JSONObject.NULL)
        put("textContent", l.textContent)
        put("positionX", l.positionX.toDouble())
        put("positionY", l.positionY.toDouble())
        put("scale", l.scale.toDouble())
        put("rotationDeg", l.rotationDeg.toDouble())
        put("opacity", l.opacity.toDouble())
        put("blendMode", l.blendMode.name)
        put("accentTone", l.accentTone)
        put("shape", encodeShape(l.shape))
        put("gradient", encodeGradient(l.gradient))
        put("keyframes", JSONArray().apply { l.keyframes.forEach { put(encodeKeyframe(it)) } })
        put("effects", JSONArray().apply { l.effects.forEach { put(encodeEffect(it)) } })
    }

    private fun decodeLayer(o: JSONObject): EditorLayer = EditorLayer(
        id = o.getString("id"),
        name = o.getString("name"),
        type = enumOr(o.optString("type"), LayerType.SHAPE),
        startMs = o.optLong("startMs", 0L),
        durationMs = o.optLong("durationMs", 4000L),
        visible = o.optBoolean("visible", true),
        locked = o.optBoolean("locked", false),
        muted = o.optBoolean("muted", false),
        zIndex = o.optInt("zIndex", 0),
        mediaUri = if (o.isNull("mediaUri")) null else o.optString("mediaUri"),
        drawableResName = if (o.isNull("drawableResName")) null else o.optString("drawableResName"),
        textContent = o.optString("textContent", "KINETIC"),
        positionX = o.optDouble("positionX", 0.0).toFloat(),
        positionY = o.optDouble("positionY", 0.0).toFloat(),
        scale = o.optDouble("scale", 1.0).toFloat(),
        rotationDeg = o.optDouble("rotationDeg", 0.0).toFloat(),
        opacity = o.optDouble("opacity", 1.0).toFloat(),
        blendMode = enumOr(o.optString("blendMode"), LayerBlendMode.NORMAL),
        accentTone = o.optLong("accentTone", 0xFFECEBE6),
        shape = o.optJSONObject("shape")?.let(::decodeShape) ?: ShapeProperties(),
        gradient = o.optJSONObject("gradient")?.let(::decodeGradient) ?: GradientConfig(),
        keyframes = o.optJSONArray("keyframes")?.let { arr ->
            (0 until arr.length()).map { decodeKeyframe(arr.getJSONObject(it)) }
        } ?: emptyList(),
        effects = o.optJSONArray("effects")?.let { arr ->
            (0 until arr.length()).mapNotNull { decodeEffect(arr.getJSONObject(it)) }
        } ?: emptyList()
    )

    private fun encodeShape(s: ShapeProperties): JSONObject = JSONObject().apply {
        put("shapeType", s.shapeType.name)
        put("sides", s.sides)
        put("innerRadius", s.innerRadius.toDouble())
        put("cornerRadius", s.cornerRadius.toDouble())
        put("strokeWidth", s.strokeWidth.toDouble())
        put("strokeColorArgb", s.strokeColorArgb)
        put("dashEnabled", s.dashEnabled)
        put("filled", s.filled)
        put("shadowBlur", s.shadowBlur.toDouble())
        put("widthRatio", s.widthRatio.toDouble())
        put("heightRatio", s.heightRatio.toDouble())
    }

    private fun decodeShape(o: JSONObject): ShapeProperties = ShapeProperties(
        shapeType = enumOr(o.optString("shapeType"), ShapeType.DIAMOND),
        sides = o.optInt("sides", 5),
        innerRadius = o.optDouble("innerRadius", 0.45).toFloat(),
        cornerRadius = o.optDouble("cornerRadius", 0.22).toFloat(),
        strokeWidth = o.optDouble("strokeWidth", 3.0).toFloat(),
        strokeColorArgb = o.optLong("strokeColorArgb", 0xFFECEBE6),
        dashEnabled = o.optBoolean("dashEnabled", false),
        filled = o.optBoolean("filled", true),
        shadowBlur = o.optDouble("shadowBlur", 18.0).toFloat(),
        widthRatio = o.optDouble("widthRatio", 0.42).toFloat(),
        heightRatio = o.optDouble("heightRatio", 0.42).toFloat()
    )

    private fun encodeGradient(g: GradientConfig): JSONObject = JSONObject().apply {
        put("mode", g.mode.name)
        put("angleDeg", g.angleDeg.toDouble())
        put("centerX", g.centerX.toDouble())
        put("centerY", g.centerY.toDouble())
        put("radiusScale", g.radiusScale.toDouble())
        put("stops", JSONArray().apply {
            g.stops.forEach { stop ->
                put(JSONObject().apply {
                    put("position", stop.position.toDouble())
                    put("colorArgb", stop.colorArgb)
                })
            }
        })
    }

    private fun decodeGradient(o: JSONObject): GradientConfig = GradientConfig(
        mode = enumOr(o.optString("mode"), GradientMode.LINEAR),
        angleDeg = o.optDouble("angleDeg", 38.0).toFloat(),
        centerX = o.optDouble("centerX", 0.5).toFloat(),
        centerY = o.optDouble("centerY", 0.5).toFloat(),
        radiusScale = o.optDouble("radiusScale", 0.85).toFloat(),
        stops = o.optJSONArray("stops")?.let { arr ->
            (0 until arr.length()).map { i ->
                val s = arr.getJSONObject(i)
                GradientStop(
                    position = s.optDouble("position", 0.0).toFloat(),
                    colorArgb = s.optLong("colorArgb", 0xFFECEBE6)
                )
            }
        }?.takeIf { it.isNotEmpty() } ?: listOf(GradientStop(0f, 0xFFECEBE6), GradientStop(1f, 0xFF232326))
    )

    private fun encodeColorGrade(c: ColorGrade): JSONObject = JSONObject().apply {
        put("exposure", c.exposure.toDouble())
        put("contrast", c.contrast.toDouble())
        put("highlights", c.highlights.toDouble())
        put("shadows", c.shadows.toDouble())
        put("saturation", c.saturation.toDouble())
        put("temperature", c.temperature.toDouble())
        put("tint", c.tint.toDouble())
        put("grain", c.grain.toDouble())
        put("vignette", c.vignette.toDouble())
        put("fade", c.fade.toDouble())
        put("monochrome", c.monochrome)
    }

    private fun decodeColorGrade(o: JSONObject): ColorGrade = ColorGrade(
        exposure = o.optDouble("exposure", 0.0).toFloat(),
        contrast = o.optDouble("contrast", 1.08).toFloat(),
        highlights = o.optDouble("highlights", 0.05).toFloat(),
        shadows = o.optDouble("shadows", -0.04).toFloat(),
        saturation = o.optDouble("saturation", 0.18).toFloat(),
        temperature = o.optDouble("temperature", 0.0).toFloat(),
        tint = o.optDouble("tint", 0.0).toFloat(),
        grain = o.optDouble("grain", 0.34).toFloat(),
        vignette = o.optDouble("vignette", 0.38).toFloat(),
        fade = o.optDouble("fade", 0.05).toFloat(),
        monochrome = o.optBoolean("monochrome", false)
    )

    private fun encodeKeyframe(k: Keyframe): JSONObject = JSONObject().apply {
        put("id", k.id)
        put("property", k.property.name)
        put("timeMs", k.timeMs)
        put("value", k.value.toDouble())
        put("easing", k.easing.name)
        put("x1", k.curve.x1.toDouble())
        put("y1", k.curve.y1.toDouble())
        put("x2", k.curve.x2.toDouble())
        put("y2", k.curve.y2.toDouble())
    }

    private fun decodeKeyframe(o: JSONObject): Keyframe = Keyframe(
        id = o.getString("id"),
        property = enumOr(o.optString("property"), AnimatableProperty.POSITION_X),
        timeMs = o.optLong("timeMs", 0L),
        value = o.optDouble("value", 0.0).toFloat(),
        easing = enumOr(o.optString("easing"), EasingType.BEZIER),
        curve = BezierCurve(
            x1 = o.optDouble("x1", 0.25).toFloat(),
            y1 = o.optDouble("y1", 0.1).toFloat(),
            x2 = o.optDouble("x2", 0.25).toFloat(),
            y2 = o.optDouble("y2", 1.0).toFloat()
        )
    )

    private fun encodeNode(n: EffectNode): JSONObject = JSONObject().apply {
        put("id", n.id)
        put("type", n.type.name)
        put("title", n.title)
        put("x", n.x.toDouble())
        put("y", n.y.toDouble())
        put("paramValue", n.paramValue.toDouble())
        put("bypassed", n.bypassed)
    }

    private fun decodeNode(o: JSONObject): EffectNode = EffectNode(
        id = o.getString("id"),
        type = enumOr(o.optString("type"), NodeType.FILM_GRAIN),
        title = o.optString("title", "Node"),
        x = o.optDouble("x", 100.0).toFloat(),
        y = o.optDouble("y", 100.0).toFloat(),
        paramValue = o.optDouble("paramValue", 0.5).toFloat(),
        bypassed = o.optBoolean("bypassed", false)
    )

    private fun encodeConnection(c: NodeConnection): JSONObject = JSONObject().apply {
        put("id", c.id)
        put("fromNodeId", c.fromNodeId)
        put("toNodeId", c.toNodeId)
    }

    private fun decodeConnection(o: JSONObject): NodeConnection = NodeConnection(
        id = o.getString("id"),
        fromNodeId = o.getString("fromNodeId"),
        toNodeId = o.getString("toNodeId")
    )

    private fun encodeEffect(e: AppliedEffect): JSONObject = JSONObject().apply {
        put("id", e.id)
        put("type", e.type.name)
        put("enabled", e.enabled)
        put("intensity", e.intensity.toDouble())
        put("paramA", e.paramA.toDouble())
        put("paramB", e.paramB.toDouble())
    }

    private fun decodeEffect(o: JSONObject): AppliedEffect? {
        val type = runCatching { EffectType.valueOf(o.optString("type")) }.getOrNull() ?: return null
        return AppliedEffect(
            id = o.optString("id").ifBlank { java.util.UUID.randomUUID().toString() },
            type = type,
            enabled = o.optBoolean("enabled", true),
            intensity = o.optDouble("intensity", type.defaultIntensity.toDouble()).toFloat(),
            paramA = o.optDouble("paramA", type.defaultParamA.toDouble()).toFloat(),
            paramB = o.optDouble("paramB", type.defaultParamB.toDouble()).toFloat()
        )
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String, fallback: T): T =
        runCatching { enumValueOf<T>(name) }.getOrDefault(fallback)
}
