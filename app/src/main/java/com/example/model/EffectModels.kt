package com.example.model

import androidx.compose.runtime.Immutable
import java.util.UUID

enum class EffectCategory(val label: String) {
    ALL("All"),
    CC("CC"),
    SAPPHIRE("S_*"),
    GLOW("Glow"),
    COLOR("Color"),
    MOTION("Shake/Motion"),
    DISTORT("Distort"),
    FILM("Film/Retro")
}

enum class EffectParamKey(val label: String) {
    INTENSITY("intensity"),
    PARAM_A("paramA"),
    PARAM_B("paramB"),
    PARAM_C("paramC"),
    PARAM_D("paramD"),
    COLOR_A("colorA"),
    COLOR_B("colorB")
}

@Immutable
data class EffectKeyframe(
    val id: String = UUID.randomUUID().toString(),
    val param: EffectParamKey,
    val timeMs: Long,
    val value: Float = 0f,
    val colorArgb: Long = 0xFFFFFFFF,
    val easing: EasingType = EasingType.BEZIER,
    val curve: BezierCurve = BezierCurve(0.22f, 1f, 0.36f, 1f),
    val interpolation: ColorInterpolation = ColorInterpolation.RGB
)

/**
 * 41 real-time AE, Sapphire, CC (Cyclone/Cycore) & native color effects rendered identically
 * in live 60fps preview, MCP single-frame preview, and full-resolution hardware MP4 export.
 */
