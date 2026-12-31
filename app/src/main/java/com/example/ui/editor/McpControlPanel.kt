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
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.engine.LocalMcpServer
import com.example.model.McpServerState
import com.example.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class McpToolInfo(val name: String, val description: String)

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
    var showPortDialog by remember { mutableStateOf(false) }
    var showCatalog by remember { mutableStateOf(false) }

    val toolCatalog = remember {
        val arr = LocalMcpServer.buildToolCatalog()
        List(arr.length()) { idx ->
            val obj = arr.getJSONObject(idx)
            McpToolInfo(obj.optString("name"), obj.optString("description"))
        }
    }

    val lanIp = remember(mcpState.bindAllInterfaces) {
        if (mcpState.bindAllInterfaces) resolveLocalIpv4() else "127.0.0.1"
    }
    val mcpUrl = "http://$lanIp:${mcpState.port}/mcp"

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

    val curlSnippet = remember(mcpUrl, mcpState.bearerToken, mcpState.authRequired) {
        val authHeader = if (mcpState.authRequired) " -H \"Authorization: Bearer ${mcpState.bearerToken}\"" else ""
        "curl -X POST $mcpUrl -H \"Content-Type: application/json\"$authHeader -d '{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}'"
    }

    LaunchedEffect(copiedHint) {
        if (copiedHint != null) {
            delay(2000L)
            copiedHint = null
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MatteGraphite.copy(alpha = 0.96f)),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Live Server Status Card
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
                            "Protocol 2025-03-26 · ${toolCatalog.size} tools · ${mcpState.totalRequests} req",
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

        // 2. Network, Port, Auth & Config Copy Controls
        item {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = DarkroomSurface,
                border = BorderStroke(1.dp, HairlineInk.copy(alpha = 0.65f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("CONNECTION", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            FilterChip(
                                selected = mcpState.bindAllInterfaces,
                                onClick = { onUpdateConfig(null, !mcpState.bindAllInterfaces, null) },
                                label = { Text(if (mcpState.bindAllInterfaces) "LAN ($lanIp)" else "Localhost") },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                        }
                        item {
                            FilterChip(
                                selected = false,
                                onClick = { showPortDialog = true },
                                label = { Text("Port ${mcpState.port}") },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("mcp_port_chip")
                            )
                        }
                        item {
                            FilterChip(
                                selected = mcpState.authRequired,
                                onClick = { onUpdateConfig(null, null, !mcpState.authRequired) },
                                label = { Text(if (mcpState.authRequired) "Auth ON" else "Auth OFF") },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                copyToClipboard(context, "GrainCut MCP Config", mcpConfigJson)
                                copiedHint = "Copied mcp.json"
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            },
                            border = BorderStroke(1.dp, HairlineInk),
                            modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp), tint = AlabasterInk)
                            Spacer(Modifier.width(5.dp))
                            Text("mcp.json", style = MaterialTheme.typography.labelSmall, color = AlabasterInk)
                        }
                        OutlinedButton(
                            onClick = {
                                copyToClipboard(context, "GrainCut cURL", curlSnippet)
                                copiedHint = "Copied cURL"
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            },
                            border = BorderStroke(1.dp, HairlineInk),
                            modifier = Modifier.weight(1f).minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(15.dp), tint = AlabasterInk)
                            Spacer(Modifier.width(5.dp))
                            Text("cURL", style = MaterialTheme.typography.labelSmall, color = AlabasterInk)
                        }
                        if (mcpState.authRequired) {
                            IconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onRotateToken()
                                    copiedHint = "Token rotated"
                                },
                                modifier = Modifier.testTag("mcp_rotate_token_button")
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Rotate bearer token", tint = SilverChalk, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    copiedHint?.let { hint ->
                        Text(hint, style = MaterialTheme.typography.labelSmall, color = AlabasterInk)
                    }
                }
            }
        }

        // 3. Protocol Diagnostics (real read-only JSON-RPC checks)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("DIAGNOSTICS", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                val diagnostics = listOf(
                    "ping" to """{"jsonrpc":"2.0","id":1,"method":"ping"}""",
                    "tools/list" to """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""",
                    "list_projects" to """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"list_projects","arguments":{}}}""",
                    "get_state" to """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"get_timeline_state","arguments":{}}}"""
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(diagnostics) { (label, payload) ->
                        Surface(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                scope.launch { lastTestOutput = onRunLocalTest(payload) }
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = ElevatedAsh,
                            border = BorderStroke(1.dp, HairlineInk),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("mcp_diag_${label.replace("/", "_")}")
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                color = AlabasterInk,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp)
                            )
                        }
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

        // 4. Collapsible Live Tool Catalog
        item {
            Surface(
                onClick = { showCatalog = !showCatalog },
                shape = RoundedCornerShape(10.dp),
                color = DarkroomSurface,
                border = BorderStroke(1.dp, HairlineInk.copy(alpha = 0.6f)),
                modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "REGISTERED TOOLS (${toolCatalog.size})",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = SilverChalk
                    )
                    Icon(
                        if (showCatalog) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = "Toggle tool catalog",
                        tint = StoneGray
                    )
                }
            }
        }

        if (showCatalog) {
            items(toolCatalog, key = { it.name }) { tool ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(ObsidianCharcoal.copy(alpha = 0.7f))
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Text(tool.name, style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold), color = AlabasterInk)
                    Text(tool.description, style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp), color = StoneGray)
                }
            }
        }

        // 5. Full Live Traffic Log
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("TRAFFIC LOG (${mcpState.logs.size})", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                if (mcpState.logs.isNotEmpty()) {
                    TextButton(
                        onClick = onClearLogs,
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Text("Clear", style = MaterialTheme.typography.labelSmall, color = StoneGray)
                    }
                }
            }
        }

        if (mcpState.logs.isEmpty()) {
            item {
                Text(
                    "No requests yet. Connect an external MCP client to $mcpUrl.",
                    style = MaterialTheme.typography.bodySmall,
                    color = PewterMuted
                )
            }
        } else {
            items(mcpState.logs, key = { it.id }) { entry ->
                val ts = remember(entry.timestampMs) {
                    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(entry.timestampMs))
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(ObsidianCharcoal.copy(alpha = 0.72f))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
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

    if (showPortDialog) {
        var portText by remember(mcpState.port) { mutableStateOf(mcpState.port.toString()) }
        val parsedPort = portText.toIntOrNull()
        val isValidPort = parsedPort != null && parsedPort in 1024..65535
        AlertDialog(
            onDismissRequest = { showPortDialog = false },
            containerColor = DarkroomSurface,
            titleContentColor = AlabasterInk,
            title = { Text("Server Port") },
            text = {
                OutlinedTextField(
                    value = portText,
                    onValueChange = { input -> portText = input.filter { it.isDigit() }.take(5) },
                    label = { Text("Port (1024–65535)") },
                    singleLine = true,
                    isError = !isValidPort,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = isValidPort,
                    onClick = {
                        parsedPort?.let { onUpdateConfig(it, null, null) }
                        showPortDialog = false
                    }
                ) {
                    Text("Apply", color = if (isValidPort) AlabasterInk else PewterMuted)
                }
            },
            dismissButton = {
                TextButton(onClick = { showPortDialog = false }) {
                    Text("Cancel", color = StoneGray)
                }
            }
        )
    }
}

private fun resolveLocalIpv4(): String {
    return runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "0.0.0.0"
        for (intf in interfaces) {
            if (!intf.isUp || intf.isLoopback) continue
            for (addr in intf.inetAddresses) {
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    return addr.hostAddress ?: continue
                }
            }
        }
        "0.0.0.0"
    }.getOrDefault("0.0.0.0")
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
