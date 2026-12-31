package com.example.engine

import android.util.Log
import com.example.model.McpLogEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets

private const val TAG = "LocalMcpServer"

/**
 * Real embedded HTTP/1.1 Model Context Protocol (MCP) JSON-RPC 2.0 server.
 * Completely local on-device: NO cloud, NO Firebase, NO built-in AI API calls.
 * The user connects their own external AI Agent (Claude Desktop, Cursor, Python/Rust MCP client, etc.)
 * directly to http://127.0.0.1:<port>/mcp (or LAN IP when bindAllInterfaces is enabled).
 */
class LocalMcpServer(
    private val scope: CoroutineScope,
    private val onToolCall: suspend (toolName: String, args: JSONObject) -> JSONObject,
    private val onReadResource: (uri: String) -> JSONObject,
    private val onLog: (McpLogEntry) -> Unit,
    private val onConnectionDelta: (Int) -> Unit,
    private val onError: (String?) -> Unit
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    @Volatile
    private var authRequired: Boolean = true

    @Volatile
    private var bearerToken: String = ""

    fun updateAuth(required: Boolean, token: String) {
        authRequired = required
        bearerToken = token
    }

    fun isRunning(): Boolean = serverSocket?.isClosed == false

    fun start(port: Int, bindAllInterfaces: Boolean, requireAuth: Boolean, token: String) {
        stop()
        authRequired = requireAuth
        bearerToken = token
        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                val bindAddr = if (bindAllInterfaces) {
                    InetAddress.getByName("0.0.0.0")
                } else {
                    InetAddress.getLoopbackAddress()
                }
                val socket = ServerSocket(port, 16, bindAddr).apply {
                    reuseAddress = true
                    soTimeout = 1000
                }
                serverSocket = socket
                onError(null)
                onLog(McpLogEntry(method = "SERVER", detail = "Listening on ${bindAddr.hostAddress}:$port/mcp"))
                while (isActive && !socket.isClosed) {
                    val client = try {
                        socket.accept()
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    scope.launch(Dispatchers.IO) {
                        handleClient(client)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "MCP server error", e)
                onError(e.localizedMessage ?: "Failed to bind port $port")
                onLog(McpLogEntry(method = "ERROR", detail = e.message ?: "Bind failed", ok = false))
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private suspend fun handleClient(socket: Socket) {
        onConnectionDelta(+1)
        try {
            socket.soTimeout = 8000
            val input = BufferedInputStream(socket.getInputStream())
            val rawRequest = readHttpRequest(input) ?: return

            if (rawRequest.method == "OPTIONS") {
                sendHttpResponse(socket, 204, "")
                return
            }

            if (rawRequest.method == "GET" && (rawRequest.path == "/health" || rawRequest.path == "/")) {
                val health = JSONObject().apply {
                    put("status", "ok")
                    put("server", "graincut-mcp")
                    put("protocolVersion", "2025-03-26")
                    put("endpoint", "/mcp")
                }
                sendHttpResponse(socket, 200, health.toString())
                return
            }

            if (authRequired && bearerToken.isNotBlank()) {
                val expected = "Bearer $bearerToken"
                val actual = rawRequest.headers["authorization"] ?: ""
                if (actual != expected) {
                    val err = JSONObject().apply {
                        put("jsonrpc", "2.0")
                        put("id", JSONObject.NULL)
                        put("error", JSONObject().apply {
                            put("code", -32001)
                            put("message", "Unauthorized: missing or invalid Bearer token")
                        })
                    }
                    onLog(McpLogEntry(method = "AUTH", detail = "401 rejected unauthorized request", ok = false))
                    sendHttpResponse(socket, 401, err.toString())
                    return
                }
            }

            if (rawRequest.body.isBlank()) {
                sendHttpResponse(socket, 400, jsonRpcError(JSONObject.NULL, -32700, "Empty JSON-RPC body").toString())
                return
            }

            val startNs = System.nanoTime()
            val responseJson = dispatchJsonRpc(rawRequest.body)
            val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            sendHttpResponse(socket, 200, responseJson.toString())

            val method = runCatching { JSONObject(rawRequest.body).optString("method", "unknown") }.getOrDefault("parse_err")
            val ok = !responseJson.has("error")
            onLog(McpLogEntry(method = method, detail = if (ok) "200 OK (${rawRequest.path})" else "JSON-RPC error", ok = ok, latencyMs = latencyMs))
        } catch (e: Exception) {
            Log.w(TAG, "Client handler error: ${e.message}")
        } finally {
            runCatching { socket.close() }
            onConnectionDelta(-1)
        }
    }

    /** Also callable directly from the built-in local MCP Test Console. */
    suspend fun executeLocalTestJsonRpc(body: String): String {
        val startNs = System.nanoTime()
        val res = dispatchJsonRpc(body)
        val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        val method = runCatching { JSONObject(body).optString("method", "test") }.getOrDefault("test")
        onLog(McpLogEntry(method = "LOCAL:$method", detail = if (res.has("error")) "Error" else "Executed", ok = !res.has("error"), latencyMs = latencyMs))
        return res.toString(2)
    }

    private suspend fun dispatchJsonRpc(body: String): JSONObject {
        val req = try {
            JSONObject(body)
        } catch (_: Exception) {
            return jsonRpcError(JSONObject.NULL, -32700, "Parse error: invalid JSON")
        }
        val id: Any = if (req.has("id")) req.get("id") else JSONObject.NULL
        val method = req.optString("method", "")
        val params = req.optJSONObject("params") ?: JSONObject()

        return try {
            when (method) {
                "initialize" -> jsonRpcResult(
                    id,
                    JSONObject().apply {
                        put("protocolVersion", "2025-03-26")
                        put("serverInfo", JSONObject().apply {
                            put("name", "graincut-mcp")
                            put("version", "1.0.0")
                        })
                        put("capabilities", JSONObject().apply {
                            put("tools", JSONObject().put("listChanged", false))
                            put("resources", JSONObject().put("subscribe", false))
                        })
                    }
                )
                "notifications/initialized" -> jsonRpcResult(id, JSONObject())
                "ping" -> jsonRpcResult(id, JSONObject().put("pong", true))
                "tools/list" -> jsonRpcResult(id, JSONObject().put("tools", buildToolCatalog()))
                "tools/call" -> {
                    val toolName = params.optString("name")
                    val args = params.optJSONObject("arguments") ?: JSONObject()
                    val resultPayload = onToolCall(toolName, args)
                    jsonRpcResult(
                        id,
                        JSONObject().apply {
                            put("content", JSONArray().put(JSONObject().apply {
                                put("type", "text")
                                put("text", resultPayload.toString())
                            }))
                            put("isError", resultPayload.optBoolean("isError", false))
                        }
                    )
                }
                "resources/list" -> jsonRpcResult(id, JSONObject().put("resources", buildResourceCatalog()))
                "resources/read" -> {
                    val uri = params.optString("uri")
                    val content = onReadResource(uri)
                    jsonRpcResult(
                        id,
                        JSONObject().apply {
                            put("contents", JSONArray().put(JSONObject().apply {
                                put("uri", uri)
                                put("mimeType", "application/json")
                                put("text", content.toString())
                            }))
                        }
                    )
                }
                else -> jsonRpcError(id, -32601, "Method not found: $method")
            }
        } catch (e: Exception) {
            jsonRpcError(id, -32603, e.message ?: "Internal MCP error")
        }
    }

    private fun jsonRpcResult(id: Any, result: JSONObject) = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }

    private fun jsonRpcError(id: Any, code: Int, message: String) = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("error", JSONObject().apply {
            put("code", code)
            put("message", message)
        })
    }

    private data class HttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String
    )

    private fun readHttpRequest(input: BufferedInputStream): HttpRequest? {
        val headerBytes = ByteArrayOutputStream()
        var matched = 0
        while (matched < 4) {
            val b = input.read()
            if (b == -1) return null
            headerBytes.write(b)
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (headerBytes.size() > 64 * 1024) return null
        }
        val headerText = headerBytes.toString(StandardCharsets.UTF_8.name())
        val lines = headerText.split("\r\n").filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val reqLine = lines.first().split(" ")
        val method = reqLine.getOrNull(0) ?: return null
        val path = reqLine.getOrNull(1) ?: "/"
        val headers = mutableMapOf<String, String>()
        for (i in 1 until lines.size) {
            val idx = lines[i].indexOf(':')
            if (idx > 0) {
                headers[lines[i].substring(0, idx).trim().lowercase()] = lines[i].substring(idx + 1).trim()
            }
        }
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 2 * 1024 * 1024) ?: 0
        val bodyBytes = ByteArray(contentLength)
        var readTotal = 0
        while (readTotal < contentLength) {
            val r = input.read(bodyBytes, readTotal, contentLength - readTotal)
            if (r == -1) break
            readTotal += r
        }
        return HttpRequest(method, path, headers, String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8))
    }

    private fun sendHttpResponse(socket: Socket, statusCode: Int, jsonBody: String) {
        val reason = when (statusCode) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            else -> "Internal Server Error"
        }
        val bytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $statusCode $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Headers: Content-Type, Authorization\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = socket.getOutputStream()
        out.write(headers.toByteArray(StandardCharsets.UTF_8))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }

    companion object {
        fun buildToolCatalog(): JSONArray = JSONArray().apply {
            // Project management
            put(tool("list_projects", "List all saved local projects", emptyList()))
            put(tool("create_project", "Create and open a blank empty composition with auto-expanding duration", listOf("title", "aspectRatio", "fps")))
            put(tool("rename_project", "Rename the active project", listOf("title")))
            put(tool("set_project_settings", "Update active project aspectRatio, fps, or durationMs", listOf("aspectRatio", "fps", "durationMs")))
            put(tool("get_timeline_state", "Read current composition metadata, playhead time, layer count, keyframe count, and applied effects count", emptyList()))

            // Layers, Shapes & Text
            put(tool("list_layers", "List all layers with IDs, types, transforms, effects, and keyframes", emptyList()))
            put(tool("select_layer", "Select a layer by ID", listOf("layerId")))
            put(tool("add_shape_layer", "Add a custom vector shape layer (ROUNDED_RECT, CIRCLE, TRIANGLE, STAR, POLYGON, RING, CAPSULE, CROSS, DIAMOND, WAVE)", listOf("shapeType", "name", "cornerRadius", "sides")))
            put(tool("add_text_layer", "Add a text layer to the composition", listOf("text", "name")))
            put(tool("update_text_content", "Edit the copy of a text layer", listOf("layerId", "text")))
            put(tool("update_layer_transform", "Update transform properties (positionX, positionY, scale, rotationDeg, opacity)", listOf("layerId", "positionX", "positionY", "scale", "rotationDeg", "opacity")))
            put(tool("update_layer_timing", "Update layer startMs, durationMs, blendMode, visible, locked, or zIndex", listOf("layerId", "startMs", "durationMs", "blendMode", "visible", "locked", "zIndex")))
            put(tool("update_layer_shape", "Update shape properties (widthRatio, heightRatio, cornerRadius, strokeWidth, sides, innerRadius, filled, dashEnabled, shadowBlur)", listOf("layerId", "widthRatio", "heightRatio", "cornerRadius", "strokeWidth", "sides", "innerRadius", "filled", "dashEnabled", "shadowBlur")))
            put(tool("split_layer", "Split the selected or specified layer at playheadMs", listOf("layerId")))
            put(tool("duplicate_layer", "Duplicate a layer", listOf("layerId")))
            put(tool("delete_layer", "Delete a layer by ID", listOf("layerId")))

            // 25 AE & Sapphire-Style Effects (Full Control)
            put(tool("list_available_effects", "List all 25 available AE & Sapphire-style effects with categories and parameter labels", emptyList()))
            put(tool("list_applied_effects", "List all effects currently applied to master or a specific layer", listOf("target")))
            put(tool("add_effect", "Apply one of the 25 effects to 'master' or a layerId (e.g. SHAKE, S_SHAKE, DEEP_GLOW, SOFT_GLOW, S_GLOW, S_GLITCH, S_RAYS, S_FLARE, S_WARP_CHROMA, S_HALATION, etc.)", listOf("effectType", "target", "intensity", "paramA", "paramB")))
            put(tool("update_effect", "Tune intensity, paramA, paramB, or enabled state of an applied effect", listOf("effectId", "target", "intensity", "paramA", "paramB", "enabled")))
            put(tool("remove_effect", "Remove an applied effect by effectId", listOf("effectId", "target")))
            put(tool("clear_effects", "Clear all effects from 'master' or a specified layerId", listOf("target")))

            // Keyframes & Speed Curves
            put(tool("add_keyframe", "Add or replace a keyframe on a layer property at timeMs", listOf("layerId", "property", "timeMs", "value", "easing")))
            put(tool("remove_keyframe", "Delete a keyframe by layerId and keyframeId", listOf("layerId", "keyframeId")))
            put(tool("set_speed_curve", "Set Cubic Bezier control points (x1,y1,x2,y2) on a keyframe segment", listOf("layerId", "keyframeId", "x1", "y1", "x2", "y2")))
            put(tool("seek_playhead", "Move timeline playhead to timeMs", listOf("timeMs")))

            // Color Grading & Gradients
            put(tool("set_color_grade", "Adjust master color grading (exposure, contrast, highlights, shadows, grain, vignette, saturation, temperature, tint, fade, monochrome)", listOf("exposure", "contrast", "highlights", "shadows", "grain", "vignette", "saturation", "temperature", "tint", "fade", "monochrome")))
            put(tool("set_gradient", "Configure layer or background gradient (target: 'background' or layerId; mode: SOLID, LINEAR, RADIAL, SWEEP; angleDeg, radiusScale)", listOf("layerId", "mode", "angleDeg", "radiusScale")))

            // Node Workspace
            put(tool("add_effect_node", "Add a node to the effect graph workspace", listOf("nodeType", "title", "paramValue")))
            put(tool("update_node", "Update node paramValue or bypassed state", listOf("nodeId", "paramValue", "bypassed")))
            put(tool("delete_node", "Remove a non-IO node from the graph", listOf("nodeId")))
            put(tool("connect_nodes", "Toggle wire connection from fromNodeId output to toNodeId input", listOf("fromNodeId", "toNodeId")))

            // Export
            put(tool("trigger_export", "Start hardware MP4 export (resolution: UHD_4K, QHD_2K, FHD_1080, HD_720, SD_480; fps: 24/30/60)", listOf("resolution", "fps")))
        }

        private fun tool(name: String, desc: String, props: List<String>) = JSONObject().apply {
            put("name", name)
            put("description", desc)
            put("inputSchema", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply {
                    props.forEach { key -> put(key, JSONObject().put("description", "Parameter $key")) }
                })
            })
        }

        private fun buildResourceCatalog(): JSONArray = JSONArray().apply {
            put(JSONObject().apply {
                put("uri", "graincut://project/state")
                put("name", "Active Project State")
                put("mimeType", "application/json")
            })
            put(JSONObject().apply {
                put("uri", "graincut://effects/catalog")
                put("name", "25 AE & Sapphire Effects Catalog")
                put("mimeType", "application/json")
            })
            put(JSONObject().apply {
                put("uri", "graincut://effects/applied")
                put("name", "Applied Master & Layer Effects")
                put("mimeType", "application/json")
            })
            put(JSONObject().apply {
                put("uri", "graincut://timeline/keyframes")
                put("name", "All Layer Keyframes & Speed Curves")
                put("mimeType", "application/json")
            })
            put(JSONObject().apply {
                put("uri", "graincut://nodes/graph")
                put("name", "Effect Node Graph")
                put("mimeType", "application/json")
            })
        }
    }
}
