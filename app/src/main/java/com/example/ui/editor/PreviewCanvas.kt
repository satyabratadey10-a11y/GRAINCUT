package com.example.ui.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.engine.FrameRenderer
import com.example.model.KeyframeEngine
import com.example.model.LayerType
import com.example.model.VideoProject
import com.example.ui.theme.AlabasterInk
import com.example.ui.theme.HairlineInk
import kotlin.math.abs
import kotlin.math.min

/**
 * Interactive 60fps composition preview canvas supporting touch pan/pinch/rotate gestures
 * directly on the selected layer (with automatic keyframe insertion if that property is animated!)
 * and crisp haptic snap feedback.
 */
@Composable
fun PreviewCanvas(
    project: VideoProject,
    playheadMs: Long,
    selectedLayerId: String?,
    bitmapCache: Map<String, Bitmap>,
    onTouchTransform: (layerId: String, dxNorm: Float, dyNorm: Float, scale: Float, rotDeg: Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .aspectRatio(project.aspectRatio.ratio)
                .fillMaxHeight()
                .clip(RoundedCornerShape(14.dp))
                .border(1.dp, HairlineInk, RoundedCornerShape(14.dp))
                .testTag("editor_preview_canvas")
                .pointerInput(selectedLayerId, project.layers) {
                    detectTransformGestures { _, pan, zoom, rotation ->
                        val targetId = selectedLayerId ?: return@detectTransformGestures
                        val w = size.width.coerceAtLeast(1).toFloat()
                        val h = size.height.coerceAtLeast(1).toFloat()
                        val dx = (pan.x / (w * 0.5f))
                        val dy = (pan.y / (h * 0.5f))
                        if (abs(pan.x) > 0.2f || abs(pan.y) > 0.2f || abs(zoom - 1f) > 0.002f || abs(rotation) > 0.2f) {
                            onTouchTransform(targetId, dx, dy, zoom, rotation)
                        }
                        if (abs(rotation) > 6f || abs(zoom - 1f) > 0.08f) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawIntoCanvas { composeCanvas ->
                    FrameRenderer.renderProjectFrame(
                        canvas = composeCanvas.nativeCanvas,
                        width = size.width,
                        height = size.height,
                        project = project,
                        timeMs = playheadMs,
                        bitmapLookup = { layer -> bitmapCache[layer.id] }
                    )
                }

                // Draw crisp selection reticle & anchor handles on selected active layer
                val selLayer = project.layers.find { it.id == selectedLayerId }
                if (selLayer != null && KeyframeEngine.isLayerActiveAt(selLayer, playheadMs) && selLayer.type != LayerType.AUDIO) {
                    val eval = KeyframeEngine.evaluateLayerAt(selLayer, playheadMs)
                    val cx = size.width * 0.5f + eval.positionX * size.width * 0.5f
                    val cy = size.height * 0.5f + eval.positionY * size.height * 0.5f
                    val base = min(size.width, size.height)
                    val boxW = if (selLayer.type == LayerType.SHAPE) base * selLayer.shape.widthRatio * eval.scale else base * 0.52f * eval.scale
                    val boxH = if (selLayer.type == LayerType.SHAPE) base * selLayer.shape.heightRatio * eval.scale else base * 0.26f * eval.scale

                    drawRect(
                        color = AlabasterInk.copy(alpha = 0.72f),
                        topLeft = Offset(cx - boxW * 0.5f, cy - boxH * 0.5f),
                        size = Size(boxW, boxH),
                        style = Stroke(
                            width = 1.4.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
                        )
                    )
                    // Corner diamond handles
                    val corners = listOf(
                        Offset(cx - boxW * 0.5f, cy - boxH * 0.5f),
                        Offset(cx + boxW * 0.5f, cy - boxH * 0.5f),
                        Offset(cx - boxW * 0.5f, cy + boxH * 0.5f),
                        Offset(cx + boxW * 0.5f, cy + boxH * 0.5f)
                    )
                    corners.forEach { pt ->
                        drawCircle(color = AlabasterInk, radius = 4.dp.toPx(), center = pt)
                    }
                    // Center anchor crosshair
                    drawLine(
                        color = Color.White.copy(alpha = 0.65f),
                        start = Offset(cx - 7.dp.toPx(), cy),
                        end = Offset(cx + 7.dp.toPx(), cy),
                        strokeWidth = 1.dp.toPx()
                    )
                    drawLine(
                        color = Color.White.copy(alpha = 0.65f),
                        start = Offset(cx, cy - 7.dp.toPx()),
                        end = Offset(cx, cy + 7.dp.toPx()),
                        strokeWidth = 1.dp.toPx()
                    )
                }
            }
        }
    }
}