enum class EffectType(
    val label: String,
    val category: EffectCategory,
    val intensityLabel: String,
    val paramALabel: String,
    val paramBLabel: String,
    val defaultIntensity: Float = 0.55f,
    val defaultParamA: Float = 0.5f,
    val defaultParamB: Float = 0.5f,
    val paramCLabel: String = "Softness / Mix",
    val paramDLabel: String = "Threshold / Spread",
    val defaultParamC: Float = 0.5f,
    val defaultParamD: Float = 0.35f,
    val defaultColorAArgb: Long = 0xFFFF2E93,
    val defaultColorBArgb: Long = 0xFF00E5FF,
    val description: String = ""
) {
    // Motion & Shake (5)
    SHAKE("Camera Shake", EffectCategory.MOTION, "Amount", "Speed", "Roll", 0.5f, 0.55f, 0.35f, "Falloff", "Trigger Rate", 0.0f, 1.0f, 0xFFFFFFFF, 0xFFFFFFFF, "Deterministic camera translation/roll shake"),
    TWITCH("AE Twitch", EffectCategory.MOTION, "Intensity", "Frequency", "Flash", 0.6f, 0.65f, 0.3f, "Beat Sync", "RGB Pulse", 0.0f, 0.25f, 0xFFFFFFFF, 0xFF00E5FF, "Deterministic seeded glitch-twitch jumps and optional flash"),
    MOTION_TILE("Motion Tile", EffectCategory.MOTION, "Scale", "Mirror", "Offset", 0.5f, 1.0f, 0.0f, "Offset Y", "Phase", 0.0f, 0.0f, 0xFFFFFFFF, 0xFFFFFFFF, "Seamless tiling with optional mirroring"),
    TURBULENT_DISPLACE("Turb Displace", EffectCategory.MOTION, "Amount", "Bands", "Speed", 0.45f, 0.5f, 0.4f, "Direction", "Scale", 0.5f, 0.5f, 0xFFFFFFFF, 0xFFFFFFFF, "Horizontal sine-wave displacement"),
    ZOOM_BLUR("Zoom Blur", EffectCategory.MOTION, "Strength", "Center X", "Center Y", 0.45f, 0.5f, 0.5f, "Falloff", "Mix", 0.5f, 1.0f, 0xFFFFFFFF, 0xFFFFFFFF, "Radial zoom streak blur from center point"),

    // Glows (4) + Sapphire Glow/Rays (2)
    DEEP_GLOW("Deep Glow", EffectCategory.GLOW, "Intensity", "Radius", "Exposure", 0.68f, 0.72f, 0.45f, "Softness", "Threshold", 0.7f, 0.22f, 0xFFFF2E93, 0xFFFF2E93, "Multi-pass tinted bloom with threshold, softness, exposure, and color tint"),
    SOFT_GLOW("Soft Glow", EffectCategory.GLOW, "Strength", "Spread", "Warmth", 0.58f, 0.62f, 0.25f, "Saturation", "Threshold", 0.8f, 0.2f, 0xFFFFD180, 0xFFFFAB40, "Diffused multi-pass soft tinted glow"),
    EDGE_GLOW("Edge Glow", EffectCategory.GLOW, "Glow", "Threshold", "Width", 0.62f, 0.5f, 0.55f, "Tint Mix", "Softness", 0.75f, 0.5f, 0xFF00E5FF, 0xFFFF2E93, "High-contrast edge bloom with optional tint"),
    BLOOM_HALATION("Bloom + Halation", EffectCategory.GLOW, "Bloom", "Radius", "Halation", 0.65f, 0.68f, 0.58f, "Threshold", "Saturation", 0.25f, 0.85f, 0xFFFF5E3A, 0xFF56CCF2, "Dual warm halation (colorA) + cool bloom (colorB) pass"),
    S_GLOW("S_Glow", EffectCategory.SAPPHIRE, "Brightness", "Glow Width", "Warmth", 0.7f, 0.65f, 0.15f, "Saturation", "Threshold", 0.75f, 0.25f, 0xFFFFE5B4, 0xFF00E5FF, "Sapphire-style multi-pass optical glow with color tint"),
    S_RAYS("S_Rays", EffectCategory.SAPPHIRE, "Brightness", "Length", "Angle", 0.58f, 0.7f, 0.32f, "Spread", "Tint Mix", 0.5f, 0.6f, 0xFFF5F0E2, 0xFFFFC107, "Volumetric diagonal god-ray shafts"),

    // Native Color Effects (5)
    DUOTONE_MAP("Duotone Map", EffectCategory.COLOR, "Mix", "Contrast", "Balance", 0.85f, 0.5f, 0.5f, "Softness", "Invert", 0.5f, 0.0f, 0xFF140B3B, 0xFFFF2E93, "Two-color luminance gradient map (colorA shadows -> colorB highlights)"),
    TRITONE_MAP("Tritone Map", EffectCategory.COLOR, "Mix", "Midpoint", "Contrast", 0.85f, 0.5f, 0.55f, "Saturation", "Balance", 1.0f, 0.5f, 0xFF0A1D37, 0xFFFF9F1C, "Three-tone shadow/midtone/highlight palette map (colorA, midtone blend, colorB)"),
    HUE_CYCLE("Hue Cycle", EffectCategory.COLOR, "Mix", "Hue Shift", "Speed", 0.85f, 0.35f, 0.35f, "Saturation", "Value", 0.65f, 0.5f, 0xFF00E5FF, 0xFFFF00FF, "Animated or static HSV hue rotation across the entire frame"),
    COLORAMA("Colorama", EffectCategory.COLOR, "Mix", "Phase", "Speed", 0.8f, 0.0f, 0.3f, "Cycles", "Saturation", 0.35f, 0.9f, 0xFFFF2E93, 0xFF00E5FF, "Cyclic rainbow/palette ramp mapped from frame luminance"),
    COLOR_VIGNETTE("Color Vignette", EffectCategory.COLOR, "Amount", "Radius", "Softness", 0.72f, 0.6f, 0.65f, "Center X", "Center Y", 0.5f, 0.5f, 0xFF120024, 0xFFFF2E93, "Tinted edge vignette (colorA) with configurable radius and center"),

    // Sapphire Core Suite (10)
    S_SHAKE("S_Shake", EffectCategory.SAPPHIRE, "Amplitude", "Frequency", "Tilt", 0.6f, 0.62f, 0.4f, "Falloff", "Envelope", 0.0f, 0.45f, 0xFFFFFFFF, 0xFFFFFFFF, "Deterministic Sapphire-style camera shake with envelope & tilt"),
    S_FLICKER("S_Flicker", EffectCategory.SAPPHIRE, "Amount", "Speed", "Bias", 0.5f, 0.7f, 0.5f, "Warmth", "Floor", 0.0f, 0.0f, 0xFFF0EFEA, 0xFF08080A, "Deterministic exposure flicker"),
    S_GLITCH("S_Glitch", EffectCategory.SAPPHIRE, "Severity", "Density", "Speed", 0.6f, 0.55f, 0.6f, "RGB Split", "Slice Flash", 0.65f, 0.45f, 0xFFFF2E93, 0xFF00E5FF, "Deterministic block/slice glitch with controllable RGB split"),
    S_WARP_CHROMA("S_WarpChroma", EffectCategory.SAPPHIRE, "Shift", "Angle", "Spread", 0.55f, 0.15f, 0.6f, "Red Gain", "Blue Gain", 0.9f, 0.9f, 0xFFFF3B30, 0xFF00C2FF, "Directional/radial warp chromatic separation with per-channel gain & palette tint"),
    S_FLARE("S_LensFlare", EffectCategory.SAPPHIRE, "Brightness", "Position X", "Scale", 0.65f, 0.5f, 0.6f, "Position Y", "Streak", 0.34f, 0.8f, 0xFFFFFAF0, 0xFFD2E0F5, "Anamorphic lens flare with tinted core & ghost orb"),
    S_HALATION("S_Halation", EffectCategory.SAPPHIRE, "Amount", "Radius", "Warmth", 0.6f, 0.65f, 0.75f, "Threshold", "Softness", 0.3f, 0.6f, 0xFFFF4D29, 0xFFFFB703, "Film highlight halation glow"),
    S_FILM_DAMAGE("S_FilmDamage", EffectCategory.SAPPHIRE, "Scratches", "Dust", "Jitter", 0.5f, 0.45f, 0.35f, "Rate", "Opacity", 0.5f, 0.7f, 0xFFEEECE4, 0xFF0E0E10, "Deterministic analog film scratches & dust specks"),
    S_SCANLINES("S_Scanlines", EffectCategory.SAPPHIRE, "Opacity", "Density", "Roll", 0.45f, 0.55f, 0.3f, "Thickness", "Tint Mix", 0.42f, 0.0f, 0xFF08080A, 0xFFFFFFFF, "CRT rolling horizontal scanlines"),
    S_VIGNETTE("S_Vignette", EffectCategory.SAPPHIRE, "Darkness", "Radius", "Softness", 0.65f, 0.58f, 0.65f, "Center X", "Center Y", 0.5f, 0.5f, 0xFF060608, 0xFF060608, "Cinema lens edge darkening or colored vignette"),
    S_SHARPEN("S_Sharpen", EffectCategory.SAPPHIRE, "Strength", "Contrast", "Clarity", 0.55f, 0.5f, 0.5f, "Midtone", "Mix", 0.5f, 1.0f, 0xFFFFFFFF, 0xFFFFFFFF, "Micro-contrast and edge clarity boost"),

    // 10 Modern CC (Cyclone / Cycore) AE-Level Effects
    CC_LIGHT_SWEEP("CC Light Sweep", EffectCategory.CC, "Intensity", "Width", "Angle", 0.72f, 0.38f, 0.32f, "Speed", "Position", 0.5f, 0.5f, 0xFFFFFFFF, 0xFFDCE6FF, "Sweeping specular light band across content"),
    CC_RADIAL_BLUR("CC Radial Blur", EffectCategory.CC, "Amount", "Center X", "Twist", 0.58f, 0.5f, 0.35f, "Center Y", "Zoom", 0.5f, 0.5f, 0xFFFFFFFF, 0xFFFFFFFF, "Rotational/zoom radial blur"),
    CC_KALEIDA("CC Kaleida", EffectCategory.CC, "Size", "Segments", "Rotation", 0.65f, 0.5f, 0.25f, "Speed", "Mirror", 0.3f, 1.0f, 0xFFFFFFFF, 0xFFFFFFFF, "Mirrored kaleidoscope slice mandala"),
    CC_LENS("CC Lens", EffectCategory.CC, "Bulge", "Radius", "Rim Glow", 0.58f, 0.62f, 0.42f, "Center X", "Center Y", 0.5f, 0.5f, 0xFFF0F4FA, 0xFFF0F4FA, "Spherical magnifying glass refraction lens"),
    CC_TONER("CC Toner", EffectCategory.CC, "Blend", "Midtone", "Contrast", 0.68f, 0.48f, 0.52f, "Tint A", "Tint B", 0.5f, 0.5f, 0xFF1F2A44, 0xFFF4D1AE, "Tri-tone cinema tint"),
    CC_BALL_ACTION("CC Ball Action", EffectCategory.CC, "Density", "Ball Size", "Scatter", 0.62f, 0.68f, 0.12f, "Speed", "Contrast", 0.5f, 0.5f, 0xFFFFFFFF, 0xFFFFFFFF, "Halftone circular dot matrix reconstruction"),
    CC_REPE_TILE("CC RepeTile", EffectCategory.CC, "Expand", "Mirror", "Scroll", 0.58f, 1.0f, 0.25f, "Scroll Y", "Phase", 0.5f, 0.0f, 0xFFFFFFFF, 0xFFFFFFFF, "Animated scrolling tile expansion"),
    CC_PIXEL_POLLY("CC Pixel Polly", EffectCategory.CC, "Force", "Tile Size", "Gravity", 0.55f, 0.45f, 0.35f, "Spin", "Fade", 0.6f, 0.35f, 0xFFFFFFFF, 0xFFFFFFFF, "Shattering polygonal grid burst"),
    CC_FORCE_MOTION_BLUR("CC Motion Blur", EffectCategory.CC, "Shutter", "Angle", "Samples", 0.64f, 0.25f, 0.65f, "Bidirectional", "Mix", 0.0f, 1.0f, 0xFFFFFFFF, 0xFFFFFFFF, "Directional shutter-angle motion blur"),
    CC_GLASS("CC Glass", EffectCategory.CC, "Height", "Softness", "Light", 0.6f, 0.45f, 0.35f, "Specular", "Shadow", 0.6f, 0.4f, 0xFFFFFFFF, 0xFF0C0C10, "Beveled glass specular sheen"),

    // Film / Retro / Distort / Stylize (5)
    VHS_RETRO("VHS Tape", EffectCategory.FILM, "Tracking", "Static", "Bleed", 0.55f, 0.45f, 0.5f, "Chroma Shift", "Scanline", 0.5f, 0.35f, 0xFFFF3B30, 0xFF00E5FF, "Analog tape noise, tracking bar, and bleed"),
    CHROMATIC_ABERRATION("RGB Split", EffectCategory.DISTORT, "Separation", "Angle", "Opacity", 0.6f, 0.0f, 0.8f, "Radial Mode", "Red/Blue Balance", 0.0f, 0.5f, 0xFFFF2442, 0xFF00C2FF, "Real RGB channel separation working on vectors & media (directional or radial)"),
    PIXELATE("Mosaic", EffectCategory.DISTORT, "Block Size", "Mix", "Grid", 0.45f, 1.0f, 0.0f, "Softness", "Tint", 0.0f, 0.0f, 0xFFFFFFFF, 0xFFFFFFFF, "Crisp blocky pixelation mosaic"),
    POSTERIZE("Posterize", EffectCategory.DISTORT, "Levels", "Contrast", "Mix", 0.5f, 0.4f, 1.0f, "Smooth", "Tint", 0.0f, 0.0f, 0xFFFFFFFF, 0xFFFFFFFF, "Real per-channel color quantization into N discrete levels"),
    LIGHT_LEAK("Light Leak", EffectCategory.FILM, "Intensity", "Position", "Speed", 0.58f, 0.35f, 0.45f, "Size", "Position Y", 0.68f, 0.45f, 0xFFFFC68A, 0xFFE87648, "Animated dual-color (colorA + colorB) optical light leak")
}

