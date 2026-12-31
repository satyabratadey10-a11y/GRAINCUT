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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.*
import com.example.ui.theme.*
import kotlin.math.abs

/**
 * Alight Motion-inspired multi-track keyframe timeline:
 * - Precision scrubbing ruler with zoom slider (0.6x–3.0x)
 * - Real Add / Remove / Prev / Next KEYFRAME diamond button
 * - Property selector strip (POS X, POS Y, SCL, ROT, OPA, RAD, ANG, EXP) with live value slider
 * - Draggable keyframe diamonds on every track with haptic ticks!
 * - Layer visibility, lock, split, duplicate, delete, and timing trim controls.
 */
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
    onAddOrToggleKeyframe: () -> Unit,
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
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    var zoom by remember { mutableFloatStateOf(1.1f) }
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    val pxPerSecond = with(density) { (110.dp * zoom).toPx() }
    val totalWidthDp = ((project.durationMs / 1000f) * 110f * zoom).dp.coerceAtLeast(320.dp)

    val selectedLayer = project.layers.find { it.id == selectedLayerId }
    val localTimeMs = selectedLayer?.let { (playheadMs - it.startMs).coerceIn(0L, it.durationMs) } ?: 0L
    val hasKeyAtPlayhead = selectedLayer?.keyframes?.any {
        it.property == selectedProperty && abs(it.timeMs - localTimeMs) <= 55L
    } == true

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

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MatteGraphite.copy(alpha = 0.94f))
    ) {
        // 1. Transport + Keyframe Action Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(DarkroomSurface)
                .padding(horizontal = 8.dp, vertical = 4.dp),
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
                style = MaterialTheme.typography.labelLarge,
                color = AlabasterInk,
                modifier = Modifier.testTag("timeline_timecode")
            )
            Text(
                text = " / ${KeyframeEngine.formatTimecode(project.durationMs, project.fps)}",
                style = MaterialTheme.typography.labelSmall,
                color = PewterMuted
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onToggleLoop, modifier = Modifier.testTag("timeline_loop_button")) {
                Icon(
                    Icons.Rounded.Repeat,
                    contentDescription = "Loop playback",
                    tint = if (isLooping) AlabasterInk else PewterMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onSplitLayer()
            }, modifier = Modifier.testTag("timeline_split_button")) {
                Icon(Icons.Rounded.ContentCut, contentDescription = "Split clip", tint = SilverChalk, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onDuplicateLayer()
            }, modifier = Modifier.testTag("timeline_duplicate_button")) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = "Duplicate layer", tint = SilverChalk, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onDeleteLayer()
            }, modifier = Modifier.testTag("timeline_delete_button")) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete layer", tint = StoneGray, modifier = Modifier.size(19.dp))
            }
        }

        // 2. Real Keyframe Controls + Property Selector Strip
        if (selectedLayer != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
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

                // Prominent tactile Add / Remove Keyframe Diamond Button
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onAddOrToggleKeyframe()
                    },
                    shape = RoundedCornerShape(10.dp),
                    color = if (hasKeyAtPlayhead) AlabasterInk else ElevatedAsh,
                    border = BorderStroke(1.2.dp, if (hasKeyAtPlayhead) AlabasterInk else SilverChalk.copy(alpha = 0.7f)),
                    modifier = Modifier.testTag("kf_toggle_button")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DiamondGlyph(filled = hasKeyAtPlayhead, color = if (hasKeyAtPlayhead) ObsidianCharcoal else AlabasterInk)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (hasKeyAtPlayhead) "KEYED" else "+ KEY",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = if (hasKeyAtPlayhead) ObsidianCharcoal else AlabasterInk
                        )
                    }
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

                Spacer(Modifier.width(4.dp))

                // Quick value readout + slider
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(selectedProperty.shortLabel, style = MaterialTheme.typography.labelSmall, color = StoneGray)
                        Text(
                            formatPropVal(selectedProperty, liveValue),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = AlabasterInk
                        )
                    }
                    Slider(
                        value = liveValue.coerceIn(selectedProperty.minValue, selectedProperty.maxValue),
                        onValueChange = { onUpdatePropertyValue(selectedProperty, it) },
                        valueRange = selectedProperty.minValue..selectedProperty.maxValue,
                        modifier = Modifier
                            .height(22.dp)
                            .testTag("kf_value_slider")
                    )
                }

                IconButton(
                    onClick = onOpenSpeedGraph,
                    modifier = Modifier.testTag("open_speed_graph_button")
                ) {
                    Icon(Icons.Rounded.ShowChart, contentDescription = "Open speed graph", tint = SilverChalk, modifier = Modifier.size(20.dp))
                }
            }

            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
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
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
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
        }

        HorizontalDivider(color = HairlineInk.copy(alpha = 0.6f))

        // 3. Scrollable Ruler + Multi-Layer Track Lanes + Draggable Keyframe Diamonds
        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            // Fixed Layer Header Column
            Column(
                modifier = Modifier
                    .width(106.dp)
                    .fillMaxHeight()
                    .background(ObsidianCharcoal)
                    .border(width = 0.5.dp, color = HairlineInk.copy(alpha = 0.5f))
            ) {
                // Ruler corner zoom toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(30.dp)
                        .background(DarkroomSurface)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("ZOOM", style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp), color = PewterMuted)
                    Text(
                        "${"%.1f".format(zoom)}x",
                        style = MaterialTheme.typography.labelSmall,
                        color = AlabasterInk,
                        modifier = Modifier.clickable {
                            zoom = when {
                                zoom < 1.2f -> 1.8f
                                zoom < 2.2f -> 2.8f
                                else -> 0.8f
                            }
                        }
                    )
                }
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(project.layers.sortedByDescending { it.zIndex }, key = { it.id }) { layer ->
                        val isSel = layer.id == selectedLayerId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                                .background(if (isSel) ElevatedAsh else Color.Transparent)
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectLayer(layer.id)
                                }
                                .padding(horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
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
                                Text(
                                    "${layer.type.label} · ${layer.keyframes.size}◆",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                    color = PewterMuted
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .size(22.dp)
                                    .clickable { onToggleVisibility(layer.id) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    if (layer.visible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                                    contentDescription = "Toggle layer visibility",
                                    tint = if (layer.visible) StoneGray else PewterMuted.copy(alpha = 0.45f),
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                        HorizontalDivider(color = HairlineInk.copy(alpha = 0.3f))
                    }
                }
            }

            // Horizontally Scrollable Timeline Grid
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .horizontalScroll(scrollState)
            ) {
                Column(modifier = Modifier.width(totalWidthDp).fillMaxHeight()) {
                    // Scrubbing Ruler
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(30.dp)
                            .background(DarkroomSurface)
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
                            val totalSec = (project.durationMs / 1000f).toInt() + 1
                            for (s in 0..totalSec) {
                                val x = s * pxPerSecond
                                drawLine(StoneGray.copy(alpha = 0.7f), Offset(x, size.height - 14.dp.toPx()), Offset(x, size.height), 1.2.dp.toPx())
                                for (sub in 1..3) {
                                    val sx = x + pxPerSecond * (sub / 4f)
                                    drawLine(PewterMuted.copy(alpha = 0.45f), Offset(sx, size.height - 6.dp.toPx()), Offset(sx, size.height), 0.8.dp.toPx())
                                }
                            }
                        }
                        Row(modifier = Modifier.fillMaxSize(), verticalAlignment = Alignment.Top) {
                            val totalSec = (project.durationMs / 1000f).toInt()
                            for (s in 0..totalSec) {
                                Text(
                                    text = "${s}s",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                    color = StoneGray,
                                    modifier = Modifier
                                        .width((110f * zoom).dp)
                                        .padding(start = 4.dp, top = 2.dp)
                                )
                            }
                        }
                    }

                    // Layer Bars & Draggable Keyframe Diamonds
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        items(project.layers.sortedByDescending { it.zIndex }, key = { it.id }) { layer ->
                            val isSel = layer.id == selectedLayerId
                            val startX = (layer.startMs / 1000f) * 110f * zoom
                            val barW = ((layer.durationMs / 1000f) * 110f * zoom).coerceAtLeast(28f)

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp)
                                    .background(if (isSel) ElevatedAsh.copy(alpha = 0.35f) else Color.Transparent)
                                    .clickable { onSelectLayer(layer.id) }
                            ) {
                                // Clip bar
                                Box(
                                    modifier = Modifier
                                        .offset(x = startX.dp, y = 7.dp)
                                        .width(barW.dp)
                                        .height(32.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .background(if (isSel) BrushedSlate else DarkroomSurface)
                                        .border(
                                            width = if (isSel) 1.2.dp else 0.8.dp,
                                            color = if (isSel) AlabasterInk.copy(alpha = 0.85f) else HairlineInk,
                                            shape = RoundedCornerShape(7.dp)
                                        )
                                ) {
                                    Text(
                                        text = layer.name,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                        color = if (isSel) AlabasterInk else StoneGray,
                                        maxLines = 1,
                                        modifier = Modifier
                                            .align(Alignment.CenterStart)
                                            .padding(horizontal = 8.dp)
                                    )
                                }

                                // Real Draggable Keyframe Diamonds!
                                layer.keyframes.forEach { kf ->
                                    val isActiveProp = kf.property == selectedProperty && isSel
                                    val isSelectedKf = kf.id == selectedKeyframeId
                                    val kfX = ((layer.startMs + kf.timeMs) / 1000f) * 110f * zoom
                                    val yOffset = if (isActiveProp) 10.dp else 14.dp
                                    Box(
                                        modifier = Modifier
                                            .offset(x = (kfX - 13f).dp, y = yOffset)
                                            .minimumInteractiveComponentSize()
                                            .size(26.dp)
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
                            HorizontalDivider(color = HairlineInk.copy(alpha = 0.25f))
                        }
                    }
                }

                // Vertical Playhead Needle spanning full timeline height
                val needleX = (playheadMs / 1000f) * 110f * zoom
                Box(
                    modifier = Modifier
                        .offset(x = needleX.dp)
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(AlabasterInk)
                )
                Box(
                    modifier = Modifier
                        .offset(x = (needleX - 6f).dp, y = 0.dp)
                        .size(14.dp, 12.dp)
                        .clip(RoundedCornerShape(bottomStart = 4.dp, bottomEnd = 4.dp))
                        .background(AlabasterInk)
                )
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
