package com.example.engine

import android.util.Log
import com.example.model.McpLogEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

private const val TAG = "LocalMcpServer"

/**
 * Dual-stack embedded HTTP/1.1 Model Context Protocol (MCP) JSON-RPC 2.0 server.
 *
 * Explicitly binds BOTH IPv4 (127.0.0.1) and IPv6 ([::1]) on the configured port
 * (or 0.0.0.0 + :: when bindAllInterfaces is enabled) so any MCP client connecting to
 * http://127.0.0.1:8765/mcp succeeds immediately. Runs on a dedicated IO SupervisorJob
 * completely decoupled from UI/render/export threads.
 */
class LocalMcpServer(
    private val scope: CoroutineScope,
    private val onToolCall: suspend (toolName: String, args: JSONObject) -> JSONObject,
    private val onReadResource: (uri: String) -> JSONObject,
    private val onLog: (McpLogEntry) -> Unit,
    private val onConnectionDelta: (Int) -> Unit,
    private val onError: (String?) -> Unit,
    private val onBoundAddresses: (List<String>) -> Unit = {}
) {
    private val serverSockets = CopyOnWriteArrayList<ServerSocket>()
    private val acceptJobs = CopyOnWriteArrayList<Job>()
    private val clientScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var authRequired: Boolean = true

    @Volatile
    private var bearerToken: String = ""

    fun updateAuth(required: Boolean, token: String) {
        authRequired = required
        bearerToken = token
    }

    fun isRunning(): Boolean = serverSockets.any { !it.isClosed }

    fun getBoundAddresses(): List<String> = serverSockets
        .filter { !it.isClosed }
        .map { "${it.inetAddress.hostAddress}:${it.localPort}" }

    fun start(port: Int, bindAllInterfaces: Boolean, requireAuth: Boolean, token: String) {
        stop()
        authRequired = requireAuth
        bearerToken = token

        // Explicitly bind BOTH IPv4 loopback and IPv6 loopback (or all interfaces)
        val targets = if (bindAllInterfaces) {
            listOf("0.0.0.0", "::")
        } else {
            listOf("127.0.0.1", "::1")
        }

        val bound = CopyOnWriteArrayList<String>()
        var firstError: String? = null

        for (host in targets) {
            try {
                val addr = InetAddress.getByName(host)
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    soTimeout = 750
                    receiveBufferSize = 128 * 1024
                    bind(InetSocketAddress(addr, port), 64)
                }
                serverSockets.add(ss)
                val label = if (host.contains(':')) "[$host]:$port" else "$host:$port"
                bound.add(label)
                val job = scope.launch(Dispatchers.IO) {
                    try {
                        while (isActive && !ss.isClosed) {
                            val client = try {
                                ss.accept()
                            } catch (_: SocketTimeoutException) {
                                continue
                            } catch (_: Exception) {
                                if (ss.isClosed) break
                                continue
                            }
                            clientScope.launch {
                                handleClient(client)
                            }
                        }
                    } finally {
                        runCatching { ss.close() }
                    }
                }
                acceptJobs.add(job)
            } catch (e: Exception) {
                Log.w(TAG, "Bind failed for $host:$port (${e.message})")
                if (firstError == null) firstError = "$host:$port -> ${e.localizedMessage ?: e.message}"
            }
        }

        if (bound.isEmpty()) {
            val err = firstError ?: "Failed to bind port $port on IPv4/IPv6"
            onError(err)
            onBoundAddresses(emptyList())
            onLog(McpLogEntry(method = "ERROR", detail = err, ok = false))
        } else {
            onError(null)
            onBoundAddresses(bound.toList())
            onLog(McpLogEntry(method = "SERVER", detail = "Listening on ${bound.joinToString(" & ")}/mcp"))
        }
    }

    fun stop() {
        acceptJobs.forEach { it.cancel() }
        acceptJobs.clear()
        serverSockets.forEach { runCatching { it.close() } }
        serverSockets.clear()
        onBoundAddresses(emptyList())
    }

    private suspend fun handleClient(socket: Socket) {
        onConnectionDelta(+1)
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream(), 16 * 1024)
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
                    put("boundAddresses", JSONArray(getBoundAddresses()))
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
                            put("version", "2.0.0")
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
                    val unknownErr = McpSchemas.validateNoUnknownArgs(toolName, args)
                    val resultPayload = if (unknownErr != null) {
                        JSONObject().put("isError", true).put("message", unknownErr)
                    } else {
                        onToolCall(toolName, args)
                    }
                    // Support native MCP image content blocks so AI agents can SEE rendered frames directly!
                    val inlineBase64 = if (resultPayload.has("_imageBase64")) {
                        resultPayload.remove("_imageBase64") as? String
                    } else null
                    val inlineMime = if (resultPayload.has("_imageMimeType")) {
                        (resultPayload.remove("_imageMimeType") as? String) ?: "image/png"
                    } else "image/png"

                    val contentArray = JSONArray().apply {
                        put(JSONObject().apply {
                            put("type", "text")
                            put("text", resultPayload.toString())
                        })
                        if (!inlineBase64.isNullOrBlank()) {
                            put(JSONObject().apply {
                                put("type", "image")
                                put("data", inlineBase64)
                                put("mimeType", inlineMime)
                            })
                        }
                    }
                    jsonRpcResult(
                        id,
                        JSONObject().apply {
                            put("content", contentArray)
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
        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 8 * 1024 * 1024) ?: 0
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
        fun buildToolCatalog(): JSONArray = McpSchemas.buildToolCatalog()
        fun buildResourceCatalog(): JSONArray = McpSchemas.buildResourceCatalog()
    }
}
