package com.example.model

import androidx.compose.runtime.Immutable
import java.util.UUID

enum class EffectCategory(val label: String) {
    ALL("All"),
    SAPPHIRE("S_*"),
    GLOW("Glow"),
    MOTION("Shake/Motion"),
    DISTORT("Distort"),
    FILM("Film/Retro")
}

/**
 * 25 real-time AE & Sapphire-inspired effects rendered identically
 * in both live 60fps preview and hardware MP4 export.
 */
enum class EffectType(
    val label: String,
    val category: EffectCategory,
    val intensityLabel: String,
    val paramALabel: String,
    val paramBLabel: String,
    val defaultIntensity: Float = 0.55f,
    val defaultParamA: Float = 0.5f,
    val defaultParamB: Float = 0.5f
) {
    // Motion & Shake (5)
    SHAKE("Camera Shake", EffectCategory.MOTION, "Amount", "Speed", "Roll", 0.5f, 0.55f, 0.35f),
    TWITCH("AE Twitch", EffectCategory.MOTION, "Intensity", "Frequency", "Flash", 0.6f, 0.65f, 0.3f),
    MOTION_TILE("Motion Tile", EffectCategory.MOTION, "Scale", "Mirror", "Offset", 0.5f, 1.0f, 0.0f),
    TURBULENT_DISPLACE("Turb Displace", EffectCategory.MOTION, "Amount", "Bands", "Speed", 0.45f, 0.5f, 0.4f),
    ZOOM_BLUR("Zoom Blur", EffectCategory.MOTION, "Strength", "Center X", "Center Y", 0.45f, 0.5f, 0.5f),

    // Glows (3) + Sapphire Glow/Rays (2)
    DEEP_GLOW("Deep Glow", EffectCategory.GLOW, "Intensity", "Radius", "Exposure", 0.68f, 0.72f, 0.45f),
    SOFT_GLOW("Soft Glow", EffectCategory.GLOW, "Strength", "Spread", "Warmth", 0.58f, 0.62f, 0.25f),
    EDGE_GLOW("Edge Glow", EffectCategory.GLOW, "Glow", "Threshold", "Width", 0.62f, 0.5f, 0.55f),
    S_GLOW("S_Glow", EffectCategory.SAPPHIRE, "Brightness", "Glow Width", "Warmth", 0.7f, 0.65f, 0.15f),
    S_RAYS("S_Rays", EffectCategory.SAPPHIRE, "Brightness", "Length", "Angle", 0.58f, 0.7f, 0.32f),

    // Sapphire Core Suite (10)
    S_SHAKE("S_Shake", EffectCategory.SAPPHIRE, "Amplitude", "Frequency", "Tilt", 0.6f, 0.62f, 0.4f),
    S_FLICKER("S_Flicker", EffectCategory.SAPPHIRE, "Amount", "Speed", "Bias", 0.5f, 0.7f, 0.5f),
    S_GLITCH("S_Glitch", EffectCategory.SAPPHIRE, "Severity", "Density", "Speed", 0.6f, 0.55f, 0.6f),
    S_WARP_CHROMA("S_WarpChroma", EffectCategory.SAPPHIRE, "Shift", "Angle", "Spread", 0.55f, 0.15f, 0.6f),
    S_FLARE("S_LensFlare", EffectCategory.SAPPHIRE, "Brightness", "Position X", "Scale", 0.65f, 0.5f, 0.6f),
    S_HALATION("S_Halation", EffectCategory.SAPPHIRE, "Amount", "Radius", "Warmth", 0.6f, 0.65f, 0.75f),
    S_FILM_DAMAGE("S_FilmDamage", EffectCategory.SAPPHIRE, "Scratches", "Dust", "Jitter", 0.5f, 0.45f, 0.35f),
    S_SCANLINES("S_Scanlines", EffectCategory.SAPPHIRE, "Opacity", "Density", "Roll", 0.45f, 0.55f, 0.3f),
    S_VIGNETTE("S_Vignette", EffectCategory.SAPPHIRE, "Darkness", "Radius", "Softness", 0.65f, 0.58f, 0.65f),
    S_SHARPEN("S_Sharpen", EffectCategory.SAPPHIRE, "Strength", "Contrast", "Clarity", 0.55f, 0.5f, 0.5f),

    // Film / Retro / Distort / Stylize (5)
    VHS_RETRO("VHS Tape", EffectCategory.FILM, "Tracking", "Static", "Bleed", 0.55f, 0.45f, 0.5f),
    CHROMATIC_ABERRATION("RGB Split", EffectCategory.DISTORT, "Separation", "Angle", "Opacity", 0.6f, 0.0f, 0.8f),
    PIXELATE("Mosaic", EffectCategory.DISTORT, "Block Size", "Mix", "Grid", 0.45f, 1.0f, 0.0f),
    POSTERIZE("Posterize", EffectCategory.DISTORT, "Levels", "Contrast", "Mix", 0.5f, 0.4f, 1.0f),
    LIGHT_LEAK("Light Leak", EffectCategory.FILM, "Intensity", "Position", "Speed", 0.58f, 0.35f, 0.45f)
}

@Immutable
data class AppliedEffect(
    val id: String = UUID.randomUUID().toString(),
    val type: EffectType,
    val enabled: Boolean = true,
    val intensity: Float = type.defaultIntensity, // 0f..1f
    val paramA: Float = type.defaultParamA,       // 0f..1f
    val paramB: Float = type.defaultParamB        // 0f..1f
)
