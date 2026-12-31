package com.example.model

import androidx.compose.runtime.Immutable
import java.util.UUID

enum class LayerType(val label: String) {
    SHAPE("Shape"),
    IMAGE("Image"),
    VIDEO("Video"),
    AUDIO("Audio"),
    TEXT("Text")
}

enum class ShapeType(val label: String) {
    ROUNDED_RECT("Rect"),
    CIRCLE("Circle"),
    TRIANGLE("Triangle"),
    STAR("Star"),
    POLYGON("Polygon"),
    RING("Ring"),
    CAPSULE("Capsule"),
    CROSS("Cross"),
    DIAMOND("Diamond"),
    WAVE("Wave")
}

enum class AnimatableProperty(
    val label: String,
    val shortLabel: String,
    val unit: String,
    val minValue: Float,
    val maxValue: Float,
    val defaultValue: Float
) {
    POSITION_X("Position X", "POS X", "u", -1.2f, 1.2f, 0f),
    POSITION_Y("Position Y", "POS Y", "u", -1.2f, 1.2f, 0f),
    SCALE("Scale", "SCL", "x", 0.1f, 3.5f, 1f),
    ROTATION("Rotation", "ROT", "°", -360f, 360f, 0f),
    OPACITY("Opacity", "OPA", "%", 0f, 1f, 1f),
    CORNER_RADIUS("Corner Radius", "RAD", "%", 0f, 1f, 0.22f),
    GRADIENT_ANGLE("Gradient Angle", "ANG", "°", 0f, 360f, 45f),
    EXPOSURE("Exposure", "EXP", "ev", -1f, 1f, 0f)
}

enum class EasingType(val label: String) {
    LINEAR("Linear"),
    EASE_IN("Ease In"),
    EASE_OUT("Ease Out"),
    EASE_IN_OUT("Ease In/Out"),
    BEZIER("Bezier"),
    SPRING("Spring"),
    HOLD("Hold")
}

@Immutable
data class BezierCurve(
    val x1: Float = 0.25f,
    val y1: Float = 0.1f,
    val x2: Float = 0.25f,
    val y2: Float = 1.0f
)

@Immutable
data class Keyframe(
    val id: String = UUID.randomUUID().toString(),
    val property: AnimatableProperty,
    val timeMs: Long,
    val value: Float,
    val easing: EasingType = EasingType.BEZIER,
    val curve: BezierCurve = BezierCurve(0.22f, 1f, 0.36f, 1f)
)

enum class GradientMode(val label: String) {
    SOLID("Solid"),
    LINEAR("Linear"),
    RADIAL("Radial"),
    SWEEP("Sweep")
}

@Immutable
data class GradientStop(
    val position: Float, // 0f..1f
    val colorArgb: Long
)

@Immutable
data class GradientConfig(
    val mode: GradientMode = GradientMode.LINEAR,
    val angleDeg: Float = 38f,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val radiusScale: Float = 0.85f,
    val stops: List<GradientStop> = listOf(
        GradientStop(0f, 0xFFECEBE6),
        GradientStop(0.5f, 0xFF7D7D78),
        GradientStop(1f, 0xFF232326)
    )
)

@Immutable
data class ColorGrade(
    val exposure: Float = 0f,      // -1..1
    val contrast: Float = 1.0f,    // 0.2..2.0
    val highlights: Float = 0f,    // -1..1
    val shadows: Float = 0f,       // -1..1
    val saturation: Float = 1.0f,  // 0..2 (0 = pure mono)
    val temperature: Float = 0f,   // -1 cool .. +1 warm
    val tint: Float = 0f,          // -1 green .. +1 magenta
    val grain: Float = 0f,         // 0..1
    val vignette: Float = 0f,      // 0..1
    val fade: Float = 0f,          // 0..0.5
    val monochrome: Boolean = false
)

@Immutable
data class ShapeProperties(
    val shapeType: ShapeType = ShapeType.DIAMOND,
    val sides: Int = 5,
    val innerRadius: Float = 0.45f,    // 0.15..0.9 for star/ring
    val cornerRadius: Float = 0.22f,   // 0..1
    val strokeWidth: Float = 3f,       // 0..24dp
    val strokeColorArgb: Long = 0xFFECEBE6,
    val dashEnabled: Boolean = false,
    val filled: Boolean = true,
    val shadowBlur: Float = 18f,       // 0..48
    val widthRatio: Float = 0.42f,     // relative to canvas min dim
    val heightRatio: Float = 0.42f
)

enum class LayerBlendMode(val label: String) {
    NORMAL("Normal"),
    SCREEN("Screen"),
    MULTIPLY("Multiply"),
    OVERLAY("Overlay"),
    ADD("Plus"),
    DIFFERENCE("Diff")
}

@Immutable
data class EditorLayer(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: LayerType,
    val startMs: Long = 0L,
    val durationMs: Long = 5000L,
    val visible: Boolean = true,
    val locked: Boolean = false,
    val muted: Boolean = false,
    val zIndex: Int = 0,
    val mediaUri: String? = null,
    val drawableResName: String? = null, // bundled preview stills for starter projects
    val textContent: String = "KINETIC",
    val positionX: Float = 0f,           // normalized offset from canvas center (-1..1)
    val positionY: Float = 0f,
    val scale: Float = 1f,
    val rotationDeg: Float = 0f,
    val opacity: Float = 1f,
    val blendMode: LayerBlendMode = LayerBlendMode.NORMAL,
    val shape: ShapeProperties = ShapeProperties(),
    val gradient: GradientConfig = GradientConfig(),
    val keyframes: List<Keyframe> = emptyList(),
    val effects: List<AppliedEffect> = emptyList(),
    val accentTone: Long = 0xFFECEBE6
)

