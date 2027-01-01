package com.example.engine

import com.example.model.AnimatableProperty
import com.example.model.AspectRatioPreset
import com.example.model.CaptionAnimPreset
import com.example.model.ColorInterpolation
import com.example.model.EasingType
import com.example.model.EffectParamKey
import com.example.model.EffectPresets
import com.example.model.EffectType
import com.example.model.ExportQualityMode
import com.example.model.ExportResolution
import com.example.model.GradeAnimProperty
import com.example.model.GradientMode
import com.example.model.LayerBlendMode
import com.example.model.NodeType
import com.example.model.ShapeType
import com.example.model.TextAlignOption
import org.json.JSONArray
import org.json.JSONObject

/**
 * Rich, strictly typed MCP tool & resource schemas (zero vague "Parameter X" stubs)
 * plus strict unknown-argument validation so GrainCut never silently ignores parameters.
 */
object McpSchemas {

    private val allowedKeysMap: MutableMap<String, Set<String>> = mutableMapOf()

    fun getAllowedKeys(toolName: String): Set<String>? = allowedKeysMap[toolName]

    /**
     * Returns an error message if [args] contains any unknown key for [toolName], else null.
     */
    fun validateNoUnknownArgs(toolName: String, args: JSONObject): String? {
        val allowed = allowedKeysMap[toolName] ?: return null
        val unknown = args.keys().asSequence().filter { it !in allowed }.toList()
        if (unknown.isEmpty()) return null
        return "Unknown argument(s) for '$toolName': ${unknown.joinToString(", ")}. Allowed: ${allowed.sorted().joinToString(", ")}"
    }

    private fun numProp(desc: String, min: Number? = null, max: Number? = null, default: Number? = null) =
        JSONObject().apply {
            put("type", "number")
            put("description", desc)
            if (min != null) put("minimum", min)
            if (max != null) put("maximum", max)
            if (default != null) put("default", default)
        }

    private fun intProp(desc: String, min: Int? = null, max: Int? = null, default: Int? = null) =
        JSONObject().apply {
            put("type", "integer")
            put("description", desc)
            if (min != null) put("minimum", min)
            if (max != null) put("maximum", max)
            if (default != null) put("default", default)
        }

    private fun boolProp(desc: String, default: Boolean? = null) = JSONObject().apply {
        put("type", "boolean")
        put("description", desc)
        if (default != null) put("default", default)
    }

    private fun strProp(desc: String, default: String? = null, enumValues: List<String>? = null) = JSONObject().apply {
        put("type", "string")
        put("description", desc)
        if (default != null) put("default", default)
        if (!enumValues.isNullOrEmpty()) put("enum", JSONArray(enumValues))
    }

    private fun colorProp(desc: String) = JSONObject().apply {
        put("type", listOf("string", "integer"))
        put("description", "$desc. Accepts '#RRGGBB', '#AARRGGBB', '0xAARRGGBB', or ARGB integer.")
    }

    private fun toolDef(
        name: String,
        desc: String,
        props: Map<String, JSONObject>,
        required: List<String> = emptyList()
    ): JSONObject {
        allowedKeysMap[name] = props.keys
        return JSONObject().apply {
            put("name", name)
            put("description", desc)
            put("inputSchema", JSONObject().apply {
                put("type", "object")
                put("additionalProperties", false)
                put("properties", JSONObject().apply {
                    props.forEach { (k, v) -> put(k, v) }
                })
                if (required.isNotEmpty()) put("required", JSONArray(required))
            })
        }
    }

