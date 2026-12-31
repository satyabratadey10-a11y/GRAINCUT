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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.SwapHoriz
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
import com.example.model.*
import com.example.ui.theme.*

/**
 * Color Grading & Multi-Stop Gradient Control Panel:
 * Sub-tab 1: Color Grading (Exposure, Contrast, Highlights, Shadows, Saturation, Temp, Tint, Fade, Grain, Vignette, Mono LUT presets)
 * Sub-tab 2: Color Gradient Engine (Solid/Linear/Radial/Sweep, contextual Angle/Radius sliders, Reverse, 2/3-stop editor)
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
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("Color Grading", "Gradients").forEachIndexed { idx, label ->
                val sel = subMode == idx
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        subMode = idx
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = if (sel) AlabasterInk else ElevatedAsh,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("color_subtab_$idx")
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
                    color = if (grade.monochrome) AlabasterInk else ElevatedAsh,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("grade_bw_toggle")
                ) {
                    Text(
                        "B&W",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = if (grade.monochrome) ObsidianCharcoal else StoneGray,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            } else {
                Text(
                    if (layer != null) layer.name else "Background",
                    style = MaterialTheme.typography.labelSmall,
                    color = StoneGray,
                    maxLines = 1
                )
            }
        }

        if (subMode == 0) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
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
                                border = BorderStroke(1.dp, HairlineInk),
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Text(
                                    name,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                    color = AlabasterInk,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = DarkroomSurface,
                        border = BorderStroke(1.dp, HairlineInk.copy(alpha = 0.65f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            GradeSlider("Exposure", grade.exposure, -1f..1f, "${"%.2f".format(grade.exposure)} ev") { v -> onUpdateGrade { it.copy(exposure = v) } }
                            GradeSlider("Contrast", grade.contrast, 0.3f..2.0f, "${"%.2f".format(grade.contrast)}") { v -> onUpdateGrade { it.copy(contrast = v) } }
                            GradeSlider("Highlights", grade.highlights, -1f..1f, "${"%.2f".format(grade.highlights)}") { v -> onUpdateGrade { it.copy(highlights = v) } }
                            GradeSlider("Shadows", grade.shadows, -1f..1f, "${"%.2f".format(grade.shadows)}") { v -> onUpdateGrade { it.copy(shadows = v) } }
                            GradeSlider("Film Grain", grade.grain, 0f..1f, "${(grade.grain * 100).toInt()}%") { v -> onUpdateGrade { it.copy(grain = v) } }
                            GradeSlider("Vignette", grade.vignette, 0f..1f, "${(grade.vignette * 100).toInt()}%") { v -> onUpdateGrade { it.copy(vignette = v) } }
                            GradeSlider("Saturation", grade.saturation, 0f..2f, "${(grade.saturation * 100).toInt()}%") { v -> onUpdateGrade { it.copy(saturation = v, monochrome = false) } }
                            GradeSlider("Temperature", grade.temperature, -1f..1f, "${"%.2f".format(grade.temperature)}") { v -> onUpdateGrade { it.copy(temperature = v) } }
                            GradeSlider("Tint", grade.tint, -1f..1f, "${"%.2f".format(grade.tint)}") { v -> onUpdateGrade { it.copy(tint = v) } }
                            GradeSlider("Paper Fade", grade.fade, 0f..0.45f, "${(grade.fade * 100).toInt()}%") { v -> onUpdateGrade { it.copy(fade = v) } }
                        }
                    }
                }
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
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    val sorted = grad.stops.sortedBy { it.position }
                    val brush = if (sorted.size >= 2) {
                        Brush.horizontalGradient(sorted.map { Color(it.colorArgb) })
                    } else {
                        val c = Color(sorted.firstOrNull()?.colorArgb ?: 0xFFECEBE6)
                        Brush.horizontalGradient(listOf(c, c))
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(brush)
                            .border(1.dp, HairlineInk, RoundedCornerShape(10.dp))
                    )
                }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GradientMode.entries.forEach { mode ->
                            val sel = grad.mode == mode
                            Surface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onUpdateGradient { it.copy(mode = mode) }
                                },
                                shape = RoundedCornerShape(8.dp),
                                color = if (sel) AlabasterInk else ElevatedAsh,
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                            ) {
                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 8.dp)) {
                                    Text(
                                        mode.label,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (sel) ObsidianCharcoal else SilverChalk,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
                // Show ONLY controls that actually affect the selected GradientMode
                if (grad.mode != GradientMode.SOLID) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = DarkroomSurface,
                            border = BorderStroke(1.dp, HairlineInk.copy(alpha = 0.65f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (grad.mode == GradientMode.LINEAR || grad.mode == GradientMode.SWEEP) {
                                    GradeSlider("Angle", grad.angleDeg, 0f..360f, "${grad.angleDeg.toInt()}°") { v ->
                                        onUpdateGradient { it.copy(angleDeg = v) }
                                    }
                                }
                                if (grad.mode == GradientMode.RADIAL) {
                                    GradeSlider("Radial Scale", grad.radiusScale, 0.2f..1.6f, "${"%.2f".format(grad.radiusScale)}x") { v ->
                                        onUpdateGradient { it.copy(radiusScale = v) }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onUpdateGradient { g ->
                                                val reversed = g.stops.sortedBy { it.position }
                                                    .map { it.copy(position = 1f - it.position) }
                                                    .sortedBy { it.position }
                                                g.copy(stops = reversed)
                                            }
                                        },
                                        border = BorderStroke(1.dp, HairlineInk),
                                        modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
                                    ) {
                                        Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp), tint = SilverChalk)
                                        Spacer(Modifier.width(4.dp))
                                        Text("Reverse", style = MaterialTheme.typography.labelSmall, color = AlabasterInk)
                                    }
                                    val hasMidStop = grad.stops.size >= 3
                                    OutlinedButton(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onUpdateGradient { g ->
                                                val sorted = g.stops.sortedBy { it.position }
                                                val next = if (sorted.size >= 3) {
                                                    listOf(sorted.first(), sorted.last())
                                                } else {
                                                    listOf(sorted.first(), GradientStop(0.5f, 0xFF8C8B84), sorted.last())
                                                }
                                                g.copy(stops = next)
                                            }
                                        },
                                        border = BorderStroke(1.dp, HairlineInk),
                                        modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
                                    ) {
                                        Icon(
                                            if (hasMidStop) Icons.Rounded.Remove else Icons.Rounded.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = SilverChalk
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            if (hasMidStop) "Drop Mid" else "Add Mid",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = AlabasterInk
                                        )
                                    }
                                }
                            }
                        }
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
                                border = BorderStroke(1.dp, HairlineInk),
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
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
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = DarkroomSurface,
                        border = BorderStroke(1.dp, HairlineInk.copy(alpha = 0.65f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("COLOR STOPS", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                            StopSwatchRow(
                                label = "Start",
                                activeArgb = grad.stops.minByOrNull { it.position }?.colorArgb,
                                swatches = swatches
                            ) { argb ->
                                onUpdateGradient { g ->
                                    val sorted = g.stops.sortedBy { it.position }.toMutableList()
                                    if (sorted.isNotEmpty()) sorted[0] = sorted[0].copy(colorArgb = argb)
                                    g.copy(stops = sorted)
                                }
                            }
                            if (grad.stops.size >= 3) {
                                StopSwatchRow(
                                    label = "Mid",
                                    activeArgb = grad.stops.sortedBy { it.position }[1].colorArgb,
                                    swatches = swatches
                                ) { argb ->
                                    onUpdateGradient { g ->
                                        val sorted = g.stops.sortedBy { it.position }.toMutableList()
                                        if (sorted.size >= 3) sorted[1] = sorted[1].copy(colorArgb = argb)
                                        g.copy(stops = sorted)
                                    }
                                }
                            }
                            StopSwatchRow(
                                label = "End",
                                activeArgb = grad.stops.maxByOrNull { it.position }?.colorArgb,
                                swatches = swatches
                            ) { argb ->
                                onUpdateGradient { g ->
                                    val sorted = g.stops.sortedBy { it.position }.toMutableList()
                                    if (sorted.isNotEmpty()) sorted[sorted.lastIndex] = sorted[sorted.lastIndex].copy(colorArgb = argb)
                                    g.copy(stops = sorted)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StopSwatchRow(
    label: String,
    activeArgb: Long?,
    swatches: List<Long>,
    onPick: (Long) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = StoneGray,
            modifier = Modifier.width(38.dp)
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            items(swatches) { argb ->
                val isSelected = activeArgb == argb
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable { onPick(argb) },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) AlabasterInk else HairlineInk,
                                shape = CircleShape
                            )
                    )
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
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = SilverChalk)
            Text(readout, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold), color = AlabasterInk)
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
