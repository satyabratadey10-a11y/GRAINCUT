package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.*
import com.example.ui.theme.*
import kotlin.math.ceil

/**
 * Multi-track keyframe timeline with:
 * - Structured non-overflowing transport & clip action rows
 * - Keyframe jump controls + sleek custom-styled value slider (keyframe toggle sits above timeline in EditorScreen)
 * - Locked horizontal ruler-to-track and vertical header-to-track scrolling
 * - Adaptive Canvas ruler scaling cleanly for unlimited project durations
 * - Working layer lock, visibility, split, duplicate, and delete actions
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimelinePanel(
    project: VideoProject,
    playheadMs: Long,
    isPlaying: Boolean,
    isLooping: Boolean,
    selectedLayerId: String?,
    selectedProperty: AnimatableProperty,
    selectedKeyframeId: String?,
    onSeek: (Long) -> Unit,
    onTogglePlay: () -> Unit,
    onToggleLoop: () -> Unit,
    onSelectLayer: (String) -> Unit,
    onSelectProperty: (AnimatableProperty) -> Unit,
    onSelectKeyframe: (String?) -> Unit,
    onMoveKeyframe: (String, String, Long) -> Unit,
    onDeleteKeyframe: (String, String) -> Unit,
    onJumpKeyframe: (Int) -> Unit,
    onUpdatePropertyValue: (AnimatableProperty, Float) -> Unit,
    onSplitLayer: () -> Unit,
    onDuplicateLayer: () -> Unit,
    onDeleteLayer: () -> Unit,
    onToggleVisibility: (String) -> Unit,
    onToggleLock: (String) -> Unit,
    onOpenSpeedGraph: () -> Unit,
    waveforms: Map<String, FloatArray> = emptyMap(),
    onImportClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    var zoom by remember { mutableFloatStateOf(1.1f) }
    var showWaveforms by remember { mutableStateOf(true) }
    val hScroll = rememberScrollState()
    val vScroll = rememberScrollState()
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    val dpPerSecond = 110f * zoom
    val pxPerSecond = with(density) { dpPerSecond.dp.toPx() }
    val durationSec = (project.durationMs / 1000f).coerceAtLeast(1f)
    val totalWidthDp = ((durationSec + 1.5f) * dpPerSecond).dp.coerceAtLeast(320.dp)
    val headerWidth = 132.dp
    val rowHeight = 48.dp
    val rulerHeight = 32.dp

    val orderedLayers = remember(project.layers) {
        project.layers.sortedByDescending { it.zIndex }
    }
    val selectedLayer = remember(project.layers, selectedLayerId) {
        project.layers.find { it.id == selectedLayerId }
    }
    val selectedKeyframe = remember(selectedLayer, selectedKeyframeId) {
        selectedLayer?.keyframes?.find { it.id == selectedKeyframeId }
    }

    val evalState = selectedLayer?.let { KeyframeEngine.evaluateLayerAt(it, playheadMs) }
    val liveValue = when (selectedProperty) {
        AnimatableProperty.POSITION_X -> evalState?.positionX ?: 0f
        AnimatableProperty.POSITION_Y -> evalState?.positionY ?: 0f
        AnimatableProperty.SCALE -> evalState?.scale ?: 1f
        AnimatableProperty.ROTATION -> evalState?.rotationDeg ?: 0f
        AnimatableProperty.OPACITY -> evalState?.opacity ?: 1f
        AnimatableProperty.CORNER_RADIUS -> evalState?.cornerRadius ?: 0.2f
        AnimatableProperty.GRADIENT_ANGLE -> evalState?.gradientAngleDeg ?: 45f
        AnimatableProperty.EXPOSURE -> evalState?.exposureOffset ?: 0f
    }

    val rulerLabelStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = 9.sp,
        color = StoneGray
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MatteGraphite.copy(alpha = 0.96f))
    ) {
        // 1. Transport Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(DarkroomSurface)
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onTogglePlay()
                },
                modifier = Modifier.testTag("timeline_play_pause")
            ) {
                Icon(
                    if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = AlabasterInk,
                    modifier = Modifier.size(26.dp)
                )
            }
            Text(
                text = KeyframeEngine.formatTimecode(playheadMs, project.fps),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = AlabasterInk,
                maxLines = 1,
                modifier = Modifier.testTag("timeline_timecode")
            )
            Text(
                text = " / ${KeyframeEngine.formatTimecode(project.durationMs, project.fps)}",
                style = MaterialTheme.typography.labelSmall,
                color = PewterMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.weight(1f))
            IconButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    showWaveforms = !showWaveforms
                },
                modifier = Modifier.testTag("timeline_wave_toggle")
            ) {
                Icon(
                    Icons.Rounded.GraphicEq,
                    contentDescription = if (showWaveforms) "Hide audio waveforms" else "Show audio waveforms",
                    tint = if (showWaveforms) AlabasterInk else PewterMuted,
                    modifier = Modifier.size(19.dp)
                )
            }
            IconButton(
                onClick = onToggleLoop,
                modifier = Modifier.testTag("timeline_loop_button")
            ) {
                Icon(
                    Icons.Rounded.Repeat,
                    contentDescription = "Loop playback",
                    tint = if (isLooping) AlabasterInk else PewterMuted,
                    modifier = Modifier.size(19.dp)
                )
            }
            IconButton(
                onClick = onOpenSpeedGraph,
                modifier = Modifier.testTag("open_speed_graph_button")
            ) {
                Icon(
                    Icons.Rounded.ShowChart,
                    contentDescription = "Open speed graph",
                    tint = SilverChalk,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // 2. Selected Layer Keyframe Navigation + Sleek Value Slider + Property Chips
        if (selectedLayer != null) {
            HorizontalDivider(color = HairlineInk.copy(alpha = 0.4f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ObsidianCharcoal.copy(alpha = 0.55f))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onJumpKeyframe(-1)
                    },
                    modifier = Modifier.testTag("kf_prev_button")
                ) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "Previous keyframe", tint = SilverChalk)
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            selectedProperty.shortLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = StoneGray
                        )
                        Text(
                            formatPropVal(selectedProperty, liveValue),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 10.sp),
                            color = AlabasterInk
                        )
                    }
                    val sliderVal = liveValue.coerceIn(selectedProperty.minValue, selectedProperty.maxValue)
                    Slider(
                        value = sliderVal,
                        onValueChange = { onUpdatePropertyValue(selectedProperty, it) },
                        valueRange = selectedProperty.minValue..selectedProperty.maxValue,
                        thumb = {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(CircleShape)
                                    .background(AlabasterInk)
                                    .border(2.dp, ObsidianCharcoal, CircleShape)
                            )
                        },
                        track = { sliderState ->
                            val fraction = ((sliderState.value - sliderState.valueRange.start) /
                                (sliderState.valueRange.endInclusive - sliderState.valueRange.start).coerceAtLeast(0.0001f))
                                .coerceIn(0f, 1f)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(HairlineInk)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(fraction)
                                        .fillMaxHeight()
                                        .background(AlabasterInk)
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("kf_value_slider")
                    )
                }

                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onJumpKeyframe(+1)
                    },
                    modifier = Modifier.testTag("kf_next_button")
                ) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = "Next keyframe", tint = SilverChalk)
                }
            }

            // Property Selector Chips
            LazyRow(
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MatteGraphite)
            ) {
                items(AnimatableProperty.entries) { prop ->
                    val kfCount = selectedLayer.keyframes.count { it.property == prop }
                    val selected = prop == selectedProperty
                    Surface(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectProperty(prop)
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = if (selected) AlabasterInk else ElevatedAsh,
                        border = BorderStroke(1.dp, if (selected) AlabasterInk else HairlineInk),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("prop_chip_${prop.name.lowercase()}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                prop.shortLabel,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (selected) ObsidianCharcoal else SilverChalk
                            )
                            if (kfCount > 0) {
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    "◆$kfCount",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                    color = if (selected) ObsidianCharcoal else StoneGray
                                )
                            }
                        }
                    }
                }
            }

            // Structured Selected Layer Tool Strip (Lock, Split, Duplicate, Delete, Del Key)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DarkroomSurface.copy(alpha = 0.72f))
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    selectedLayer.name,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = StoneGray,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 6.dp)
                )
                if (selectedKeyframe != null) {
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onDeleteKeyframe(selectedLayer.id, selectedKeyframe.id)
                        },
                        modifier = Modifier.testTag("kf_delete_selected_button")
                    ) {
                        Icon(
                            Icons.Rounded.HighlightOff,
                            contentDescription = "Delete selected keyframe",
                            tint = AlabasterInk,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onToggleLock(selectedLayer.id)
                    },
                    modifier = Modifier.testTag("timeline_lock_button")
                ) {
                    Icon(
                        if (selectedLayer.locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                        contentDescription = if (selectedLayer.locked) "Unlock layer" else "Lock layer",
                        tint = if (selectedLayer.locked) AlabasterInk else StoneGray,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSplitLayer()
                    },
                    modifier = Modifier.testTag("timeline_split_button")
                ) {
                    Icon(Icons.Rounded.ContentCut, contentDescription = "Split clip", tint = SilverChalk, modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onDuplicateLayer()
                    },
                    modifier = Modifier.testTag("timeline_duplicate_button")
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Duplicate layer", tint = SilverChalk, modifier = Modifier.size(18.dp))
                }
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDeleteLayer()
                    },
                    modifier = Modifier.testTag("timeline_delete_button")
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete layer", tint = StoneGray, modifier = Modifier.size(19.dp))
                }
            }
        }

        HorizontalDivider(color = HairlineInk.copy(alpha = 0.65f))

        // 3. Pinned Ruler Row (locked horizontally to tracks via shared hScroll)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(rulerHeight)
                .background(DarkroomSurface)
        ) {
            Box(
                modifier = Modifier
                    .width(headerWidth)
                    .fillMaxHeight()
                    .background(DarkroomSurface)
                    .border(width = 0.5.dp, color = HairlineInk.copy(alpha = 0.5f))
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        zoom = when {
                            zoom < 1.2f -> 1.8f
                            zoom < 2.2f -> 2.8f
                            else -> 0.8f
                        }
                    }
                    .testTag("timeline_zoom_button")
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("ZOOM", style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp), color = PewterMuted)
                    Text("${"%.1f".format(zoom)}x", style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold), color = AlabasterInk)
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .horizontalScroll(hScroll)
            ) {
                Box(
                    modifier = Modifier
                        .width(totalWidthDp)
                        .fillMaxHeight()
                        .pointerInput(pxPerSecond) {
                            detectTapGestures { offset ->
                                val ms = ((offset.x / pxPerSecond) * 1000f).toLong().coerceAtLeast(0L)
                                onSeek(ms)
                            }
                        }
                        .pointerInput(pxPerSecond) {
                            detectHorizontalDragGestures { change, _ ->
                                change.consume()
                                val ms = ((change.position.x / pxPerSecond) * 1000f).toLong().coerceAtLeast(0L)
                                onSeek(ms)
                            }
                        }
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val stepSec = when {
                            durationSec > 1800f -> 60
                            durationSec > 600f -> 15
                            durationSec > 180f -> 5
                            pxPerSecond < 56f -> 2
                            else -> 1
                        }
                        val maxSec = ceil(durationSec + 1f).toInt()
                        var s = 0
                        while (s <= maxSec) {
                            val x = s * pxPerSecond
                            if (x > size.width) break
                            drawLine(
                                StoneGray.copy(alpha = 0.72f),
                                Offset(x, size.height - 13.dp.toPx()),
                                Offset(x, size.height),
                                1.2.dp.toPx()
                            )
                            val label = if (s >= 60) "${s / 60}m${if (s % 60 > 0) "${s % 60}s" else ""}" else "${s}s"
                            val measured = textMeasurer.measure(label, rulerLabelStyle)
                            drawText(
                                textLayoutResult = measured,
                                topLeft = Offset(x + 4.dp.toPx(), 2.dp.toPx())
                            )
                            for (sub in 1..3) {
                                val sx = x + pxPerSecond * stepSec * (sub / 4f)
                                if (sx <= size.width) {
                                    drawLine(
                                        PewterMuted.copy(alpha = 0.4f),
                                        Offset(sx, size.height - 6.dp.toPx()),
                                        Offset(sx, size.height),
                                        0.8.dp.toPx()
                                    )
                                }
                            }
                            s += stepSec
                        }
                    }

                    val needleX = (playheadMs / 1000f) * dpPerSecond
                    Box(
                        modifier = Modifier
                            .offset(x = (needleX - 6f).dp, y = 0.dp)
                            .size(14.dp, 12.dp)
                            .clip(RoundedCornerShape(bottomStart = 4.dp, bottomEnd = 4.dp))
                            .background(AlabasterInk)
                    )
                    Box(
                        modifier = Modifier
                            .offset(x = needleX.dp)
                            .width(2.dp)
                            .fillMaxHeight()
                            .background(AlabasterInk)
                    )
                }
            }
        }

        // 4. Unified Vertically Scrolling Layer Headers + Tracks
        if (orderedLayers.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(ObsidianCharcoal.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 24.dp)) {
                    Icon(Icons.Rounded.Layers, contentDescription = null, tint = PewterMuted, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.height(6.dp))
                    Text("Timeline Empty", style = MaterialTheme.typography.titleSmall, color = SilverChalk)
                    Spacer(Modifier.height(2.dp))
                    Text("Import an image or video, or open Add for shapes & text.", style = MaterialTheme.typography.bodySmall, color = StoneGray)
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = onImportClick,
                        colors = ButtonDefaults.buttonColors(containerColor = AlabasterInk, contentColor = ObsidianCharcoal),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("timeline_empty_import_button")
                    ) {
                        Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import Media", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold))
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(vScroll)
            ) {
                // Fixed Left Layer Headers (widened cleanly so name & keyframe count never truncate)
                Column(
                    modifier = Modifier
                        .width(headerWidth)
                        .background(ObsidianCharcoal)
                        .border(width = 0.5.dp, color = HairlineInk.copy(alpha = 0.5f))
                ) {
                    orderedLayers.forEach { layer ->
                        val isSel = layer.id == selectedLayerId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(rowHeight)
                                .background(if (isSel) ElevatedAsh else Color.Transparent)
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectLayer(layer.id)
                                }
                                .padding(start = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (layer.locked) {
                                        Icon(
                                            Icons.Rounded.Lock,
                                            contentDescription = "Locked",
                                            tint = StoneGray,
                                            modifier = Modifier.size(10.dp)
                                        )
                                        Spacer(Modifier.width(3.dp))
                                    }
                                    Text(
                                        layer.name,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Normal,
                                            fontSize = 11.sp
                                        ),
                                        color = if (isSel) AlabasterInk else SilverChalk,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    "${layer.type.label} · ${layer.keyframes.size}◆",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                    color = PewterMuted,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onToggleVisibility(layer.id)
                                },
                                modifier = Modifier.testTag("layer_vis_${layer.id}")
                            ) {
                                Icon(
                                    if (layer.visible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                                    contentDescription = "Toggle layer visibility",
                                    tint = if (layer.visible) StoneGray else PewterMuted.copy(alpha = 0.45f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        HorizontalDivider(color = HairlineInk.copy(alpha = 0.3f))
                    }
                }

                // Horizontally Scrolling Track Bars & Keyframe Diamonds
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(hScroll)
                ) {
                    Box(modifier = Modifier.width(totalWidthDp)) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            orderedLayers.forEach { layer ->
                                val isSel = layer.id == selectedLayerId
                                val startX = (layer.startMs / 1000f) * dpPerSecond
                                val barW = ((layer.durationMs / 1000f) * dpPerSecond).coerceAtLeast(32f)
                                val layerPeaks = if (showWaveforms && (layer.type == LayerType.AUDIO || layer.type == LayerType.VIDEO)) {
                                    layer.mediaUri?.let { waveforms[it] }
                                } else null
                                val hasWave = layerPeaks != null && layerPeaks.isNotEmpty()
                                val barHeightDp = if (hasWave) 36.dp else 32.dp
                                val barTopDp = if (hasWave) 6.dp else 8.dp
                                val playheadFraction = if (layer.durationMs > 0L) {
                                    ((playheadMs - layer.startMs).toFloat() / layer.durationMs.toFloat()).coerceIn(0f, 1f)
                                } else 0f

                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(rowHeight)
                                        .background(if (isSel) ElevatedAsh.copy(alpha = 0.32f) else Color.Transparent)
                                        .clickable { onSelectLayer(layer.id) }
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .offset(x = startX.dp, y = barTopDp)
                                            .width(barW.dp)
                                            .height(barHeightDp)
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(if (isSel) BrushedSlate else DarkroomSurface)
                                            .border(
                                                width = if (isSel) 1.2.dp else 0.8.dp,
                                                color = if (isSel) AlabasterInk.copy(alpha = 0.85f) else HairlineInk,
                                                shape = RoundedCornerShape(7.dp)
                                            )
                                    ) {
                                        if (hasWave && layerPeaks != null) {
                                            AudioWaveformOverlay(
                                                peaks = layerPeaks,
                                                playheadFraction = playheadFraction,
                                                isAudioOnly = layer.type == LayerType.AUDIO,
                                                isSelected = isSel,
                                                modifier = Modifier
                                                    .matchParentSize()
                                                    .padding(horizontal = 2.dp, vertical = 3.dp)
                                            )
                                        }
                                        Text(
                                            text = layer.name,
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                            color = if (isSel) AlabasterInk else StoneGray,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier
                                                .align(if (hasWave) Alignment.TopStart else Alignment.CenterStart)
                                                .padding(
                                                    horizontal = 6.dp,
                                                    vertical = if (hasWave) 2.dp else 0.dp
                                                )
                                                .then(
                                                    if (hasWave) {
                                                        Modifier
                                                            .clip(RoundedCornerShape(4.dp))
                                                            .background(ObsidianCharcoal.copy(alpha = 0.72f))
                                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                                    } else Modifier
                                                )
                                        )
                                    }

                                    layer.keyframes.forEach { kf ->
                                        val isActiveProp = kf.property == selectedProperty && isSel
                                        val isSelectedKf = kf.id == selectedKeyframeId
                                        val kfX = ((layer.startMs + kf.timeMs) / 1000f) * dpPerSecond
                                        Box(
                                            modifier = Modifier
                                                .offset(x = (kfX - 24f).dp, y = 0.dp)
                                                .size(48.dp)
                                                .pointerInput(kf.id, pxPerSecond) {
                                                    detectTapGestures(
                                                        onTap = {
                                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                            onSelectLayer(layer.id)
                                                            onSelectProperty(kf.property)
                                                            onSelectKeyframe(kf.id)
                                                            onSeek(layer.startMs + kf.timeMs)
                                                        },
                                                        onLongPress = {
                                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                            onDeleteKeyframe(layer.id, kf.id)
                                                        }
                                                    )
                                                }
                                                .pointerInput(kf.id, pxPerSecond) {
                                                    detectDragGestures { change, dragAmount ->
                                                        change.consume()
                                                        val dMs = ((dragAmount.x / pxPerSecond) * 1000f).toLong()
                                                        onMoveKeyframe(layer.id, kf.id, kf.timeMs + dMs)
                                                    }
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            DiamondGlyph(
                                                filled = isSelectedKf || isActiveProp,
                                                color = when {
                                                    isSelectedKf -> AlabasterInk
                                                    isActiveProp -> KeyframeIvory
                                                    else -> StoneGray.copy(alpha = 0.72f)
                                                },
                                                sizeDp = if (isSelectedKf) 12f else if (isActiveProp) 10f else 7f
                                            )
                                        }
                                    }
                                }
                                HorizontalDivider(color = HairlineInk.copy(alpha = 0.28f))
                            }
                        }

                        val needleX = (playheadMs / 1000f) * dpPerSecond
                        Box(modifier = Modifier.matchParentSize()) {
                            Box(
                                modifier = Modifier
                                    .offset(x = needleX.dp)
                                    .width(2.dp)
                                    .fillMaxHeight()
                                    .background(AlabasterInk)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiamondGlyph(filled: Boolean, color: Color, sizeDp: Float = 10f) {
    Canvas(modifier = Modifier.size(sizeDp.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.5f, 0f)
            lineTo(w, h * 0.5f)
            lineTo(w * 0.5f, h)
            lineTo(0f, h * 0.5f)
            close()
        }
        if (filled) {
            drawPath(path, color = color)
        } else {
            drawPath(path, color = color, style = Stroke(width = 1.6.dp.toPx()))
        }
    }
}

private fun formatPropVal(prop: AnimatableProperty, v: Float): String = when (prop) {
    AnimatableProperty.OPACITY -> "${(v * 100).toInt()}%"
    AnimatableProperty.ROTATION, AnimatableProperty.GRADIENT_ANGLE -> "${v.toInt()}°"
    AnimatableProperty.CORNER_RADIUS -> "${(v * 100).toInt()}%"
    AnimatableProperty.SCALE -> "${"%.2f".format(v)}x"
    else -> "%.2f".format(v)
}

@Composable
private fun AudioWaveformOverlay(
    peaks: FloatArray,
    playheadFraction: Float,
    isAudioOnly: Boolean,
    isSelected: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 4f || h <= 4f || peaks.isEmpty()) return@Canvas

        val centerY = h * 0.5f
        val maxHalfH = h * 0.46f

        // Subtle zero-crossing baseline for precise cut/caption alignment
        drawLine(
            color = HairlineInk.copy(alpha = 0.55f),
            start = Offset(0f, centerY),
            end = Offset(w, centerY),
            strokeWidth = 0.8.dp.toPx()
        )

        val barPitch = 3.2.dp.toPx().coerceAtLeast(2.5f)
        val barStroke = (barPitch * 0.58f).coerceAtLeast(1.4f)
        val barCount = (w / barPitch).toInt().coerceIn(8, 520)

        val activeAlpha = when {
            isAudioOnly && isSelected -> 0.92f
            isAudioOnly -> 0.78f
            isSelected -> 0.62f
            else -> 0.42f
        }
        val inactiveAlpha = activeAlpha * 0.52f
        val playedColor = AlabasterInk.copy(alpha = activeAlpha)
        val unplayedColor = SilverChalk.copy(alpha = inactiveAlpha)

        for (i in 0 until barCount) {
            val u = if (barCount > 1) i.toFloat() / (barCount - 1) else 0f
            val peakIdx = (u * (peaks.size - 1)).toInt().coerceIn(0, peaks.size - 1)
            val amp = peaks[peakIdx].coerceIn(0f, 1f)
            val halfBar = (amp * maxHalfH).coerceAtLeast(1.1.dp.toPx() * 0.5f)
            val x = u * w
            val barColor = if (u <= playheadFraction) playedColor else unplayedColor
            drawLine(
                color = barColor,
                start = Offset(x, centerY - halfBar),
                end = Offset(x, centerY + halfBar),
                strokeWidth = barStroke,
                cap = androidx.compose.ui.graphics.StrokeCap.Round
            )
        }
    }
}
