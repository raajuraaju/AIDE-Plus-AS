package io.github.zeroaicy.aide.mcp

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException

/**
 * Pure-JVM JSON-RPC 2.0 dispatcher implementing MCP Streamable HTTP core methods:
 * initialize, notifications/initialized, ping, tools/list, tools/call,
 * resources/list, resources/read.
 */
class McpProtocol(
    private val toolRegistry: McpToolRegistry,
    private val serverName: String = "aide-plus-mcp",
    private val serverVersion: String = "1.0.0"
) {
    private val gson = Gson()

    data class DispatchResult(
        val httpStatus: Int,
        val jsonBody: String? // null -> 202 Accepted (for notifications)
    )

    fun handleRawJson(rawBody: String): DispatchResult {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) {
            return errorResponse(JsonNull.INSTANCE, -32700, "Empty JSON-RPC payload", httpStatus = 400)
        }
        val parsed: JsonElement = try {
            JsonParser.parseString(trimmed)
        } catch (e: JsonSyntaxException) {
            return errorResponse(JsonNull.INSTANCE, -32700, "Parse error: ${e.message}", httpStatus = 400)
        }

        if (!parsed.isJsonObject) {
            return errorResponse(JsonNull.INSTANCE, -32600, "Invalid Request: expected JSON object", httpStatus = 400)
        }
        val req = parsed.asJsonObject
        val id: JsonElement? = if (req.has("id")) req.get("id") else null
        val method = req.get("method")?.takeIf { it.isJsonPrimitive }?.asString

        if (req.get("jsonrpc")?.asString != "2.0" || method.isNullOrBlank()) {
            return errorResponse(id ?: JsonNull.INSTANCE, -32600, "Invalid Request: requires jsonrpc='2.0' and method", httpStatus = 400)
        }

        val params = req.get("params")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()

        // Notifications have no id -> return 202 Accepted with empty body
        if (id == null || id.isJsonNull && method.startsWith("notifications/")) {
            return DispatchResult(202, null)
        }

        return try {
            when (method) {
                "initialize" -> handleInitialize(id, params)
                "ping" -> okResponse(id, JsonObject())
                "tools/list" -> handleToolsList(id)
                "tools/call" -> handleToolsCall(id, params)
                "resources/list" -> handleResourcesList(id)
                "resources/read" -> handleResourcesRead(id, params)
                else -> errorResponse(id, -32601, "Method not found: $method")
            }
        } catch (e: IllegalArgumentException) {
            errorResponse(id, -32602, e.message ?: "Invalid params")
        } catch (e: SecurityException) {
            errorResponse(id, -32001, e.message ?: "Access denied")
        } catch (e: Exception) {
            errorResponse(id, -32603, "Internal error: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun handleInitialize(id: JsonElement, params: JsonObject): DispatchResult {
        val requestedVersion = params.get("protocolVersion")?.asString
        val negotiatedVersion = when (requestedVersion) {
            "2025-03-26", "2024-11-05" -> requestedVersion
            else -> SUPPORTED_PROTOCOL_VERSION
        }

        val result = JsonObject().apply {
            addProperty("protocolVersion", negotiatedVersion)
            add("capabilities", JsonObject().apply {
                add("tools", JsonObject().apply {
                    addProperty("listChanged", false)
                })
                add("resources", JsonObject().apply {
                    addProperty("subscribe", false)
                    addProperty("listChanged", false)
                })
            })
            add("serverInfo", JsonObject().apply {
                addProperty("name", serverName)
                addProperty("version", serverVersion)
            })
            addProperty(
                "instructions",
                "Local AIDE+ MCP server. Respect readOnly mode, inspect workspace_info first, " +
                    "and use create_project for modern Android Studio-style Material 3 / Compose templates."
            )
        }
        return okResponse(id, result)
    }

    private fun handleToolsList(id: JsonElement): DispatchResult {
        val arr = JsonArray()
        for (tool in toolRegistry.listTools()) {
            arr.add(JsonObject().apply {
                addProperty("name", tool.name)
                addProperty("description", tool.description)
                add("inputSchema", tool.inputSchema)
            })
        }
        val result = JsonObject().apply {
            add("tools", arr)
        }
        return okResponse(id, result)
    }

    private fun handleToolsCall(id: JsonElement, params: JsonObject): DispatchResult {
        val name = params.get("name")?.takeIf { it.isJsonPrimitive }?.asString
            ?: return errorResponse(id, -32602, "Missing required param: name")
        val args = params.get("arguments")?.takeIf { it.isJsonObject }?.asJsonObject ?: JsonObject()

        val toolResult = toolRegistry.callTool(name, args)
        val contentArr = JsonArray().apply {
            add(JsonObject().apply {
                addProperty("type", "text")
                addProperty("text", toolResult.text)
            })
        }
        val result = JsonObject().apply {
            add("content", contentArr)
            addProperty("isError", toolResult.isError)
        }
        return okResponse(id, result)
    }

    private fun handleResourcesList(id: JsonElement): DispatchResult {
        val resources = JsonArray().apply {
            add(JsonObject().apply {
                addProperty("uri", "aide://workspace/info")
                addProperty("name", "Workspace Info")
                addProperty("description", "Active AIDE+ workspace path, permissions, and project list.")
                addProperty("mimeType", "application/json")
            })
            add(JsonObject().apply {
                addProperty("uri", "aide://templates")
                addProperty("name", "Modern Project Templates")
                addProperty("description", "Android Studio-style project templates available in create_project.")
                addProperty("mimeType", "application/json")
            })
        }
        val result = JsonObject().apply {
            add("resources", resources)
        }
        return okResponse(id, result)
    }

    private fun handleResourcesRead(id: JsonElement, params: JsonObject): DispatchResult {
        val uri = params.get("uri")?.takeIf { it.isJsonPrimitive }?.asString
            ?: return errorResponse(id, -32602, "Missing required param: uri")
        val text = when (uri) {
            "aide://workspace/info" -> toolRegistry.callTool("workspace_info", JsonObject()).text
            "aide://templates" -> toolRegistry.callTool("list_templates", JsonObject()).text
            else -> return errorResponse(id, -32002, "Resource not found: $uri")
        }
        val contents = JsonArray().apply {
            add(JsonObject().apply {
                addProperty("uri", uri)
                addProperty("mimeType", "application/json")
                addProperty("text", text)
            })
        }
        return okResponse(id, JsonObject().apply { add("contents", contents) })
    }

    private fun okResponse(id: JsonElement, result: JsonElement): DispatchResult {
        val obj = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            add("id", id)
            add("result", result)
        }
        return DispatchResult(200, gson.toJson(obj))
    }

    private fun errorResponse(
        id: JsonElement,
        code: Int,
        message: String,
        httpStatus: Int = 200
    ): DispatchResult {
        val obj = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            add("id", id)
            add("error", JsonObject().apply {
                addProperty("code", code)
                addProperty("message", message)
            })
        }
        return DispatchResult(httpStatus, gson.toJson(obj))
    }

    companion object {
        const val SUPPORTED_PROTOCOL_VERSION = "2025-03-26"
    }
}
