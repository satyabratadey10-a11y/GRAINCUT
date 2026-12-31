package com.example.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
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

/**
 * Fully interactive Node-Based Effects Workspace:
 * - Drag nodes freely on a textured dot-grid canvas
 * - Tap output port -> input port to wire or unwire live Bezier cables
 * - Add/Delete/Bypass real post-process effect nodes that immediately alter PreviewCanvas & MP4 Export!
 */
@Composable
fun NodeWorkspacePanel(
    project: VideoProject,
    selectedNodeId: String?,
    onSelectNode: (String) -> Unit,
    onAddNode: (NodeType) -> Unit,
    onMoveNode: (String, Float, Float) -> Unit,
    onUpdateParam: (String, Float) -> Unit,
    onToggleBypass: (String) -> Unit,
    onDeleteNode: (String) -> Unit,
    onToggleConnect: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scrollX = rememberScrollState()
    var pendingFromId by remember { mutableStateOf<String?>(null) }
    val selectedNode = project.nodes.find { it.id == selectedNodeId }

    val nodeW = 132.dp
    val nodeH = 68.dp
    val nodeWPx = with(density) { nodeW.toPx() }
    val nodeHPx = with(density) { nodeH.toPx() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MatteGraphite.copy(alpha = 0.96f))
    ) {
        // Add Node Strip
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .background(DarkroomSurface)
        ) {
            items(NodeType.entries.filter { it.hasInput && it.hasOutput }) { type ->
                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onAddNode(type)
                    },
                    shape = RoundedCornerShape(8.dp),
                    color = ElevatedAsh,
                    border = BorderStroke(1.dp, HairlineInk),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("add_node_${type.name.lowercase()}")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = SilverChalk, modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(3.dp))
                        Text(type.label, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp), color = AlabasterInk)
                    }
                }
            }
        }

        // Draggable Dot-Grid Node Canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .horizontalScroll(scrollX)
                .background(ObsidianCharcoal)
                .testTag("node_graph_canvas")
        ) {
            Box(modifier = Modifier.width(780.dp).fillMaxHeight()) {
                // Dot Grid + Live Bezier Wire Connections
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val step = 24.dp.toPx()
                    var gx = step
                    while (gx < size.width) {
                        var gy = step
                        while (gy < size.height) {
                            drawCircle(HairlineInk.copy(alpha = 0.38f), radius = 1.1.dp.toPx(), center = Offset(gx, gy))
                            gy += step
                        }
                        gx += step
                    }

                    project.nodeConnections.forEach { conn ->
                        val src = project.nodes.find { it.id == conn.fromNodeId } ?: return@forEach
                        val dst = project.nodes.find { it.id == conn.toNodeId } ?: return@forEach
                        val start = Offset(with(density) { src.x.dp.toPx() } + nodeWPx, with(density) { src.y.dp.toPx() } + nodeHPx * 0.5f)
                        val end = Offset(with(density) { dst.x.dp.toPx() }, with(density) { dst.y.dp.toPx() } + nodeHPx * 0.5f)
                        val dx = ((end.x - start.x).coerceAtLeast(48f)) * 0.45f
                        val path = Path().apply {
                            moveTo(start.x, start.y)
                            cubicTo(start.x + dx, start.y, end.x - dx, end.y, end.x, end.y)
                        }
                        val dimmed = src.bypassed || dst.bypassed
                        drawPath(
                            path = path,
                            color = if (dimmed) PewterMuted.copy(alpha = 0.45f) else NodeWireSilver,
                            style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }

                // Interactive Draggable Nodes
                project.nodes.forEach { node ->
                    val isSel = node.id == selectedNodeId
                    val isPendingSource = node.id == pendingFromId
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (node.bypassed) CarbonShadow else DarkroomSurface,
                        border = BorderStroke(
                            width = if (isSel || isPendingSource) 1.6.dp else 1.dp,
                            color = when {
                                isPendingSource -> AlabasterInk
                                isSel -> SilverChalk
                                else -> HairlineInk
                            }
                        ),
                        modifier = Modifier
                            .offset(x = node.x.dp, y = node.y.dp)
                            .width(nodeW)
                            .height(nodeH)
                            .pointerInput(node.id) {
                                detectDragGestures(
                                    onDragStart = {
                                        onSelectNode(node.id)
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        onMoveNode(node.id, with(density) { dragAmount.x.toDp().value }, with(density) { dragAmount.y.toDp().value })
                                    }
                                )
                            }
                            .clickable {
                                onSelectNode(node.id)
                                val src = pendingFromId
                                if (src != null && src != node.id && node.type.hasInput) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onToggleConnect(src, node.id)
                                    pendingFromId = null
                                }
                            }
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    node.type.category.uppercase(),
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp, letterSpacing = 1.sp),
                                    color = PewterMuted
                                )
                                if (node.bypassed) {
                                    Text("BYPASS", style = MaterialTheme.typography.labelSmall.copy(fontSize = 8.sp), color = DangerCharcoal)
                                } else {
                                    Text("${(node.paramValue * 100).toInt()}%", style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp), color = StoneGray)
                                }
                            }
                            Text(
                                node.title,
                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                                color = if (node.bypassed) PewterMuted else AlabasterInk,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            // Thin visual amount meter
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(ObsidianCharcoal)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(node.paramValue.coerceIn(0f, 1f))
                                        .fillMaxHeight()
                                        .background(if (node.bypassed) PewterMuted else AlabasterInk)
                                )
                            }
                        }
                    }

                    // Input port (Left)
                    if (node.type.hasInput) {
                        Box(
                            modifier = Modifier
                                .offset(x = (node.x - 8f).dp, y = (node.y + 26f).dp)
                                .minimumInteractiveComponentSize()
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(ElevatedAsh)
                                .border(1.5.dp, if (pendingFromId != null && pendingFromId != node.id) AlabasterInk else StoneGray, CircleShape)
                                .clickable {
                                    val src = pendingFromId
                                    if (src != null && src != node.id) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onToggleConnect(src, node.id)
                                        pendingFromId = null
                                    }
                                }
                        )
                    }

                    // Output port (Right) — tap to start wiring!
                    if (node.type.hasOutput) {
                        Box(
                            modifier = Modifier
                                .offset(x = (node.x + 124f).dp, y = (node.y + 26f).dp)
                                .minimumInteractiveComponentSize()
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(if (isPendingSource) AlabasterInk else ElevatedAsh)
                                .border(1.5.dp, AlabasterInk, CircleShape)
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    pendingFromId = if (pendingFromId == node.id) null else node.id
                                }
                        )
                    }
                }
            }
        }

        // Selected Node Inspector Footer
        if (selectedNode != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DarkroomSurface)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            if (pendingFromId != null) "Tap target input port to wire/unwire" else "${selectedNode.title} · ${selectedNode.type.defaultParamLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (pendingFromId != null) AlabasterInk else StoneGray
                        )
                        Text("${(selectedNode.paramValue * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, color = AlabasterInk)
                    }
                    Slider(
                        value = selectedNode.paramValue,
                        onValueChange = { onUpdateParam(selectedNode.id, it) },
                        modifier = Modifier.height(24.dp)
                    )
                }
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = { onToggleBypass(selectedNode.id) }) {
                    Icon(
                        if (selectedNode.bypassed) Icons.Rounded.PowerOff else Icons.Rounded.PowerSettingsNew,
                        contentDescription = "Toggle node bypass",
                        tint = if (selectedNode.bypassed) PewterMuted else AlabasterInk
                    )
                }
                if (selectedNode.type != NodeType.MEDIA_INPUT && selectedNode.type != NodeType.OUTPUT) {
                    IconButton(onClick = { onDeleteNode(selectedNode.id) }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete node", tint = StoneGray)
                    }
                }
            }
        }
    }
}