enum class NodeType(
    val label: String,
    val category: String,
    val hasInput: Boolean = true,
    val hasOutput: Boolean = true,
    val defaultParamLabel: String = "Amount",
    val defaultParam: Float = 0.5f
) {
    MEDIA_INPUT("Source", "IO", hasInput = false, hasOutput = true, "Mix", 1f),
    COLOR_GRADE("Color Grade", "Color", true, true, "Contrast", 0.55f),
    FILM_GRAIN("35mm Grain", "Texture", true, true, "Density", 0.42f),
    HALFTONE("Halftone", "Texture", true, true, "Scale", 0.35f),
    GLOW("Bloom Glow", "Light", true, true, "Spread", 0.48f),
    VIGNETTE("Vignette", "Light", true, true, "Falloff", 0.5f),
    CHROMATIC("Chromatic", "Lens", true, true, "Shift", 0.28f),
    TRANSFORM("Transform", "Geo", true, true, "Scale", 0.5f),
    BLUR("Lens Blur", "Lens", true, true, "Radius", 0.2f),
    OUTPUT("Master Out", "IO", hasInput = true, hasOutput = false, "Master", 1f)
}

@Immutable
data class EffectNode(
    val id: String = UUID.randomUUID().toString(),
    val type: NodeType,
    val title: String,
    val x: Float, // node workspace coords in dp
    val y: Float,
    val paramValue: Float = type.defaultParam, // 0..1
    val bypassed: Boolean = false
)

@Immutable
data class NodeConnection(
    val id: String = UUID.randomUUID().toString(),
    val fromNodeId: String,
    val toNodeId: String
)

enum class AspectRatioPreset(val label: String, val ratio: Float, val baseW: Int, val baseH: Int) {
    PORTRAIT_9_16("9:16", 9f / 16f, 9, 16),
    LANDSCAPE_16_9("16:9", 16f / 9f, 16, 9),
    SQUARE_1_1("1:1", 1f, 1, 1),
    CINEMA_4_5("4:5", 4f / 5f, 4, 5)
}

// 5 real resolution options including 1080p, 720p, 480p + 2 extra (4K 2160p & 2K 1440p)
enum class ExportResolution(val label: String, val badge: String, val shortSidePx: Int, val bitrateMbps: Int) {
    UHD_4K("4K Ultra HD", "2160p", 2160, 28),
    QHD_2K("2K Quad HD", "1440p", 1440, 18),
    FHD_1080("Full HD", "1080p", 1080, 12),
    HD_720("HD", "720p", 720, 6),
    SD_480("Standard", "480p", 480, 3)
}

@Immutable
data class ExportConfig(
    val resolution: ExportResolution = ExportResolution.FHD_1080,
    val fps: Int = 60,
    val bitrateMbps: Int = 12,
    val loopCount: Int = 1,
    val includeGrainOverlay: Boolean = true
)

@Immutable
data class VideoProject(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val aspectRatio: AspectRatioPreset = AspectRatioPreset.LANDSCAPE_16_9,
    val fps: Int = 60,
    val durationMs: Long = 6000L,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val thumbnailResName: String = "img_clip_kinetic",
    val backgroundGradient: GradientConfig = GradientConfig(
        mode = GradientMode.SOLID,
        stops = listOf(
            GradientStop(0f, 0xFF000000),
            GradientStop(1f, 0xFF000000)
        )
    ),
    val colorGrade: ColorGrade = ColorGrade(),
    val layers: List<EditorLayer> = emptyList(),
    val effects: List<AppliedEffect> = emptyList(),
    val nodes: List<EffectNode> = emptyList(),
    val nodeConnections: List<NodeConnection> = emptyList()
)

@Immutable
data class EvaluatedLayerState(
    val positionX: Float,
    val positionY: Float,
    val scale: Float,
    val rotationDeg: Float,
    val opacity: Float,
    val cornerRadius: Float,
    val gradientAngleDeg: Float,
    val exposureOffset: Float
)

@Immutable
data class McpLogEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val method: String,
    val detail: String,
    val ok: Boolean = true,
    val latencyMs: Long = 1L
)

@Immutable
data class McpServerState(
    val running: Boolean = false,
    val host: String = "127.0.0.1",
    val port: Int = 8765,
    val bindAllInterfaces: Boolean = false,
    val authRequired: Boolean = true,
    val bearerToken: String = "gc_local_8f3d2a9c",
    val activeConnections: Int = 0,
    val totalRequests: Int = 0,
    val logs: List<McpLogEntry> = emptyList(),
    val lastError: String? = null
)

@Immutable
data class McpAgentCursorState(
    val visible: Boolean = false,
    val targetNormX: Float = 0.5f,
    val targetNormY: Float = 0.35f,
    val label: String = "",
    val detail: String = "",
    val isClicking: Boolean = false,
    val pulseSeq: Int = 0
)

enum class EditorWorkspaceTab(val label: String) {
    TIMELINE("Time"),
    FX("FX"),
    GRAPH("Speed"),
    NODES("Nodes"),
    GRADE("Color"),
    SHAPES("Add"),
    MCP("MCP")
}

sealed interface ExportState {
    data object Idle : ExportState
    data class Rendering(val progress: Float, val frame: Int, val totalFrames: Int, val status: String) : ExportState
    data class Completed(
        val uriString: String,
        val displayName: String,
        val sizeBytes: Long,
        val width: Int = 0,
        val height: Int = 0,
        val fps: Int = 0
    ) : ExportState
    data class Failed(val message: String) : ExportState
}
