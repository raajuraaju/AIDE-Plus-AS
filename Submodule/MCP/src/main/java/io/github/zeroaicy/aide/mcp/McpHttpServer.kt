package io.github.zeroaicy.aide.mcp

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight, dependency-free loopback-only (127.0.0.1) HTTP/1.1 server for MCP Streamable HTTP.
 *
 * Security protections:
 * - Binds strictly to 127.0.0.1 (never 0.0.0.0)
 * - Validates Host header to prevent DNS rebinding
 * - Constant-time bearer token authentication (Authorization: Bearer <token> or X-MCP-Token)
 * - Caps request body size at 4 MB
 */
class McpHttpServer(
    private val port: Int,
    private val authTokenProvider: () -> String,
    private val protocol: McpProtocol,
    private val auditSink: McpAuditSink = McpAuditSink { _, _, _ -> }
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workers: ExecutorService? = null
    private val sessionId: String = UUID.randomUUID().toString()

    @Volatile
    var boundPort: Int = port
        private set

    fun isRunning(): Boolean = running.get()

    @Throws(IOException::class)
    fun start() {
        if (!running.compareAndSet(false, true)) return
        try {
            val loopback = InetAddress.getByName("127.0.0.1")
            val socket = ServerSocket(port, 32, loopback)
            serverSocket = socket
            boundPort = socket.localPort
            workers = Executors.newFixedThreadPool(8) { r ->
                Thread(r, "aide-mcp-worker").apply { isDaemon = true }
            }
            acceptThread = Thread({ acceptLoop(socket) }, "aide-mcp-accept").apply {
                isDaemon = true
                start()
            }
        } catch (e: IOException) {
            running.set(false)
            stop()
            throw e
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        workers?.shutdownNow()
        workers = null
        acceptThread?.interrupt()
        acceptThread = null
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get()) {
            try {
                val client = socket.accept()
                workers?.execute { handleClient(client) } ?: client.close()
            } catch (_: SocketException) {
                break
            } catch (_: IOException) {
                if (!running.get()) break
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { socket ->
            socket.soTimeout = SOCKET_TIMEOUT_MS
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeJson(output, 400, "Bad Request", """{"error":"Malformed request line"}""")
                return
            }
            val method = parts[0].uppercase(Locale.US)
            val path = parts[1].substringBefore('?')

            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase(Locale.US)
                    val value = line.substring(colon + 1).trim()
                    headers[key] = value
                }
            }

            // DNS-rebinding defense: only accept localhost / 127.0.0.1 Host headers
            val hostHeader = headers["host"].orEmpty().lowercase(Locale.US)
            if (hostHeader.isNotEmpty() && !isAllowedHost(hostHeader)) {
                auditSink.record("HTTP", "Blocked invalid Host: $hostHeader", false)
                writeJson(output, 403, "Forbidden", """{"error":"Invalid Host header"}""")
                return
            }

            if (path == "/health" && method == "GET") {
                writeJson(output, 200, "OK", """{"status":"ok","server":"aide-plus-mcp"}""")
                return
            }

            if (path != "/mcp") {
                writeJson(output, 404, "Not Found", """{"error":"Use POST /mcp"}""")
                return
            }

            // Require bearer token auth on /mcp
            val expectedToken = authTokenProvider()
            val providedToken = extractBearerToken(headers)
            if (!McpTokenUtils.constantTimeEquals(expectedToken, providedToken)) {
                auditSink.record("AUTH", "Rejected unauthorized /mcp request", false)
                writeJson(output, 401, "Unauthorized", """{"error":"Invalid or missing bearer token"}""")
                return
            }

            if (method != "POST") {
                writeJson(output, 405, "Method Not Allowed", """{"error":"Only POST is supported on /mcp"}""")
                return
            }

            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
                writeJson(output, 413, "Payload Too Large", """{"error":"Request exceeds 4 MB limit"}""")
                return
            }

            val bodyBytes = readExactBytes(input, contentLength)
            if (bodyBytes == null) {
                writeJson(output, 400, "Bad Request", """{"error":"Truncated request body"}""")
                return
            }

            val result = protocol.handleRawJson(bodyBytes.toString(Charsets.UTF_8))
            if (result.jsonBody == null) {
                writeEmpty(output, 202, "Accepted", sessionId)
            } else {
                val statusText = when (result.httpStatus) {
                    200 -> "OK"
                    400 -> "Bad Request"
                    else -> "OK"
                }
                writeJson(output, result.httpStatus, statusText, result.jsonBody, sessionId)
            }
        }
    }

    private fun isAllowedHost(host: String): Boolean {
        val bare = if (host.startsWith("[")) {
            host.substringBefore("]").trimStart('[')
        } else {
            host.substringBefore(":")
        }
        return bare == "127.0.0.1" || bare == "localhost"
    }

    private fun extractBearerToken(headers: Map<String, String>): String {
        val auth = headers["authorization"].orEmpty()
        if (auth.startsWith("Bearer ", ignoreCase = true)) {
            return auth.substring(7).trim()
        }
        return headers["x-mcp-token"].orEmpty().trim()
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream(128)
        var readAny = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (!readAny) null else out.toString("ISO-8859-1")
            }
            readAny = true
            if (b == '\n'.code) {
                val bytes = out.toByteArray()
                val end = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) {
                    bytes.size - 1
                } else {
                    bytes.size
                }
                return String(bytes, 0, end, Charsets.ISO_8859_1)
            }
            if (out.size() > MAX_HEADER_LINE_BYTES) return null
            out.write(b)
        }
    }

    private fun readExactBytes(input: BufferedInputStream, length: Int): ByteArray? {
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read == -1) return null
            offset += read
        }
        return buffer
    }

    private fun writeJson(
        output: OutputStream,
        status: Int,
        reason: String,
        body: String,
        mcpSessionId: String? = null
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            if (mcpSessionId != null) {
                append("Mcp-Session-Id: ").append(mcpSessionId).append("\r\n")
            }
            append("X-Content-Type-Options: nosniff\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        output.write(bytes)
        output.flush()
    }

    private fun writeEmpty(output: OutputStream, status: Int, reason: String, mcpSessionId: String) {
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Length: 0\r\n")
            append("Mcp-Session-Id: ").append(mcpSessionId).append("\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        output.flush()
    }

    companion object {
        private const val SOCKET_TIMEOUT_MS = 15_000
        private const val MAX_HEADER_LINE_BYTES = 8 * 1024
        private const val MAX_BODY_BYTES = 4 * 1024 * 1024
    }
}
