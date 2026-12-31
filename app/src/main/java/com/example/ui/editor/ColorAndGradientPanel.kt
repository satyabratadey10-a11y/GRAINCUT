package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.*
import com.example.ui.theme.*

/**
 * Professional Color Grading & Full Gradient Control Panel:
 * Sub-tab 1: Color Grading (Exposure, Contrast, Highlights, Shadows, Saturation, Temp, Tint, Fade, Grain, Vignette, Mono LUT presets)
 * Sub-tab 2: Color Gradient Engine (Solid/Linear/Radial/Sweep, Angle, Radius, multi-stop editor, cinema gradients!)
 */
@Composable
fun ColorAndGradientPanel(
    project: VideoProject,
    selectedLayerId: String?,
    onUpdateGrade: ((ColorGrade) -> ColorGrade) -> Unit,
    onUpdateGradient: ((GradientConfig) -> GradientConfig) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    var subMode by remember { mutableIntStateOf(0) } // 0 = Grading, 1 = Gradients
    val layer = project.layers.find { it.id == selectedLayerId }
    val grade = project.colorGrade

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MatteGraphite.copy(alpha = 0.96f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(DarkroomSurface)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("Color Grading", "Color Gradients").forEachIndexed { idx, label ->
                val sel = subMode == idx
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        subMode = idx
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = if (sel) AlabasterInk else ElevatedAsh,
                    modifier = Modifier.testTag("color_subtab_$idx")
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (sel) ObsidianCharcoal else SilverChalk,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (subMode == 0) {
                Surface(
                    onClick = { onUpdateGrade { it.copy(monochrome = !it.monochrome) } },
                    shape = RoundedCornerShape(8.dp),
                    color = if (grade.monochrome) AlabasterInk else ElevatedAsh
                ) {
                    Text(
                        "B&W",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (grade.monochrome) ObsidianCharcoal else StoneGray,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        if (subMode == 0) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    val luts = listOf(
                        "Tri-X" to ColorGrade(exposure = 0.04f, contrast = 1.28f, grain = 0.52f, vignette = 0.45f, monochrome = true),
                        "Silver" to ColorGrade(exposure = 0.1f, contrast = 1.08f, grain = 0.25f, fade = 0.12f, saturation = 0.06f),
                        "Matte" to ColorGrade(exposure = -0.04f, contrast = 0.94f, fade = 0.24f, grain = 0.36f, saturation = 0.14f),
                        "Noir" to ColorGrade(exposure = -0.12f, contrast = 1.48f, vignette = 0.72f, grain = 0.42f, monochrome = true),
                        "Tungsten" to ColorGrade(exposure = 0.05f, contrast = 1.15f, temperature = 0.45f, saturation = 0.55f, grain = 0.3f)
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(luts) { (name, preset) ->
                            Surface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onUpdateGrade { preset }
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = ElevatedAsh,
                                border = BorderStroke(1.dp, HairlineInk)
                            ) {
                                Text(name, style = MaterialTheme.typography.labelSmall, color = AlabasterInk, modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp))
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
                item { GradeSlider("Exposure", grade.exposure, -1f..1f, "${"%.2f".format(grade.exposure)} ev") { v -> onUpdateGrade { it.copy(exposure = v) } } }
                item { GradeSlider("Contrast", grade.contrast, 0.3f..2.0f, "${"%.2f".format(grade.contrast)}") { v -> onUpdateGrade { it.copy(contrast = v) } } }
                item { GradeSlider("Film Grain", grade.grain, 0f..1f, "${(grade.grain * 100).toInt()}%") { v -> onUpdateGrade { it.copy(grain = v) } } }
                item { GradeSlider("Vignette", grade.vignette, 0f..1f, "${(grade.vignette * 100).toInt()}%") { v -> onUpdateGrade { it.copy(vignette = v) } } }
                item { GradeSlider("Highlights", grade.highlights, -1f..1f, "${"%.2f".format(grade.highlights)}") { v -> onUpdateGrade { it.copy(highlights = v) } } }
                item { GradeSlider("Shadows", grade.shadows, -1f..1f, "${"%.2f".format(grade.shadows)}") { v -> onUpdateGrade { it.copy(shadows = v) } } }
                item { GradeSlider("Saturation", grade.saturation, 0f..2f, "${(grade.saturation * 100).toInt()}%") { v -> onUpdateGrade { it.copy(saturation = v, monochrome = false) } } }
                item { GradeSlider("Temperature", grade.temperature, -1f..1f, "${"%.2f".format(grade.temperature)}") { v -> onUpdateGrade { it.copy(temperature = v) } } }
                item { GradeSlider("Tint", grade.tint, -1f..1f, "${"%.2f".format(grade.tint)}") { v -> onUpdateGrade { it.copy(tint = v) } } }
                item { GradeSlider("Paper Fade", grade.fade, 0f..0.45f, "${(grade.fade * 100).toInt()}%") { v -> onUpdateGrade { it.copy(fade = v) } } }
            }
        } else {
            val grad = layer?.gradient ?: project.backgroundGradient
            val swatches = listOf(
                0xFFF2F1EC, 0xFFCFCFC8, 0xFF8C8B84, 0xFF454549, 0xFF1A1A1D,
                0xFFD8B89A, 0xFF89A4B8, 0xFFB8969C, 0xFF8FB5A2
            )
            val gradPresets = listOf(
                "Alabaster" to listOf(GradientStop(0f, 0xFFF2F1EC), GradientStop(0.5f, 0xFF8C8B84), GradientStop(1f, 0xFF1D1D20)),
                "Obsidian" to listOf(GradientStop(0f, 0xFF6B6B70), GradientStop(1f, 0xFF111113)),
                "Silver Mist" to listOf(GradientStop(0f, 0xFFE6E5E0), GradientStop(1f, 0xFFA2A19A)),
                "Sepia Foil" to listOf(GradientStop(0f, 0xFFEADAC6), GradientStop(0.6f, 0xFF8E7963), GradientStop(1f, 0xFF201D1B)),
                "Cyan Steel" to listOf(GradientStop(0f, 0xFFD9E3E8), GradientStop(0.55f, 0xFF6E828E), GradientStop(1f, 0xFF1A1F24))
            )

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    // Live Gradient Preview Bar
                    val sorted = grad.stops.sortedBy { it.position }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Brush.horizontalGradient(sorted.map { Color(it.colorArgb) }))
                            .border(1.dp, HairlineInk, RoundedCornerShape(10.dp))
                    )
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GradientMode.entries.forEach { mode ->
                            val sel = grad.mode == mode
                            Surface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onUpdateGradient { it.copy(mode = mode) }
                                },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) AlabasterInk else ElevatedAsh,
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text(
                                    mode.label,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (sel) ObsidianCharcoal else SilverChalk,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }
                }
                item {
                    GradeSlider("Angle", grad.angleDeg, 0f..360f, "${grad.angleDeg.toInt()}°") { v ->
                        onUpdateGradient { it.copy(angleDeg = v) }
                    }
                    GradeSlider("Radial Scale", grad.radiusScale, 0.2f..1.6f, "${"%.2f".format(grad.radiusScale)}x") { v ->
                        onUpdateGradient { it.copy(radiusScale = v) }
                    }
                }
                item {
                    Text("PRESET GRADIENTS", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                    Spacer(Modifier.height(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(gradPresets) { (name, stops) ->
                            Surface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onUpdateGradient { it.copy(stops = stops) }
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = ElevatedAsh,
                                border = BorderStroke(1.dp, HairlineInk)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(18.dp, 12.dp)
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(Brush.horizontalGradient(stops.map { Color(it.colorArgb) }))
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(name, style = MaterialTheme.typography.labelSmall, color = AlabasterInk)
                                }
                            }
                        }
                    }
                }
                item {
                    Text("START & END STOP SWATCHES", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("A:", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                        swatches.forEach { argb ->
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb))
                                    .border(1.dp, HairlineInk, CircleShape)
                                    .clickable {
                                        onUpdateGradient { g ->
                                            val updated = g.stops.toMutableList()
                                            updated[0] = updated[0].copy(colorArgb = argb)
                                            g.copy(stops = updated)
                                        }
                                    }
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("B:", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                        swatches.forEach { argb ->
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb))
                                    .border(1.dp, HairlineInk, CircleShape)
                                    .clickable {
                                        onUpdateGradient { g ->
                                            val updated = g.stops.toMutableList()
                                            val last = updated.lastIndex
                                            updated[last] = updated[last].copy(colorArgb = argb)
                                            g.copy(stops = updated)
                                        }
                                    }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GradeSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    readout: String,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = SilverChalk)
            Text(readout, style = MaterialTheme.typography.labelSmall, color = AlabasterInk)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.height(26.dp)
        )
    }
}
