package com.example.ui.editor

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.*
import com.example.ui.theme.*
import kotlin.math.hypot

/**
 * Interactive Cubic Bezier Speed Graph editor with draggable tangent handles (supports overshoot),
 * live animated curve preview bead, easing mode pills, presets, and copy/paste curves.
 */
@Composable
fun SpeedGraphPanel(
    project: VideoProject,
    selectedLayerId: String?,
    selectedProperty: AnimatableProperty,
    selectedKeyframeId: String?,
    copiedCurve: BezierCurve?,
    onSelectKeyframe: (String) -> Unit,
    onUpdateEasing: (layerId: String, kfId: String, EasingType, BezierCurve?) -> Unit,
    onCopyCurve: (BezierCurve) -> Unit,
    onAddQuickKeyframe: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val layer = project.layers.find { it.id == selectedLayerId }
    val propKeys = remember(layer, selectedProperty) {
        layer?.keyframes?.filter { it.property == selectedProperty }?.sortedBy { it.timeMs } ?: emptyList()
    }
    val activeKf = propKeys.find { it.id == selectedKeyframeId } ?: propKeys.firstOrNull()

    val infiniteTransition = rememberInfiniteTransition(label = "speed_ball")
    val animT by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "t"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MatteGraphite.copy(alpha = 0.96f))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (layer == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 24.dp)) {
                    Text("No Layer Selected", style = MaterialTheme.typography.titleMedium, color = SilverChalk)
                    Spacer(Modifier.height(6.dp))
                    Text("Add or select a layer on the Timeline to edit animation curves.", style = MaterialTheme.typography.bodyMedium, color = StoneGray)
                }
            }
            return
        }
        if (activeKf == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 24.dp)) {
                    Text("No keyframes on ${selectedProperty.label}", style = MaterialTheme.typography.titleMedium, color = SilverChalk)
                    Spacer(Modifier.height(6.dp))
                    Text("Add a keyframe at the playhead to sculpt easing velocity.", style = MaterialTheme.typography.bodyMedium, color = StoneGray)
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onAddQuickKeyframe,
                        colors = ButtonDefaults.buttonColors(containerColor = AlabasterInk, contentColor = ObsidianCharcoal),
                        modifier = Modifier.minimumInteractiveComponentSize().testTag("speed_add_keyframe_button")
                    ) {
                        Text("+ Add Keyframe")
                    }
                }
            }
            return
        }

        // Header & Segment Selector
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "${layer.name} · ${selectedProperty.shortLabel} · ${activeKf.easing.label}",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = AlabasterInk,
                    maxLines = 1
                )
                Text(
                    "cubic-bezier(${"%.2f".format(activeKf.curve.x1)}, ${"%.2f".format(activeKf.curve.y1)}, ${"%.2f".format(activeKf.curve.x2)}, ${"%.2f".format(activeKf.curve.y2)})",
                    style = MaterialTheme.typography.labelSmall,
                    color = StoneGray,
                    maxLines = 1
                )
            }
            Row {
                IconButton(onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onCopyCurve(activeKf.curve)
                }) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy curve", tint = SilverChalk, modifier = Modifier.size(18.dp))
                }
                IconButton(
                    enabled = copiedCurve != null,
                    onClick = {
                        copiedCurve?.let {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onUpdateEasing(layer.id, activeKf.id, EasingType.BEZIER, it)
                        }
                    }
                ) {
                    Icon(
                        Icons.Rounded.ContentPaste,
                        contentDescription = "Paste curve",
                        tint = if (copiedCurve != null) AlabasterInk else PewterMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Main Interactive Bezier Graph Canvas
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            var draggingHandle by remember { mutableIntStateOf(0) } // 1 = P1, 2 = P2
            val currentCurve by rememberUpdatedState(activeKf.curve)
            val currentLayerId by rememberUpdatedState(layer.id)
            val currentKfId by rememberUpdatedState(activeKf.id)

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(14.dp))
                    .background(ObsidianCharcoal)
                    .border(1.dp, HairlineInk, RoundedCornerShape(14.dp))
                    .testTag("speed_graph_canvas")
                    .pointerInput(activeKf.id) {
                        detectDragGestures(
                            onDragStart = { start ->
                                val padX = size.width * 0.12f
                                val padY = size.height * 0.22f
                                val gw = size.width - padX * 2f
                                val gh = size.height - padY * 2f
                                fun toScreen(x: Float, y: Float) = Offset(padX + x * gw, padY + (1f - y) * gh)
                                val p1 = toScreen(currentCurve.x1, currentCurve.y1)
                                val p2 = toScreen(currentCurve.x2, currentCurve.y2)
                                val d1 = hypot(start.x - p1.x, start.y - p1.y)
                                val d2 = hypot(start.x - p2.x, start.y - p2.y)
                                draggingHandle = if (d1 <= d2) 1 else 2
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            },
                            onDragEnd = { draggingHandle = 0 },
                            onDragCancel = { draggingHandle = 0 },
                            onDrag = { change, _ ->
                                change.consume()
                                val padX = size.width * 0.12f
                                val padY = size.height * 0.22f
                                val gw = (size.width - padX * 2f).coerceAtLeast(1f)
                                val gh = (size.height - padY * 2f).coerceAtLeast(1f)
                                val nx = ((change.position.x - padX) / gw).coerceIn(0f, 1f)
                                val ny = (1f - (change.position.y - padY) / gh).coerceIn(-0.45f, 1.55f)
                                val updated = if (draggingHandle == 1) {
                                    currentCurve.copy(x1 = nx, y1 = ny)
                                } else {
                                    currentCurve.copy(x2 = nx, y2 = ny)
                                }
                                onUpdateEasing(currentLayerId, currentKfId, EasingType.BEZIER, updated)
                            }
                        )
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val padX = size.width * 0.12f
                    val padY = size.height * 0.22f
                    val gw = size.width - padX * 2f
                    val gh = size.height - padY * 2f

                    fun pt(x: Float, y: Float) = Offset(padX + x * gw, padY + (1f - y) * gh)

                    // Subtle grid inside [0..1] box (leaves headroom for overshoot curves)
                    for (i in 0..4) {
                        val f = i / 4f
                        val c = if (i == 0 || i == 4) HairlineInk else HairlineInk.copy(alpha = 0.35f)
                        drawLine(c, pt(f, 0f), pt(f, 1f), strokeWidth = 1.dp.toPx())
                        drawLine(c, pt(0f, f), pt(1f, f), strokeWidth = 1.dp.toPx())
                    }

                    // Diagonal linear reference line
                    drawLine(
                        color = PewterMuted.copy(alpha = 0.45f),
                        start = pt(0f, 0f),
                        end = pt(1f, 1f),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
                    )

                    val p0 = pt(0f, 0f)
                    val p3 = pt(1f, 1f)
                    val p1 = pt(activeKf.curve.x1, activeKf.curve.y1)
                    val p2 = pt(activeKf.curve.x2, activeKf.curve.y2)

                    // Evaluated curve path (supports all EasingTypes!)
                    val curvePath = Path()
                    val steps = 48
                    for (i in 0..steps) {
                        val t = i.toFloat() / steps
                        val v = KeyframeEngine.applyEasing(t, activeKf.easing, activeKf.curve)
                        val o = pt(t, v)
                        if (i == 0) curvePath.moveTo(o.x, o.y) else curvePath.lineTo(o.x, o.y)
                    }
                    drawPath(
                        curvePath,
                        color = AlabasterInk,
                        style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                    )

                    // Tangent handles for Bezier mode
                    if (activeKf.easing == EasingType.BEZIER) {
                        drawLine(StoneGray.copy(alpha = 0.85f), p0, p1, strokeWidth = 1.4.dp.toPx())
                        drawLine(StoneGray.copy(alpha = 0.85f), p3, p2, strokeWidth = 1.4.dp.toPx())
                        drawCircle(ObsidianCharcoal, radius = 9.dp.toPx(), center = p1)
                        drawCircle(AlabasterInk, radius = 6.5.dp.toPx(), center = p1, style = Stroke(width = 2.dp.toPx()))
                        drawCircle(ObsidianCharcoal, radius = 9.dp.toPx(), center = p2)
                        drawCircle(SilverChalk, radius = 6.5.dp.toPx(), center = p2)
                    }

                    // Endpoints
                    drawCircle(AlabasterInk, radius = 4.5.dp.toPx(), center = p0)
                    drawCircle(AlabasterInk, radius = 4.5.dp.toPx(), center = p3)

                    // Live animated preview bead following the easing curve
                    val easedV = KeyframeEngine.applyEasing(animT, activeKf.easing, activeKf.curve)
                    val ball = pt(animT, easedV)
                    drawCircle(AlabasterInk.copy(alpha = 0.25f), radius = 10.dp.toPx(), center = ball)
                    drawCircle(AlabasterInk, radius = 4.5.dp.toPx(), center = ball)
                }
            }

            // Vertical preview motion track showing real easing acceleration
            Box(
                modifier = Modifier
                    .width(42.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ObsidianCharcoal)
                    .border(1.dp, HairlineInk, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize().padding(vertical = 18.dp)) {
                    val v = KeyframeEngine.applyEasing(animT, activeKf.easing, activeKf.curve)
                    drawLine(
                        HairlineInk,
                        Offset(size.width * 0.5f, 0f),
                        Offset(size.width * 0.5f, size.height),
                        strokeWidth = 2.dp.toPx()
                    )
                    val cy = (1f - v) * size.height
                    drawCircle(AlabasterInk, radius = 8.dp.toPx(), center = Offset(size.width * 0.5f, cy))
                }
            }
        }

        // Keyframe selector chips if multiple keyframes exist on property
        if (propKeys.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(propKeys.size) { idx ->
                    val kf = propKeys[idx]
                    val sel = kf.id == activeKf.id
                    Surface(
                        onClick = { onSelectKeyframe(kf.id) },
                        shape = RoundedCornerShape(7.dp),
                        color = if (sel) AlabasterInk else ElevatedAsh,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text(
                            "K${idx + 1} · ${KeyframeEngine.formatTimecode(kf.timeMs, project.fps)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (sel) ObsidianCharcoal else SilverChalk,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        // Curve Presets Row
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(KeyframeEngine.curvePresets) { (name, preset) ->
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onUpdateEasing(layer.id, activeKf.id, EasingType.BEZIER, preset)
                    },
                    shape = RoundedCornerShape(8.dp),
                    color = DarkroomSurface,
                    border = BorderStroke(1.dp, HairlineInk),
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        name,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = SilverChalk,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
            items(listOf(EasingType.SPRING, EasingType.HOLD, EasingType.EASE_IN_OUT)) { type ->
                val sel = activeKf.easing == type
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onUpdateEasing(layer.id, activeKf.id, type, null)
                    },
                    shape = RoundedCornerShape(8.dp),
                    color = if (sel) AlabasterInk else DarkroomSurface,
                    border = BorderStroke(1.dp, if (sel) AlabasterInk else HairlineInk),
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Text(
                        type.label,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        color = if (sel) ObsidianCharcoal else StoneGray,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}
