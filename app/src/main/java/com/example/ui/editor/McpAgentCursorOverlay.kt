package com.example.ui.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.McpAgentCursorState
import com.example.ui.theme.AlabasterInk
import com.example.ui.theme.HairlineInk
import com.example.ui.theme.ObsidianCharcoal
import com.example.ui.theme.StoneGray
import kotlin.math.roundToInt

/**
 * Non-interactive floating AI Agent cursor overlay that glides across the app in real time
 * whenever an external MCP client performs an add/edit action.
 * Uses textured silver-alabaster luminous halo, spring physics, click ripple rings,
 * and a frosted action pill — never intercepts the user's touch input.
 */
@Composable
fun McpAgentCursorOverlay(
    cursor: McpAgentCursorState,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current

    // Smooth spring-driven glide to each MCP action coordinate
    val animX by animateFloatAsState(
        targetValue = cursor.targetNormX.coerceIn(0.06f, 0.94f),
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 240f),
        label = "mcp_cursor_x"
    )
    val animY by animateFloatAsState(
        targetValue = cursor.targetNormY.coerceIn(0.06f, 0.92f),
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 240f),
        label = "mcp_cursor_y"
    )
    val cursorScale by animateFloatAsState(
        targetValue = if (cursor.isClicking) 0.84f else 1.0f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 620f),
        label = "mcp_cursor_scale"
    )

    // Expanding luminous ripple ring fired on every MCP tool call
    val rippleProgress = remember { Animatable(1f) }
    LaunchedEffect(cursor.pulseSeq) {
        if (cursor.pulseSeq > 0) {
            rippleProgress.snapTo(0f)
            rippleProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 720, easing = FastOutSlowInEasing)
            )
        }
    }

    // Gentle living aura breath while the cursor is visible
    val breathTransition = rememberInfiniteTransition(label = "mcp_glow_breath")
    val glowPulse by breathTransition.animateFloat(
        initialValue = 0.78f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(1050, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "glow_pulse"
    )

    AnimatedVisibility(
        visible = cursor.visible,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(420)),
        modifier = modifier.fillMaxSize()
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val containerW = constraints.maxWidth.toFloat()
            val containerH = constraints.maxHeight.toFloat()
            val tipX = containerW * animX
            val tipY = containerH * animY

            // Canvas layer: soft ambient glow halo + expanding click ripples + precision pointer
            Canvas(modifier = Modifier.fillMaxSize()) {
                val tip = Offset(tipX, tipY)
                val baseGlowR = 44.dp.toPx() * glowPulse

                // Outer luminous radial aura (warm silver-alabaster monochrome glow)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            AlabasterInk.copy(alpha = 0.34f),
                            Color(0xFFD8D7D0).copy(alpha = 0.14f),
                            Color.Transparent
                        ),
                        center = tip,
                        radius = baseGlowR
                    ),
                    radius = baseGlowR,
                    center = tip
                )

                // Expanding shockwave ripple ring triggered per MCP call
                val rp = rippleProgress.value
                if (rp < 0.99f) {
                    val ringRadius = (10.dp.toPx() + rp * 54.dp.toPx())
                    val ringAlpha = (1f - rp) * 0.85f
                    drawCircle(
                        color = AlabasterInk.copy(alpha = ringAlpha),
                        radius = ringRadius,
                        center = tip,
                        style = Stroke(width = (2.6f * (1f - rp * 0.6f)).dp.toPx())
                    )
                    // Secondary inner halo ring
                    val innerR = (4.dp.toPx() + rp * 30.dp.toPx())
                    drawCircle(
                        color = Color.White.copy(alpha = ringAlpha * 0.55f),
                        radius = innerR,
                        center = tip,
                        style = Stroke(width = 1.2.dp.toPx())
                    )
                }

                // Precision tip flare dot
                drawCircle(
                    color = Color.White,
                    radius = 3.2.dp.toPx(),
                    center = tip
                )

                // Chamfered sleek vector cursor arrow anchored directly at (tipX, tipY)
                val s = 22.dp.toPx() * cursorScale
                val pointerPath = Path().apply {
                    moveTo(tipX, tipY)
                    lineTo(tipX, tipY + s * 1.15f)
                    lineTo(tipX + s * 0.34f, tipY + s * 0.86f)
                    lineTo(tipX + s * 0.60f, tipY + s * 1.32f)
                    lineTo(tipX + s * 0.78f, tipY + s * 1.22f)
                    lineTo(tipX + s * 0.52f, tipY + s * 0.78f)
                    lineTo(tipX + s * 0.94f, tipY + s * 0.74f)
                    close()
                }
                // Soft darkroom outline glow behind pointer for contrast over bright frames
                drawPath(
                    path = pointerPath,
                    color = AlabasterInk.copy(alpha = 0.45f),
                    style = Stroke(width = 5.5.dp.toPx(), join = StrokeJoin.Round, cap = StrokeCap.Round)
                )
                drawPath(
                    path = pointerPath,
                    color = ObsidianCharcoal.copy(alpha = 0.92f),
                    style = Stroke(width = 2.6.dp.toPx(), join = StrokeJoin.Round, cap = StrokeCap.Round)
                )
                drawPath(
                    path = pointerPath,
                    color = AlabasterInk
                )
            }

            // Floating frosted action badge positioned smartly beside the cursor (stays inside bounds)
            val flipLeft = animX > 0.62f
            val flipAbove = animY > 0.80f
            val badgeOffsetX = with(density) {
                val raw = tipX + if (flipLeft) (-190.dp.toPx()) else 20.dp.toPx()
                raw.coerceIn(12.dp.toPx(), (containerW - 200.dp.toPx()).coerceAtLeast(12.dp.toPx()))
            }
            val badgeOffsetY = with(density) {
                val raw = tipY + if (flipAbove) (-48.dp.toPx()) else 26.dp.toPx()
                raw.coerceIn(12.dp.toPx(), (containerH - 56.dp.toPx()).coerceAtLeast(12.dp.toPx()))
            }

            Row(
                modifier = Modifier
                    .offset { IntOffset(badgeOffsetX.roundToInt(), badgeOffsetY.roundToInt()) }
                    .shadow(elevation = 10.dp, shape = RoundedCornerShape(10.dp), ambientColor = AlabasterInk, spotColor = AlabasterInk)
                    .clip(RoundedCornerShape(10.dp))
                    .background(ObsidianCharcoal.copy(alpha = 0.93f))
                    .border(1.dp, AlabasterInk.copy(alpha = 0.72f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(AlabasterInk)
                ) {}
                Spacer(Modifier.width(7.dp))
                Column {
                    Text(
                        text = cursor.label.ifBlank { "AI AGENT" },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.4.sp
                        ),
                        color = AlabasterInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (cursor.detail.isNotBlank()) {
                        Text(
                            text = cursor.detail,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                            color = StoneGray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
