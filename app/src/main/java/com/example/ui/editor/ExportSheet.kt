package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.model.*
import com.example.ui.theme.*

/**
 * RenderRust H.264 MP4 Export Sheet:
 * 5 resolutions (4K 2160p, 2K 1440p, 1080p FHD, 720p HD, 480p SD),
 * up to 60fps rendering, NO watermark, live RenderRust render progress!
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportSheet(
    project: VideoProject,
    config: ExportConfig,
    exportState: ExportState,
    onUpdateConfig: ((ExportConfig) -> ExportConfig) -> Unit,
    onStartExport: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = {
            if (exportState !is ExportState.Rendering) onDismiss()
        },
        sheetState = sheetState,
        containerColor = MatteGraphite,
        contentColor = AlabasterInk,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Export Master MP4", style = MaterialTheme.typography.titleLarge)
                    Text("Zero watermark · RenderRust H.264 · Movies/GrainCut", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                }
                IconButton(onClick = onDismiss, enabled = exportState !is ExportState.Rendering) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close export sheet", tint = SilverChalk)
                }
            }

            when (exportState) {
                is ExportState.Rendering -> {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = DarkroomSurface,
                        border = BorderStroke(1.dp, HairlineInk),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(exportState.status, style = MaterialTheme.typography.labelMedium, color = AlabasterInk)
                                Text("${(exportState.progress * 100).toInt()}%", style = MaterialTheme.typography.labelLarge, color = AlabasterInk)
                            }
                            LinearProgressIndicator(
                                progress = { exportState.progress.coerceIn(0f, 1f) },
                                color = AlabasterInk,
                                trackColor = ElevatedAsh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                            Text(
                                "Frame ${exportState.frame} / ${exportState.totalFrames}",
                                style = MaterialTheme.typography.labelSmall,
                                color = StoneGray
                            )
                        }
                    }
                }
                is ExportState.Completed -> {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = DarkroomSurface,
                        border = BorderStroke(1.dp, AlabasterInk.copy(alpha = 0.7f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = AlabasterInk, modifier = Modifier.size(36.dp))
                            Text("Render Complete", style = MaterialTheme.typography.titleMedium, color = AlabasterInk)
                            if (exportState.width > 0 && exportState.height > 0 && exportState.fps > 0) {
                                Text(
                                    "${exportState.width}×${exportState.height} · ${exportState.fps} fps CFR",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = AlabasterInk
                                )
                            }
                            Text(exportState.displayName, style = MaterialTheme.typography.labelSmall, color = SilverChalk)
                            Text(
                                "${"%.2f".format(exportState.sizeBytes / (1024f * 1024f))} MB · Saved to Gallery (Movies/GrainCut)",
                                style = MaterialTheme.typography.bodyMedium,
                                color = StoneGray
                            )
                            Spacer(Modifier.height(6.dp))
                            Button(
                                onClick = { onReset(); onDismiss() },
                                colors = ButtonDefaults.buttonColors(containerColor = AlabasterInk, contentColor = ObsidianCharcoal),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Done")
                            }
                        }
                    }
                }
                is ExportState.Failed -> {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = DangerContainer,
                        border = BorderStroke(1.dp, DangerCharcoal.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Export Error", style = MaterialTheme.typography.titleSmall, color = AlabasterInk)
                            Text(exportState.message, style = MaterialTheme.typography.bodyMedium, color = DangerCharcoal)
                            TextButton(onClick = onReset) { Text("Try Again", color = AlabasterInk) }
                        }
                    }
                }
                ExportState.Idle -> {
                    Text("RESOLUTION (5 OPTIONS)", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(ExportResolution.entries) { res ->
                            val sel = config.resolution == res
                            Surface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onUpdateConfig { it.copy(resolution = res, bitrateMbps = res.bitrateMbps) }
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = if (sel) AlabasterInk else DarkroomSurface,
                                border = BorderStroke(1.dp, if (sel) AlabasterInk else HairlineInk),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("export_res_${res.badge}")
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        res.badge,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = if (sel) ObsidianCharcoal else AlabasterInk
                                    )
                                    Text(
                                        res.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (sel) ObsidianCharcoal.copy(alpha = 0.78f) else StoneGray
                                    )
                                }
                            }
                        }
                    }

                    Text("FRAME RATE", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(24, 30, 60).forEach { fps ->
                            val sel = config.fps == fps
                            FilterChip(
                                selected = sel,
                                onClick = { onUpdateConfig { it.copy(fps = fps) } },
                                label = { Text("${fps} fps") },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                        }
                    }

                    Column {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("BITRATE", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                            Text("${config.bitrateMbps} Mbps", style = MaterialTheme.typography.labelMedium, color = AlabasterInk)
                        }
                        Slider(
                            value = config.bitrateMbps.toFloat(),
                            onValueChange = { onUpdateConfig { cfg -> cfg.copy(bitrateMbps = it.toInt()) } },
                            valueRange = 2f..36f
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("Include 35mm Analog Grain", style = MaterialTheme.typography.bodyLarge, color = AlabasterInk)
                            Text("Burn textured film noise directly into frames", style = MaterialTheme.typography.bodyMedium, color = StoneGray)
                        }
                        Switch(
                            checked = config.includeGrainOverlay,
                            onCheckedChange = { onUpdateConfig { cfg -> cfg.copy(includeGrainOverlay = it) } }
                        )
                    }

                    Button(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onStartExport()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AlabasterInk, contentColor = ObsidianCharcoal),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("start_export_button")
                    ) {
                        Icon(Icons.Rounded.Movie, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Render ${config.resolution.badge} · ${config.fps}fps (${project.aspectRatio.label})",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }
        }
    }
}
