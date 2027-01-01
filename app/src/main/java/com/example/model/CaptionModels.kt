package com.example.model

import androidx.compose.runtime.Immutable
import java.util.UUID

/**
 * Timed caption segment produced by Whisper (whisper.cpp server), SRT/VTT import,
 * on-device live dictation, or RMS voice-activity-aligned transcript text.
 */
@Immutable
data class CaptionSegment(
    val id: String = UUID.randomUUID().toString(),
    val startMs: Long,
    val endMs: Long,
    val text: String
)

enum class CaptionAnimPreset(val label: String, val detail: String) {
    KINETIC_POP("Pop", "Elastic scale punch"),
    SLIDE_UP("Slide", "Smooth vertical rise"),
    FADE_SMOOTH("Fade", "Soft opacity dissolve"),
    SCALE_SNAP("Snap", "Fast zoom settle"),
    GLITCH_HIT("Glitch", "Shake + twitch impact"),
    NONE("Static", "No auto keyframes")
}

@Immutable
data class CaptionSettings(
    val whisperServerUrl: String = "http://127.0.0.1:8080/inference",
    val language: String = "auto",
    val wordsPerCaption: Int = 4,
    val positionY: Float = 0.62f,
    val scale: Float = 1.0f,
    val animPreset: CaptionAnimPreset = CaptionAnimPreset.KINETIC_POP,
    val uppercase: Boolean = false
)

enum class CaptionSourceMode(val label: String) {
    WHISPER("whisper.cpp"),
    SRT("SRT / VTT"),
    ALIGN("Align Text"),
    MIC("Live Mic")
}