    fun buildToolCatalog(): JSONArray {
        allowedKeysMap.clear()
        val aspectEnums = AspectRatioPreset.entries.map { it.name }
        val shapeEnums = ShapeType.entries.map { it.name }
        val blendEnums = LayerBlendMode.entries.map { it.name }
        val effectEnums = EffectType.entries.map { it.name }
        val gradEnums = GradientMode.entries.map { it.name }
        val nodeEnums = NodeType.entries.map { it.name }
        val easingEnums = EasingType.entries.map { it.name }
        val propEnums = AnimatableProperty.entries.map { it.name }
        val resEnums = ExportResolution.entries.map { it.name }
        val qModeEnums = ExportQualityMode.entries.map { it.name }
        val interpEnums = ColorInterpolation.entries.map { it.name }
        val capAnimEnums = CaptionAnimPreset.entries.map { it.name }
        val alignEnums = TextAlignOption.entries.map { it.name }
        val fxParamEnums = EffectParamKey.entries.map { it.name }
        val gradePropEnums = GradeAnimProperty.entries.map { it.name }
        val presetEnums = EffectPresets.all.map { it.id }

        return JSONArray().apply {
            // --- Project CRUD & Locking ---
            put(toolDef("list_projects", "List all saved local GrainCut projects with id, title, aspectRatio, fps, durationMs, version, and locked flag.", emptyMap()))
            put(toolDef("create_project", "Create and open an empty project (0 layers, solid black background, neutral grade).", mapOf(
                "title" to strProp("Project display title", "MCP Cut"),
                "aspectRatio" to strProp("Canvas aspect ratio preset", "LANDSCAPE_16_9", aspectEnums),
                "fps" to intProp("Timeline frame rate in fps (24..60)", 24, 60, 60),
                "durationMs" to intProp("Initial project duration in milliseconds (>=100, unlimited max)", 100, null, 6000)
            )))
            put(toolDef("load_project", "Load and activate a saved project by projectId.", mapOf(
                "projectId" to strProp("ID of the saved project to open")
            ), listOf("projectId")))
            put(toolDef("duplicate_project", "Duplicate a saved or active project and return the new projectId.", mapOf(
                "projectId" to strProp("Optional projectId to duplicate (defaults to active project)"),
                "title" to strProp("Optional title for the duplicated project")
            )))
            put(toolDef("delete_project", "Delete a saved project by projectId.", mapOf(
                "projectId" to strProp("ID of the project to delete")
            ), listOf("projectId")))
            put(toolDef("set_project_lock", "Lock or unlock mutations on the active project.", mapOf(
                "locked" to boolProp("True to lock active project against edits, false to unlock")
            ), listOf("locked")))
            put(toolDef("rename_project", "Rename the active project.", mapOf(
                "title" to strProp("New non-empty title")
            ), listOf("title")))
            put(toolDef("set_project_settings", "Update active project aspectRatio, fps, and/or durationMs.", mapOf(
                "aspectRatio" to strProp("Canvas aspect ratio preset", null, aspectEnums),
                "fps" to intProp("Frames per second (24..60)", 24, 60),
                "durationMs" to intProp("Composition duration in ms (>=100, unlimited max)", 100)
            )))
            put(toolDef("get_timeline_state", "Read active project metadata, playheadMs, version, layer/keyframe/effect/node counts.", emptyMap()))

            // --- Layers, Shapes, Text & Styling ---
            put(toolDef("list_layers", "List all layers with IDs, types, transforms, shapes, textStyle, gradient, keyframes, colorKeyframes, and effects.", emptyMap()))
            put(toolDef("select_layer", "Select a layer by ID.", mapOf(
                "layerId" to strProp("Target layer ID")
            ), listOf("layerId")))
            put(toolDef("add_shape_layer", "Add a vector shape layer.", mapOf(
                "shapeType" to strProp("Vector shape geometry", "STAR", shapeEnums),
                "name" to strProp("Optional layer name"),
                "cornerRadius" to numProp("Corner roundness (0..1)", 0, 1, 0.2),
                "sides" to intProp("Sides or star points (3..16)", 3, 16, 5)
            )))
            put(toolDef("add_text_layer", "Add a customizable text layer.", mapOf(
                "text" to strProp("Display text content", "MOTION"),
                "name" to strProp("Optional layer name")
            )))
            put(toolDef("update_text_content", "Replace text content on a text layer.", mapOf(
                "layerId" to strProp("Target layer ID (defaults to selected layer)"),
                "text" to strProp("New display text")
            ), listOf("text")))
            put(toolDef("update_text_style", "Configure text typography, size, color/gradient, tracking, alignment, bold/italic, and outline.", mapOf(
                "layerId" to strProp("Target text layer ID (defaults to selected layer)"),
                "fontFamily" to strProp("Font family", null, listOf("sans", "serif", "mono")),
                "sizeScale" to numProp("Relative text size multiplier (0.3..3.0)", 0.3, 3.0),
                "color" to colorProp("Text fill color"),
                "letterSpacing" to numProp("Tracking in em (-0.1..1.0)", -0.1, 1.0),
                "alignment" to strProp("Horizontal text alignment", null, alignEnums),
                "bold" to boolProp("Enable bold weight"),
                "italic" to boolProp("Enable italic style"),
                "outlineWidth" to numProp("Outline stroke width in dp (0..16)", 0, 16),
                "outlineColor" to colorProp("Outline stroke color"),
                "useGradient" to boolProp("Fill text with the layer's gradient shader instead of flat color")
            )))
            put(toolDef("update_layer_transform", "Update positionX/Y (normalized -1.2..1.2), scale (0.1..3.5), rotationDeg, and opacity (0..1).", mapOf(
                "layerId" to strProp("Target layer ID (defaults to selected layer)"),
                "positionX" to numProp("Horizontal offset from center (-1.2..1.2)", -1.2, 1.2),
                "positionY" to numProp("Vertical offset from center (-1.2..1.2)", -1.2, 1.2),
                "scale" to numProp("Uniform scale multiplier (0.1..3.5)", 0.1, 3.5),
                "rotationDeg" to numProp("Rotation angle in degrees"),
                "opacity" to numProp("Layer opacity (0..1)", 0, 1)
            )))
            put(toolDef("update_layer_timing", "Update layer startMs, durationMs, blendMode, visible, locked, or zIndex.", mapOf(
                "layerId" to strProp("Target layer ID (defaults to selected layer)"),
                "startMs" to intProp("Layer start time in ms (>=0)", 0),
                "durationMs" to intProp("Layer duration in ms (>=100)", 100),
                "blendMode" to strProp("Compositing blend mode", null, blendEnums),
                "visible" to boolProp("Layer visibility"),
                "locked" to boolProp("Layer edit lock"),
                "zIndex" to intProp("Stacking order (higher renders on top)")
            )))
            put(toolDef("update_layer_shape", "Update vector shape geometry, stroke, dash, inner radius, and shadow.", mapOf(
                "layerId" to strProp("Target layer ID (defaults to selected layer)"),
                "widthRatio" to numProp("Width relative to canvas min dimension (0.05..2.0)", 0.05, 2.0),
                "heightRatio" to numProp("Height relative to canvas min dimension (0.05..2.0)", 0.05, 2.0),
                "cornerRadius" to numProp("Corner roundness (0..1)", 0, 1),
                "strokeWidth" to numProp("Stroke width in dp (0..36)", 0, 36),
                "strokeColor" to colorProp("Stroke color"),
                "sides" to intProp("Sides/points count (3..16)", 3, 16),
                "innerRadius" to numProp("Inner radius ratio for STAR/RING (0.15..0.9)", 0.15, 0.9),
                "filled" to boolProp("Draw interior fill"),
                "dashEnabled" to boolProp("Enable dashed stroke"),
                "dashLength" to numProp("Dash segment length in px (2..120)", 2, 120),
                "dashGap" to numProp("Gap between dashes in px (2..120)", 2, 120),
                "shadowBlur" to numProp("Outer glow/shadow blur (0..48)", 0, 48),
                "shadowColor" to colorProp("Outer glow/shadow color")
            )))
            put(toolDef("update_layer_style", "Unified styling tool for layer fill/stroke/shadow/dash colors and blendMode.", mapOf(
                "layerId" to strProp("Target layer ID (defaults to selected layer)"),
                "fillColor" to colorProp("Sets solid fill gradient color"),
                "strokeColor" to colorProp("Sets shape stroke color"),
                "strokeWidth" to numProp("Stroke width (0..36)", 0, 36),
                "dashEnabled" to boolProp("Toggle dashed stroke"),
                "dashLength" to numProp("Dash length (2..120)", 2, 120),
                "dashGap" to numProp("Dash gap (2..120)", 2, 120),
                "innerRadius" to numProp("Inner radius ratio (0.15..0.9)", 0.15, 0.9),
                "shadowColor" to colorProp("Shadow/glow color"),
                "shadowBlur" to numProp("Shadow blur (0..48)", 0, 48),
                "accentColor" to colorProp("Layer accent / default text color"),
                "blendMode" to strProp("Blend mode", null, blendEnums)
            )))
            put(toolDef("split_layer", "Split a layer at current playheadMs.", mapOf(
                "layerId" to strProp("Target layer ID (defaults to selected layer)")
            )))
            put(toolDef("duplicate_layer", "Duplicate a layer.", mapOf(
                "layerId" to strProp("Target layer ID (defaults to selected layer)")
            )))
            put(toolDef("delete_layer", "Delete a layer by ID.", mapOf(
                "layerId" to strProp("Target layer ID (defaults to selected layer)")
            )))

            // --- Native Frame Inspection (NEW!) ---
            put(toolDef("render_frame", "Render ANY single composition frame natively to PNG so an AI agent can visually inspect it. Returns file path, dimensions, and optional MCP image content block.", mapOf(
                "timeMs" to intProp("Timestamp in ms to render (>=0)", 0, null, 0),
                "width" to intProp("Output PNG width in px (64..1920, aspect preserved)", 64, 1920, 640),
                "includeBase64" to boolProp("Include inline PNG image block in MCP response so vision models see the frame directly", true)
            )))
            put(toolDef("render_contact_sheet", "Render a labeled multi-frame contact sheet grid across the timeline to inspect motion, color transitions, bloom, and shake in a single call.", mapOf(
                "timesMs" to JSONObject().apply {
                    put("type", "array")
                    put("description", "Explicit array of timestamps in ms to sample")
                    put("items", JSONObject().put("type", "integer").put("minimum", 0))
                },
                "startMs" to intProp("Range start in ms when timesMs is omitted", 0),
                "endMs" to intProp("Range end in ms when timesMs is omitted", 0),
                "count" to intProp("Number of evenly spaced frames when timesMs is omitted (1..16)", 1, 16, 6),
                "columns" to intProp("Grid columns (1..6)", 1, 6, 3),
                "frameWidth" to intProp("Width of each thumbnail cell in px (160..640)", 160, 640, 320),
                "includeBase64" to boolProp("Include inline PNG image block in MCP response", true)
            )))

            // --- 41 Effects + Presets + Reordering ---
            put(toolDef("list_available_effects", "List all 41 native AE, Sapphire (S_*), CC Cyclone, glow, and color effects with parameter descriptions, ranges, and defaults.", emptyMap()))
            put(toolDef("list_applied_effects", "List all effects currently applied to 'master' or a layerId.", mapOf(
                "target" to strProp("'master' or a layerId (omit for both)")
            )))
            put(toolDef("add_effect", "Apply one of the 41 effects to 'master' or a layerId with optional colors, seed, blendMode, and paramC/paramD.", mapOf(
                "effectType" to strProp("Effect type ID", null, effectEnums),
                "target" to strProp("'master' or target layerId", "master"),
                "intensity" to numProp("Primary strength (0..1)", 0, 1),
                "paramA" to numProp("Parameter A (0..1, see effect catalog)", 0, 1),
                "paramB" to numProp("Parameter B (0..1, see effect catalog)", 0, 1),
                "paramC" to numProp("Parameter C (0..1, softness/falloff/radial mode)", 0, 1),
                "paramD" to numProp("Parameter D (0..1, threshold/trigger rate/RGB balance)", 0, 1),
                "colorA" to colorProp("Primary tint/glow/palette A color (e.g. magenta '#FF2E93' for DEEP_GLOW)"),
                "colorB" to colorProp("Secondary tint/palette B color"),
                "blendMode" to strProp("Compositing mode for glow/optical overlays", "SCREEN", blendEnums),
                "seed" to intProp("Deterministic PRNG seed for SHAKE, S_SHAKE, TWITCH, S_GLITCH, S_FILM_DAMAGE")
            ), listOf("effectType")))
            put(toolDef("update_effect", "Update parameters, colors, blendMode, seed, or enabled state of an applied effect.", mapOf(
                "effectId" to strProp("Applied effect ID"),
                "target" to strProp("'master' or layerId", "master"),
                "intensity" to numProp("Primary strength (0..1)", 0, 1),
                "paramA" to numProp("Parameter A (0..1)", 0, 1),
                "paramB" to numProp("Parameter B (0..1)", 0, 1),
                "paramC" to numProp("Parameter C (0..1)", 0, 1),
                "paramD" to numProp("Parameter D (0..1)", 0, 1),
                "colorA" to colorProp("Primary tint/glow/palette A color"),
                "colorB" to colorProp("Secondary tint/palette B color"),
                "blendMode" to strProp("Blend mode", null, blendEnums),
                "seed" to intProp("Deterministic PRNG seed"),
                "enabled" to boolProp("Enable or bypass effect without deleting")
            ), listOf("effectId")))
            put(toolDef("remove_effect", "Remove an applied effect by ID.", mapOf(
                "effectId" to strProp("Applied effect ID"),
                "target" to strProp("'master' or layerId", "master")
            ), listOf("effectId")))
            put(toolDef("clear_effects", "Clear all effects from 'master' or a layerId.", mapOf(
                "target" to strProp("'master' or layerId", "master")
            )))
            put(toolDef("set_effect_order", "Reorder the effect stack on 'master' or a layerId.", mapOf(
                "target" to strProp("'master' or layerId", "master"),
                "effectIds" to JSONObject().apply {
                    put("type", "array")
                    put("description", "Ordered array of applied effect IDs")
                    put("items", JSONObject().put("type", "string"))
                }
            ), listOf("effectIds")))
            put(toolDef("apply_effect_preset", "Apply an editable effect preset (neon, cyberpunk, ember, teal_orange, film, chrome) as real modifiable effects & grade values.", mapOf(
                "preset" to strProp("Preset ID", null, presetEnums),
                "target" to strProp("'master' or layerId", "master"),
                "applyColorGrade" to boolProp("Also apply preset color grade values", true),
                "replaceExisting" to boolProp("Replace existing effects on target", false)
            ), listOf("preset")))

            // --- Whisper / Auto-Captions ---
            put(toolDef("list_captions", "List all CC caption TEXT layers with timing, text, transform, keyframes, and effects.", emptyMap()))
            put(toolDef("generate_captions_whisper", "Extract 16kHz WAV from a video/audio layer and transcribe via whisper.cpp HTTP server into editable TEXT layers.", mapOf(
                "layerId" to strProp("VIDEO/AUDIO layerId with mediaUri"),
                "serverUrl" to strProp("whisper-server base URL (e.g. http://192.168.1.10:8080)"),
                "language" to strProp("ISO language code or 'auto'"),
                "wordsPerCaption" to intProp("Max words per caption layer (1..10)", 1, 10),
                "animPreset" to strProp("Animation preset", null, capAnimEnums),
                "positionY" to numProp("Vertical placement (-0.9..0.9)", -0.9, 0.9),
                "scale" to numProp("Scale multiplier (0.35..2.4)", 0.35, 2.4),
                "uppercase" to boolProp("Uppercase caption text")
            )))
            put(toolDef("import_captions_srt", "Parse SRT/WebVTT content into editable caption TEXT layers.", mapOf(
                "content" to strProp("Raw SRT or WebVTT text"),
                "layerStartMs" to intProp("Offset in ms added to cue timestamps", 0),
                "wordsPerCaption" to intProp("Max words per caption layer (1..10)", 1, 10),
                "animPreset" to strProp("Animation preset", null, capAnimEnums),
                "positionY" to numProp("Vertical placement (-0.9..0.9)", -0.9, 0.9),
                "scale" to numProp("Scale multiplier (0.35..2.4)", 0.35, 2.4),
                "uppercase" to boolProp("Uppercase caption text")
            ), listOf("content")))
            put(toolDef("create_captions_batch", "Create timed animated caption TEXT layers from segments [{startMs, endMs, text}].", mapOf(
                "segments" to JSONObject().put("type", "array").put("description", "Array of {startMs, endMs, text} objects"),
                "animPreset" to strProp("Animation preset", null, capAnimEnums),
                "positionY" to numProp("Vertical placement (-0.9..0.9)", -0.9, 0.9),
                "scale" to numProp("Scale multiplier (0.35..2.4)", 0.35, 2.4),
                "uppercase" to boolProp("Uppercase caption text")
            ), listOf("segments")))
            put(toolDef("style_all_captions", "Batch-style all CC caption TEXT layers.", mapOf(
                "scale" to numProp("Scale multiplier (0.35..2.4)", 0.35, 2.4),
                "positionY" to numProp("Vertical placement (-0.9..0.9)", -0.9, 0.9),
                "animPreset" to strProp("Animation preset", null, capAnimEnums),
                "uppercase" to boolProp("Uppercase caption text"),
                "accentTone" to colorProp("Caption text color"),
                "effectType" to strProp("Optional effect to append to every caption", null, effectEnums)
            )))
            put(toolDef("clear_captions", "Delete all CC caption layers from the active project.", emptyMap()))

            // --- Keyframes, Speed Curves & True Color Animation ---
            put(toolDef("add_keyframe", "Add or replace a numeric keyframe on a layer property at timeMs.", mapOf(
                "layerId" to strProp("Target layer ID (defaults to selected layer)"),
                "property" to strProp("Animatable layer property", "ROTATION", propEnums),
                "timeMs" to intProp("Local time in ms relative to layer start (>=0)", 0),
                "value" to numProp("Property value"),
                "easing" to strProp("Interpolation curve", "BEZIER", easingEnums)
            ), listOf("value")))
            put(toolDef("remove_keyframe", "Delete a keyframe by layerId and keyframeId.", mapOf(
                "layerId" to strProp("Target layer ID"),
                "keyframeId" to strProp("Keyframe ID")
            ), listOf("keyframeId")))
            put(toolDef("set_speed_curve", "Set Cubic Bezier control points (x1,y1,x2,y2) on a keyframe segment.", mapOf(
                "layerId" to strProp("Target layer ID"),
                "keyframeId" to strProp("Keyframe ID"),
                "x1" to numProp("Bezier P1.x (0..1)", 0, 1),
                "y1" to numProp("Bezier P1.y (-0.6..1.8)", -0.6, 1.8),
                "x2" to numProp("Bezier P2.x (0..1)", 0, 1),
                "y2" to numProp("Bezier P2.y (-0.6..1.8)", -0.6, 1.8)
            ), listOf("keyframeId")))
            put(toolDef("set_color_keyframe", "Animate any color target over time with smooth RGB/HSV interpolation and easing. target='background' animates background gradient stop; or specify layerId + target ('gradient_stop:0', 'gradient_stop:1', 'stroke_color', 'shadow_color', 'text_color', 'shadow_tint', 'highlight_tint').", mapOf(
                "layerId" to strProp("'background' or target layerId", "background"),
                "target" to strProp("Color track target, e.g. 'gradient_stop:0', 'gradient_stop:1', 'stroke_color', 'shadow_color', 'text_color', 'shadow_tint', 'highlight_tint'", "gradient_stop:0"),
                "timeMs" to intProp("Keyframe timestamp in ms (>=0)", 0),
                "color" to colorProp("Target color at timeMs"),
                "easing" to strProp("Easing function", "LINEAR", easingEnums),
                "interpolation" to strProp("Color interpolation space", "RGB", interpEnums)
            ), listOf("timeMs", "color")))
            put(toolDef("remove_color_keyframe", "Remove a color keyframe by id.", mapOf(
                "layerId" to strProp("'background' or target layerId", "background"),
                "keyframeId" to strProp("Color keyframe ID")
            ), listOf("keyframeId")))
            put(toolDef("set_effect_keyframe", "Animate an effect parameter or tint color over time.", mapOf(
                "effectId" to strProp("Applied effect ID"),
                "target" to strProp("'master' or layerId", "master"),
                "param" to strProp("Effect parameter or color slot", null, fxParamEnums),
                "timeMs" to intProp("Keyframe timestamp in ms (>=0)", 0),
                "value" to numProp("Scalar value (0..1) for INTENSITY/PARAM_A..D", 0, 1),
                "color" to colorProp("Color value for COLOR_A or COLOR_B"),
                "easing" to strProp("Easing function", "LINEAR", easingEnums),
                "interpolation" to strProp("Color interpolation space", "RGB", interpEnums)
            ), listOf("effectId", "param", "timeMs")))
            put(toolDef("set_grade_keyframe", "Animate any master color grade control (temperature, tint, saturation, exposure, etc.) over time.", mapOf(
                "property" to strProp("Color grade property", null, gradePropEnums),
                "timeMs" to intProp("Timestamp in ms (>=0)", 0),
                "value" to numProp("Target value in the property's range"),
                "easing" to strProp("Easing function", "LINEAR", easingEnums)
            ), listOf("property", "timeMs", "value")))
            put(toolDef("set_palette_animation", "Animate gradient stop colors smoothly across a palette sequence in one call.", mapOf(
                "target" to strProp("'background' or target layerId", "background"),
                "stopIndex" to intProp("Gradient stop index to animate (0..N)", 0),
                "colors" to JSONObject().apply {
                    put("type", "array")
                    put("description", "Array of '#RRGGBB' colors cycled evenly between startMs and endMs")
                },
                "startMs" to intProp("Start timestamp in ms", 0),
                "endMs" to intProp("End timestamp in ms", 100),
                "interpolation" to strProp("Color interpolation space", "HSV", interpEnums),
                "easing" to strProp("Easing curve", "LINEAR", easingEnums)
            ), listOf("colors")))
            put(toolDef("seek_playhead", "Move timeline playhead to timeMs.", mapOf(
                "timeMs" to intProp("Playhead timestamp in ms (>=0)", 0)
            ), listOf("timeMs")))

            // --- Color Grading & Gradients ---
            put(toolDef("set_color_grade", "Adjust full composite master color grading (affects background, vectors, strokes, text, FX, and media).", mapOf(
                "exposure" to numProp("Exposure EV shift (-1..1)", -1, 1),
                "contrast" to numProp("Contrast multiplier (0.2..2.4)", 0.2, 2.4),
                "highlights" to numProp("Highlights gain (-1..1)", -1, 1),
                "shadows" to numProp("Shadows lift/crush (-1..1)", -1, 1),
                "saturation" to numProp("Saturation multiplier (0=monochrome, 1=neutral, 2.5=vivid)", 0, 2.5),
                "vibrance" to numProp("Vibrance shift (-1..1)", -1, 1),
                "temperature" to numProp("Cool/warm balance (-1 cool blue .. +1 warm amber)", -1, 1),
                "tint" to numProp("Green/magenta shift (-1 green .. +1 magenta)", -1, 1),
                "fade" to numProp("Film black-floor fade lift (0..0.8)", 0, 0.8),
                "grain" to numProp("35mm film grain amount (0..1)", 0, 1),
                "vignette" to numProp("Edge vignette amount (0..1)", 0, 1),
                "monochrome" to boolProp("Force true grayscale desaturation"),
                "lift" to numProp("Shadow lift offset (-0.5..0.5)", -0.5, 0.5),
                "gamma" to numProp("Midtone gamma power (0.25..2.5)", 0.25, 2.5),
                "gain" to numProp("Highlight gain multiplier (0.25..2.5)", 0.25, 2.5),
                "shadowTint" to colorProp("Split-tone shadow tint color"),
                "highlightTint" to colorProp("Split-tone highlight tint color"),
                "splitToneBalance" to numProp("Split-tone mix amount (0=off .. 1=full)", 0, 1),
                "lutPreset" to strProp("Optional LUT preset label")
            )))
            put(toolDef("reset_color_grade", "Reset all master color grade controls and grade keyframes to neutral.", emptyMap()))
            put(toolDef("set_gradient", "Configure gradient mode, geometry, and per-stop colors for 'background' or a layerId. Rejects unknown arguments and invalid stop colors.", mapOf(
                "layerId" to strProp("Target layerId or 'background'/'master'", "background"),
                "target" to strProp("Alias for layerId: 'background' or layerId"),
                "mode" to strProp("Gradient mode", "LINEAR", gradEnums),
                "angleDeg" to numProp("Gradient rotation angle in degrees"),
                "centerX" to numProp("Normalized center X (0..1)", 0, 1),
                "centerY" to numProp("Normalized center Y (0..1)", 0, 1),
                "radiusScale" to numProp("Radial radius multiplier (0.1..4.0)", 0.1, 4.0),
                "sweepStartDeg" to numProp("Sweep start angle in degrees"),
                "sweepEndDeg" to numProp("Sweep end angle in degrees"),
                "stops" to JSONObject().apply {
                    put("type", "array")
                    put("description", "Array of stops: [{position: 0..1, color: '#RRGGBB'|'#AARRGGBB'|int}]")
                }
            )))

            // --- Node Graph (Stacked Duplicate Nodes!) ---
            put(toolDef("add_effect_node", "Add a node to the effect graph workspace. Duplicate node types stack in topological order.", mapOf(
                "nodeType" to strProp("Node type ID", null, nodeEnums),
                "title" to strProp("Optional node title"),
                "paramValue" to numProp("Node parameter value (0..1); semantics depend on nodeType", 0, 1),
                "bypassed" to boolProp("Start node bypassed", false),
                "autoConnect" to boolProp("Automatically splice node between MEDIA_INPUT and OUTPUT chain", true)
            ), listOf("nodeType")))
            put(toolDef("update_node", "Update node paramValue, title, or bypassed state.", mapOf(
                "nodeId" to strProp("Node ID"),
                "title" to strProp("Optional updated title"),
                "paramValue" to numProp("Normalized node parameter (0..1)", 0, 1),
                "bypassed" to boolProp("Bypass node without deleting")
            ), listOf("nodeId")))
            put(toolDef("delete_node", "Remove a non-IO node from the graph.", mapOf(
                "nodeId" to strProp("Node ID")
            ), listOf("nodeId")))
            put(toolDef("connect_nodes", "Toggle a validated wire connection from fromNodeId to toNodeId.", mapOf(
                "fromNodeId" to strProp("Source node ID"),
                "toNodeId" to strProp("Destination node ID")
            ), listOf("fromNodeId", "toNodeId")))

            // --- Async Export Job API ---
            put(toolDef("trigger_export", "Queue an async H.264 High Profile BT.709 CFR +faststart MP4 export from an atomic project snapshot. Returns jobId immediately.", mapOf(
                "resolution" to strProp("Exact resolution preset (FHD_1080 = 1920x1080)", "FHD_1080", resEnums),
                "fps" to intProp("Exact constant frame rate (24..60)", 24, 60, 60),
                "bitrateMbps" to intProp("Target video bitrate in Mbps (2..60)", 2, 60),
                "crf" to intProp("Optional quality target (0=highest..51=lowest)", 0, 51),
                "qualityMode" to strProp("Encoder rate control mode", "VBR", qModeEnums),
                "loopCount" to intProp("Number of timeline loops (1..5)", 1, 5, 1),
                "includeGrainOverlay" to boolProp("Include analog grain overlay", true)
            )))
            put(toolDef("get_export_status", "Fetch status, progress %, frames rendered, exact outputPath, and error for an export jobId.", mapOf(
                "jobId" to strProp("Export job ID returned by trigger_export")
            ), listOf("jobId")))
            put(toolDef("cancel_export", "Cancel an active export job.", mapOf(
                "jobId" to strProp("Export job ID to cancel")
            ), listOf("jobId")))
            put(toolDef("list_exports", "List recent export jobs with state, dimensions, fps, outputPath, and error details.", emptyMap()))
            put(toolDef("get_latest_export", "Get the most recent export job record.", emptyMap()))
        }
    }

