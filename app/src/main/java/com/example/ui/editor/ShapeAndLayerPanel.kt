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
import androidx.compose.runtime.*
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
 * Custom Shapes creator, full vector property inspector, Text Plate editor,
 * Blend Mode controls, and zero-permission MP4 / MP3 / WAV / JPG / PNG Import launcher.
 */
@Composable
fun ShapeAndLayerPanel(
    project: VideoProject,
    selectedLayerId: String?,
    onAddShape: (ShapeType) -> Unit,
    onAddText: (String) -> Unit,
    onImportMediaClick: () -> Unit,
    onUpdateShape: ((ShapeProperties) -> ShapeProperties) -> Unit,
    onUpdateLayer: (String, (EditorLayer) -> EditorLayer) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val layer = project.layers.find { it.id == selectedLayerId }
    var newTextInput by remember { mutableStateOf("NOIR") }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MatteGraphite.copy(alpha = 0.96f)),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            // Import Media (mp4 / mp3 / wav / jpg / png) + Add Text Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onImportMediaClick()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AlabasterInk, contentColor = ObsidianCharcoal),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("import_media_button")
                ) {
                    Icon(Icons.Rounded.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Import MP4/MP3/PNG", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold))
                }
                OutlinedButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onAddText(newTextInput.ifBlank { "FRAME" })
                    },
                    border = BorderStroke(1.dp, HairlineInk),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.testTag("add_text_layer_button")
                ) {
                    Icon(Icons.Rounded.Title, contentDescription = null, tint = AlabasterInk, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Text", color = AlabasterInk, style = MaterialTheme.typography.labelSmall)
                }
            }
        }

        item {
            Text("ADD CUSTOM SHAPE", style = MaterialTheme.typography.labelSmall, color = StoneGray)
            Spacer(Modifier.height(6.dp))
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
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }

        if (layer != null && layer.type == LayerType.TEXT) {
            item {
                OutlinedTextField(
                    value = layer.textContent,
                    onValueChange = { txt -> onUpdateLayer(layer.id) { it.copy(textContent = txt.uppercase(), name = txt.take(16).ifBlank { "Text" }) } },
                    label = { Text("Text Plate Copy") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        if (layer != null && layer.type == LayerType.SHAPE) {
            val s = layer.shape
            item {
                Text("SHAPE PROPERTIES · ${s.shapeType.label.uppercase()}", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = s.filled,
                        onClick = { onUpdateShape { it.copy(filled = !it.filled) } },
                        label = { Text("Fill") }
                    )
                    FilterChip(
                        selected = s.dashEnabled,
                        onClick = { onUpdateShape { it.copy(dashEnabled = !it.dashEnabled) } },
                        label = { Text("Dashed Stroke") }
                    )
                }
            }
            item {
                PropSlider("Width Ratio", s.widthRatio, 0.1f..1.2f, "${(s.widthRatio * 100).toInt()}%") { v -> onUpdateShape { it.copy(widthRatio = v) } }
                PropSlider("Height Ratio", s.heightRatio, 0.1f..1.2f, "${(s.heightRatio * 100).toInt()}%") { v -> onUpdateShape { it.copy(heightRatio = v) } }
                PropSlider("Corner Radius", s.cornerRadius, 0f..1f, "${(s.cornerRadius * 100).toInt()}%") { v -> onUpdateShape { it.copy(cornerRadius = v) } }
                PropSlider("Stroke Width", s.strokeWidth, 0f..18f, "${"%.1f".format(s.strokeWidth)}dp") { v -> onUpdateShape { it.copy(strokeWidth = v) } }
                PropSlider("Sides / Points", s.sides.toFloat(), 3f..16f, "${s.sides}") { v -> onUpdateShape { it.copy(sides = v.toInt()) } }
                PropSlider("Inner Radius", s.innerRadius, 0.15f..0.9f, "${(s.innerRadius * 100).toInt()}%") { v -> onUpdateShape { it.copy(innerRadius = v) } }
                PropSlider("Glow Shadow", s.shadowBlur, 0f..48f, "${s.shadowBlur.toInt()}") { v -> onUpdateShape { it.copy(shadowBlur = v) } }
            }
        }

        if (layer != null) {
            item {
                Text("BLEND MODE", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                Spacer(Modifier.height(6.dp))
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
                                style = MaterialTheme.typography.labelSmall,
                                color = if (sel) ObsidianCharcoal else SilverChalk,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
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
