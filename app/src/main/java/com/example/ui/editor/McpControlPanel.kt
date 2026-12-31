package com.example.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.McpServerState
import com.example.ui.theme.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Local MCP (Model Context Protocol) JSON-RPC 2.0 server console.
 * Zero Firebase / zero built-in AI APIs — the user connects their own external AI agent directly.
 */
@Composable
fun McpControlPanel(
    mcpState: McpServerState,
    onToggleServer: () -> Unit,
    onUpdateConfig: (port: Int?, bindAll: Boolean?, authRequired: Boolean?) -> Unit,
    onRotateToken: () -> Unit,
    onClearLogs: () -> Unit,
    onRunLocalTest: suspend (String) -> String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var lastTestOutput by remember { mutableStateOf<String?>(null) }
    var copiedHint by remember { mutableStateOf<String?>(null) }

    val mcpUrl = "http://${if (mcpState.bindAllInterfaces) "<DEVICE_IP>" else "127.0.0.1"}:${mcpState.port}/mcp"
    val mcpConfigJson = remember(mcpUrl, mcpState.bearerToken, mcpState.authRequired) {
        buildString {
            appendLine("{")
            appendLine("  \"mcpServers\": {")
            appendLine("    \"graincut\": {")
            appendLine("      \"url\": \"$mcpUrl\",")
            if (mcpState.authRequired) {
                appendLine("      \"headers\": { \"Authorization\": \"Bearer ${mcpState.bearerToken}\" }")
            }
            appendLine("    }")
            appendLine("  }")
            append("}")
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MatteGraphite.copy(alpha = 0.96f)),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = DarkroomSurface,
                border = BorderStroke(1.dp, if (mcpState.running) AlabasterInk.copy(alpha = 0.7f) else HairlineInk)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (mcpState.running) AlabasterInk else PewterMuted)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (mcpState.running) "LIVE · $mcpUrl" else "MCP SERVER STOPPED",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = AlabasterInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            "Protocol 2025-03-26 · 13 editor tools · ${mcpState.totalRequests} requests",
                            style = MaterialTheme.typography.labelSmall,
                            color = StoneGray
                        )
                        mcpState.lastError?.let { err ->
                            Text(err, style = MaterialTheme.typography.labelSmall, color = DangerCharcoal)
                        }
                    }
                    Switch(
                        checked = mcpState.running,
                        onCheckedChange = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onToggleServer()
                        },
                        modifier = Modifier.testTag("editor_mcp_switch")
                    )
                }
            }
        }

        item {
            // Security & Network toggles
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = mcpState.bindAllInterfaces,
                    onClick = { onUpdateConfig(null, !mcpState.bindAllInterfaces, null) },
                    label = { Text(if (mcpState.bindAllInterfaces) "LAN 0.0.0.0" else "Localhost") }
                )
                FilterChip(
                    selected = mcpState.authRequired,
                    onClick = { onUpdateConfig(null, null, !mcpState.authRequired) },
                    label = { Text(if (mcpState.authRequired) "Auth ON" else "Auth OFF") }
                )
                Spacer(Modifier.weight(1f))
                IconButton(onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onRotateToken()
                }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Rotate token", tint = SilverChalk, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = {
                    copyToClipboard(context, "GrainCut MCP Config", mcpConfigJson)
                    copiedHint = "Copied mcp.json"
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy mcp.json", tint = AlabasterInk, modifier = Modifier.size(18.dp))
                }
            }
            if (copiedHint != null) {
                Text(copiedHint!!, style = MaterialTheme.typography.labelSmall, color = AlabasterInk)
            }
        }

        item {
            Text(
                "TEST JSON-RPC CALLS (EXECUTES LIVE ON EDITOR)",
                style = MaterialTheme.typography.labelSmall,
                color = StoneGray
            )
            Spacer(Modifier.height(6.dp))
            val quickCalls = listOf(
                "tools/list" to """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""",
                "get_state" to """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"get_timeline_state","arguments":{}}}""",
                "+ Star" to """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"add_shape_layer","arguments":{"shapeType":"STAR","name":"MCP Star"}}}""",
                "Noir Grade" to """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"set_color_grade","arguments":{"contrast":1.38,"grain":0.48,"monochrome":true}}}""",
                "+ Keyframe" to """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"add_keyframe","arguments":{"property":"ROTATION","timeMs":1200,"value":145,"easing":"BEZIER"}}}"""
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(quickCalls) { (label, payload) ->
                    Surface(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            scope.launch {
                                lastTestOutput = onRunLocalTest(payload)
                            }
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = ElevatedAsh,
                        border = BorderStroke(1.dp, HairlineInk),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("mcp_test_${label.lowercase().replace(" ", "_")}")
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = AlabasterInk,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        if (lastTestOutput != null) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(ObsidianCharcoal)
                        .border(1.dp, HairlineInk, RoundedCornerShape(10.dp))
                        .padding(10.dp)
                ) {
                    Text(
                        lastTestOutput!!.take(520),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                        color = SilverChalk
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("TRAFFIC LOG (${mcpState.logs.size})", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                if (mcpState.logs.isNotEmpty()) {
                    TextButton(onClick = onClearLogs) {
                        Text("Clear", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                    }
                }
            }
        }

        items(mcpState.logs.take(16), key = { it.id }) { entry ->
            val ts = remember(entry.timestampMs) {
                SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(entry.timestampMs))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(ObsidianCharcoal.copy(alpha = 0.72f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(ts, style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp), color = PewterMuted)
                Spacer(Modifier.width(8.dp))
                Text(
                    entry.method,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (entry.ok) AlabasterInk else DangerCharcoal
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    entry.detail,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                    color = StoneGray,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text("${entry.latencyMs}ms", style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp), color = PewterMuted)
            }
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