    fun buildResourceCatalog(): JSONArray = JSONArray().apply {
        put(resource("graincut://project/state", "Active Project State & Version"))
        put(resource("graincut://timeline/keyframes", "Layer, Color, Effect & Grade Keyframes"))
        put(resource("graincut://nodes/graph", "Effect Node Graph & Param Schemas"))
        put(resource("graincut://export/jobs", "Export Jobs History & Latest Output"))
        put(resource("graincut://presets/effects", "Editable Effect Presets & Example Workflows"))
        put(resource("graincut://effects/catalog", "41 AE, Sapphire, CC & Color Effects Catalog"))
        put(resource("graincut://effects/applied", "Applied Master & Layer Effects"))
        put(resource("graincut://captions/list", "Auto-Generated Caption Layers"))
    }

    private fun resource(uri: String, name: String) = JSONObject().apply {
        put("uri", uri)
        put("name", name)
        put("mimeType", "application/json")
    }

    fun buildExamplesDoc(): JSONObject = JSONObject().apply {
        put("clientConfig", JSONObject().put("mcpServers", JSONObject().put("graincut", JSONObject().put("url", "http://127.0.0.1:8765/mcp"))))
        put("colourAnimatedGlowSequence", JSONArray().apply {
            put(JSONObject().put("step", 1).put("tool", "create_project").put("arguments", JSONObject().put("title", "Glow Demo").put("aspectRatio", "LANDSCAPE_16_9").put("fps", 60).put("durationMs", 6000)))
            put(JSONObject().put("step", 2).put("tool", "set_gradient").put("arguments", JSONObject().put("layerId", "background").put("mode", "LINEAR").put("angleDeg", 45).put("stops", JSONArray().put(JSONObject().put("position", 0).put("color", "#0033FF")).put(JSONObject().put("position", 1).put("color", "#FF00AA")))))
            put(JSONObject().put("step", 3).put("tool", "add_shape_layer").put("arguments", JSONObject().put("shapeType", "STAR").put("name", "Neon Star")))
            put(JSONObject().put("step", 4).put("tool", "set_color_keyframe").put("arguments", JSONObject().put("layerId", "background").put("target", "gradient_stop:0").put("timeMs", 0).put("color", "#0033FF").put("interpolation", "HSV")))
            put(JSONObject().put("step", 5).put("tool", "set_color_keyframe").put("arguments", JSONObject().put("layerId", "background").put("target", "gradient_stop:0").put("timeMs", 2000).put("color", "#FF00AA").put("interpolation", "HSV")))
            put(JSONObject().put("step", 6).put("tool", "add_effect").put("arguments", JSONObject().put("effectType", "DEEP_GLOW").put("target", "<layerId>").put("intensity", 0.85).put("paramA", 0.72).put("colorA", "#FF2E93")))
            put(JSONObject().put("step", 7).put("tool", "render_contact_sheet").put("arguments", JSONObject().put("timesMs", JSONArray(listOf(0, 500, 1000, 1500, 2000))).put("columns", 3).put("frameWidth", 320)))
            put(JSONObject().put("step", 8).put("tool", "trigger_export").put("arguments", JSONObject().put("resolution", "FHD_1080").put("fps", 60)))
            put(JSONObject().put("step", 9).put("tool", "get_export_status").put("arguments", JSONObject().put("jobId", "<jobId>")))
        })
    }
}
