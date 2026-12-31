package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.*
import com.example.ui.theme.*

/**
 * Custom Shapes creator, contextual vector property inspector, Text editor,
 * Blend Mode controls, and zero-permission MP4 / MP3 / WAV / JPG / PNG Import launcher.
 */
@Composable
fun ShapeAndLayerPanel(
    project: VideoProject,
    selectedLayerId: String?,
    onAddShape: (ShapeType) -> Unit,
    onAddText: (String) -> Unit,
    onImportImageClick: () -> Unit,
    onImportVideoClick: () -> Unit,
    onImportAudioClick: () -> Unit,
    onUpdateShape: ((ShapeProperties) -> ShapeProperties) -> Unit,
    onUpdateLayer: (String, (EditorLayer) -> EditorLayer) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val layer = project.layers.find { it.id == selectedLayerId }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MatteGraphite.copy(alpha = 0.96f)),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Section 1: Separate Media Layer Pickers (Zero-Permission Photo Picker + SAF Audio)
        item {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = DarkroomSurface,
                border = BorderStroke(1.dp, HairlineInk.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("IMPORT SEPARATE LAYER", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onImportImageClick()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AlabasterInk, contentColor = ObsidianCharcoal),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("import_image_button")
                        ) {
                            Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Image", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), maxLines = 1)
                        }
                        Button(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onImportVideoClick()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = ElevatedAsh, contentColor = AlabasterInk),
                            border = BorderStroke(1.dp, SilverChalk.copy(alpha = 0.5f)),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("import_video_button")
                        ) {
                            Icon(Icons.Rounded.Videocam, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Video", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), maxLines = 1)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onImportAudioClick()
                            },
                            border = BorderStroke(1.dp, HairlineInk),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("import_audio_button")
                        ) {
                            Icon(Icons.Rounded.AudioFile, contentDescription = null, tint = SilverChalk, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Audio / File", color = AlabasterInk, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onAddText("TEXT")
                            },
                            border = BorderStroke(1.dp, HairlineInk),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("add_text_layer_button")
                        ) {
                            Icon(Icons.Rounded.Title, contentDescription = null, tint = AlabasterInk, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Text Layer", color = AlabasterInk, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                        }
                    }
                    Text(
                        "Uses Android Photo Picker for JPG · PNG · MP4 and document picker for MP3 · WAV",
                        style = MaterialTheme.typography.labelSmall,
                        color = PewterMuted
                    )
                }
            }
        }

        // Section 2: Custom Vector Shapes
        item {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = DarkroomSurface,
                border = BorderStroke(1.dp, HairlineInk.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("CUSTOM SHAPES", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(ShapeType.entries) { type ->
                            Surface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onAddShape(type)
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = ElevatedAsh,
                                border = BorderStroke(1.dp, HairlineInk),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("add_shape_${type.name.lowercase()}")
                            ) {
                                Text(
                                    "+ ${type.label}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                    color = AlabasterInk,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Empty selection guidance
        if (layer == null) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = ObsidianCharcoal.copy(alpha = 0.7f),
                    border = BorderStroke(1.dp, HairlineInk.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Add a shape, text, or media file above — or select a layer on the Timeline to edit its properties.",
                        style = MaterialTheme.typography.bodySmall,
                        color = StoneGray,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }

        // Section 3: Text Layer Copy Editor
        if (layer != null && layer.type == LayerType.TEXT) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = DarkroomSurface,
                    border = BorderStroke(1.dp, HairlineInk.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("TEXT CONTENT", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                        OutlinedTextField(
                            value = layer.textContent,
                            onValueChange = { txt ->
                                onUpdateLayer(layer.id) {
                                    it.copy(textContent = txt.uppercase(), name = txt.take(16).ifBlank { "Text" })
                                }
                            },
                            label = { Text("Display Text") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("layer_text_input")
                        )
                    }
                }
            }
        }

        // Section 4: Contextual Shape Properties (only controls that affect this ShapeType!)
        if (layer != null && layer.type == LayerType.SHAPE) {
            val s = layer.shape
            val usesCornerRadius = s.shapeType == ShapeType.ROUNDED_RECT || s.shapeType == ShapeType.CROSS
            val usesSides = s.shapeType == ShapeType.POLYGON || s.shapeType == ShapeType.STAR || s.shapeType == ShapeType.WAVE
            val usesInnerRadius = s.shapeType == ShapeType.STAR || s.shapeType == ShapeType.RING
            val sidesLabel = when (s.shapeType) {
                ShapeType.STAR -> "Star Points"
                ShapeType.WAVE -> "Wave Cycles"
                else -> "Sides"
            }

            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = DarkroomSurface,
                    border = BorderStroke(1.dp, HairlineInk.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            "SHAPE · ${s.shapeType.label.uppercase()}",
                            style = MaterialTheme.typography.labelSmall,
                            color = StoneGray
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = s.filled,
                                onClick = { onUpdateShape { it.copy(filled = !it.filled) } },
                                label = { Text("Fill") },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                            if (s.strokeWidth > 0.2f) {
                                FilterChip(
                                    selected = s.dashEnabled,
                                    onClick = { onUpdateShape { it.copy(dashEnabled = !it.dashEnabled) } },
                                    label = { Text("Dashed Stroke") },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                )
                            }
                        }
                        PropSlider("Width Ratio", s.widthRatio, 0.1f..1.2f, "${(s.widthRatio * 100).toInt()}%") { v ->
                            onUpdateShape { it.copy(widthRatio = v) }
                        }
                        PropSlider("Height Ratio", s.heightRatio, 0.1f..1.2f, "${(s.heightRatio * 100).toInt()}%") { v ->
                            onUpdateShape { it.copy(heightRatio = v) }
                        }
                        if (usesCornerRadius) {
                            PropSlider(
                                if (s.shapeType == ShapeType.CROSS) "Arm Thickness" else "Corner Radius",
                                s.cornerRadius,
                                0f..1f,
                                "${(s.cornerRadius * 100).toInt()}%"
                            ) { v ->
                                onUpdateShape { it.copy(cornerRadius = v) }
                            }
                        }
                        PropSlider("Stroke Width", s.strokeWidth, 0f..18f, "${"%.1f".format(s.strokeWidth)}dp") { v ->
                            onUpdateShape { it.copy(strokeWidth = v) }
                        }
                        if (usesSides) {
                            val sideRange = if (s.shapeType == ShapeType.WAVE) 2f..8f else 3f..16f
                            PropSlider(sidesLabel, s.sides.toFloat(), sideRange, "${s.sides}") { v ->
                                onUpdateShape { it.copy(sides = v.toInt()) }
                            }
                        }
                        if (usesInnerRadius) {
                            PropSlider("Inner Radius", s.innerRadius, 0.25f..0.9f, "${(s.innerRadius * 100).toInt()}%") { v ->
                                onUpdateShape { it.copy(innerRadius = v) }
                            }
                        }
                        PropSlider("Glow Shadow", s.shadowBlur, 0f..48f, "${s.shadowBlur.toInt()}") { v ->
                            onUpdateShape { it.copy(shadowBlur = v) }
                        }
                    }
                }
            }
        }

        // Section 5: Blend Mode
        if (layer != null) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = DarkroomSurface,
                    border = BorderStroke(1.dp, HairlineInk.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("BLEND MODE · ${layer.name.uppercase()}", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(LayerBlendMode.entries) { mode ->
                                val sel = layer.blendMode == mode
                                Surface(
                                    onClick = { onUpdateLayer(layer.id) { it.copy(blendMode = mode) } },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (sel) AlabasterInk else ElevatedAsh,
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Text(
                                        mode.label,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (sel) ObsidianCharcoal else SilverChalk,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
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
private fun PropSlider(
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