@Immutable
data class AppliedEffect(
    val id: String = UUID.randomUUID().toString(),
    val type: EffectType,
    val enabled: Boolean = true,
    val intensity: Float = type.defaultIntensity, // 0f..1f
    val paramA: Float = type.defaultParamA,       // 0f..1f
    val paramB: Float = type.defaultParamB,       // 0f..1f
    val paramC: Float = type.defaultParamC,       // 0f..1f
    val paramD: Float = type.defaultParamD,       // 0f..1f
    val colorAArgb: Long = type.defaultColorAArgb,
    val colorBArgb: Long = type.defaultColorBArgb,
    val blendMode: LayerBlendMode = LayerBlendMode.SCREEN,
    val seed: Int = 1337,
    val keyframes: List<EffectKeyframe> = emptyList()
)

data class EffectPresetDefinition(
    val id: String,
    val label: String,
    val description: String,
    val effects: List<AppliedEffect>,
    val colorGrade: ColorGrade? = null
)

object EffectPresets {
    val all: List<EffectPresetDefinition> = listOf(
        EffectPresetDefinition(
            id = "neon",
            label = "Neon",
            description = "Magenta/cyan multi-pass bloom with subtle RGB split",
            effects = listOf(
                AppliedEffect(type = EffectType.DEEP_GLOW, intensity = 0.72f, paramA = 0.65f, paramB = 0.52f, paramC = 0.78f, paramD = 0.22f, colorAArgb = 0xFFFF2E93, colorBArgb = 0xFFFF2E93, blendMode = LayerBlendMode.SCREEN),
                AppliedEffect(type = EffectType.CHROMATIC_ABERRATION, intensity = 0.36f, paramA = 0.08f, paramB = 0.85f, paramC = 0.0f, paramD = 0.5f, colorAArgb = 0xFFFF2442, colorBArgb = 0xFF00E5FF)
            ),
            colorGrade = ColorGrade(contrast = 1.18f, saturation = 1.28f, vibrance = 0.25f, shadowTintArgb = 0xFF140826, highlightTintArgb = 0xFFFFE0F5, splitToneBalance = 0.22f)
        ),
        EffectPresetDefinition(
            id = "cyberpunk",
            label = "Cyberpunk",
            description = "Warp chroma, cyan/magenta glitch, and cool shadows",
            effects = listOf(
                AppliedEffect(type = EffectType.S_WARP_CHROMA, intensity = 0.55f, paramA = 0.12f, paramB = 0.75f, paramC = 0.9f, paramD = 0.95f, colorAArgb = 0xFFFF2E93, colorBArgb = 0xFF00E5FF),
                AppliedEffect(type = EffectType.DEEP_GLOW, intensity = 0.65f, paramA = 0.6f, paramB = 0.48f, paramC = 0.72f, paramD = 0.25f, colorAArgb = 0xFF00E5FF, colorBArgb = 0xFFFF2E93),
                AppliedEffect(type = EffectType.S_GLITCH, intensity = 0.32f, paramA = 0.42f, paramB = 0.55f, paramC = 0.8f, paramD = 0.3f)
            ),
            colorGrade = ColorGrade(contrast = 1.22f, saturation = 1.32f, temperature = -0.18f, tint = 0.14f, shadowTintArgb = 0xFF071A33, highlightTintArgb = 0xFFFF66CC, splitToneBalance = 0.32f)
        ),
        EffectPresetDefinition(
            id = "ember",
            label = "Ember",
            description = "Warm halation, amber light leak, and deep cinema contrast",
            effects = listOf(
                AppliedEffect(type = EffectType.BLOOM_HALATION, intensity = 0.7f, paramA = 0.72f, paramB = 0.65f, paramC = 0.22f, paramD = 0.9f, colorAArgb = 0xFFFF4D00, colorBArgb = 0xFFFFB703),
                AppliedEffect(type = EffectType.LIGHT_LEAK, intensity = 0.48f, paramA = 0.25f, paramB = 0.35f, paramC = 0.72f, paramD = 0.4f, colorAArgb = 0xFFFFB347, colorBArgb = 0xFFD9381E)
            ),
            colorGrade = ColorGrade(contrast = 1.16f, temperature = 0.28f, shadows = -0.08f, highlights = 0.08f, shadowTintArgb = 0xFF241008, highlightTintArgb = 0xFFFFD8A8, splitToneBalance = 0.28f, grain = 0.18f)
        ),
        EffectPresetDefinition(
            id = "teal_orange",
            label = "Teal-Orange",
            description = "Blockbuster split-tone shadows in teal and warm skin/amber highlights",
            effects = listOf(
                AppliedEffect(type = EffectType.SOFT_GLOW, intensity = 0.38f, paramA = 0.55f, paramB = 0.42f, paramC = 0.7f, paramD = 0.3f, colorAArgb = 0xFFFFAA55, colorBArgb = 0xFF00B4D8)
            ),
            colorGrade = ColorGrade(contrast = 1.14f, saturation = 1.12f, vibrance = 0.22f, shadowTintArgb = 0xFF063B4D, highlightTintArgb = 0xFFFFA552, splitToneBalance = 0.42f, vignette = 0.25f)
        ),
        EffectPresetDefinition(
            id = "film",
            label = "Film",
            description = "35mm halation, lifted fade blacks, and fine organic grain",
            effects = listOf(
                AppliedEffect(type = EffectType.S_HALATION, intensity = 0.48f, paramA = 0.58f, paramB = 0.78f, colorAArgb = 0xFFFF5E3A, colorBArgb = 0xFFFFBA66)
            ),
            colorGrade = ColorGrade(contrast = 1.10f, fade = 0.12f, grain = 0.36f, vignette = 0.32f, temperature = 0.08f, saturation = 0.92f)
        ),
        EffectPresetDefinition(
            id = "chrome",
            label = "Chrome",
            description = "Crisp silver monochrome with specular light sweep and micro-clarity",
            effects = listOf(
                AppliedEffect(type = EffectType.CC_LIGHT_SWEEP, intensity = 0.6f, paramA = 0.32f, paramB = 0.3f, colorAArgb = 0xFFFFFFFF, colorBArgb = 0xFFDCE6FF),
                AppliedEffect(type = EffectType.S_SHARPEN, intensity = 0.52f, paramA = 0.55f, paramB = 0.5f)
            ),
            colorGrade = ColorGrade(monochrome = true, saturation = 0f, contrast = 1.28f, highlights = 0.12f, shadows = -0.10f, vignette = 0.22f)
        )
    )

    fun find(idOrName: String): EffectPresetDefinition? {
        val norm = idOrName.trim().lowercase().replace('-', '_').replace(' ', '_')
        return all.firstOrNull { it.id == norm || it.label.lowercase().replace('-', '_').replace(' ', '_') == norm }
    }
}
