package io.github.zeroaicy.aide.mcp

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class McpServerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createRegistry(readOnly: Boolean = false): McpToolRegistry {
        val root = tempFolder.root
        return McpToolRegistry(
            workspaceRootProvider = { root },
            readOnlyProvider = { readOnly }
        )
    }

    @Test
    fun initializeAndListTools() {
        val protocol = McpProtocol(createRegistry(readOnly = true))

        val initRes = protocol.handleRawJson(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}"""
        )
        assertEquals(200, initRes.httpStatus)
        val initJson = JsonParser.parseString(initRes.jsonBody).asJsonObject
        assertEquals("2025-03-26", initJson["result"].asJsonObject["protocolVersion"].asString)

        val toolsRes = protocol.handleRawJson("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
        val tools = JsonParser.parseString(toolsRes.jsonBody)
            .asJsonObject["result"].asJsonObject["tools"].asJsonArray
        assertTrue(tools.size() >= 10)
    }

    @Test
    fun blocksPathTraversalAndReadOnlyWrites() {
        val roProtocol = McpProtocol(createRegistry(readOnly = true))

        val writeBlocked = roProtocol.handleRawJson(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"write_file","arguments":{"path":"evil.txt","content":"no"}}}"""
        )
        val writeResult = JsonParser.parseString(writeBlocked.jsonBody)
            .asJsonObject["result"].asJsonObject
        assertTrue(writeResult["isError"].asBoolean)

        val rwProtocol = McpProtocol(createRegistry(readOnly = false))
        val traversal = rwProtocol.handleRawJson(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"read_file","arguments":{"path":"../secret.txt"}}}"""
        )
        val travResult = JsonParser.parseString(traversal.jsonBody)
            .asJsonObject["result"].asJsonObject
        assertTrue(travResult["isError"].asBoolean)
    }

    @Test
    fun fileLifecycleCreateProjectAndDiagnostics() {
        val registry = createRegistry(readOnly = false)
        val protocol = McpProtocol(registry)

        val writeRes = protocol.handleRawJson(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"write_file","arguments":{"path":"notes/hello.txt","content":"hello world\nsecond line"}}}"""
        )
        assertFalse(JsonParser.parseString(writeRes.jsonBody).asJsonObject["result"].asJsonObject["isError"].asBoolean)

        val editRes = protocol.handleRawJson(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"edit_file","arguments":{"path":"notes/hello.txt","target":"hello world","replacement":"hello aide mcp"}}}"""
        )
        assertFalse(JsonParser.parseString(editRes.jsonBody).asJsonObject["result"].asJsonObject["isError"].asBoolean)

        val readRes = protocol.handleRawJson(
            """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"read_file","arguments":{"path":"notes/hello.txt"}}}"""
        )
        val readText = JsonParser.parseString(readRes.jsonBody)
            .asJsonObject["result"].asJsonObject["content"].asJsonArray[0].asJsonObject["text"].asString
        assertTrue(readText.contains("hello aide mcp"))

        val projectRes = protocol.handleRawJson(
            """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"create_project","arguments":{"templateId":"compose-m3-empty","projectName":"DemoCompose","packageName":"com.example.democompose"}}}"""
        )
        assertFalse(JsonParser.parseString(projectRes.jsonBody).asJsonObject["result"].asJsonObject["isError"].asBoolean)
        assertTrue(File(tempFolder.root, "DemoCompose/settings.gradle.kts").isFile)
        assertTrue(File(tempFolder.root, "DemoCompose/app/src/main/java/com/example/democompose/MainActivity.kt").isFile)

        // Diagnostics on generated Compose project should report 0 issues
        val diagRes = protocol.handleRawJson(
            """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"get_diagnostics","arguments":{"projectPath":"DemoCompose"}}}"""
        )
        val diagText = JsonParser.parseString(diagRes.jsonBody)
            .asJsonObject["result"].asJsonObject["content"].asJsonArray[0].asJsonObject["text"].asString
        assertEquals(0, JsonParser.parseString(diagText).asJsonObject["issueCount"].asInt)
    }

    @Test
    fun httpServerEnforcesAuthAndServesMcp() {
        val token = "test-secret-token-123456"
        val protocol = McpProtocol(createRegistry(readOnly = true))
        val server = McpHttpServer(
            port = 0, // ephemeral port
            authTokenProvider = { token },
            protocol = protocol
        )
        server.start()
        try {
            val base = "http://127.0.0.1:${server.boundPort}"

            val health = (URL("$base/health").openConnection() as HttpURLConnection)
            assertEquals(200, health.responseCode)

            val unauth = (URL("$base/mcp").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write("""{"jsonrpc":"2.0","id":1,"method":"ping"}""".toByteArray()) }
            }
            assertEquals(401, unauth.responseCode)

            val authed = (URL("$base/mcp").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer $token")
                outputStream.use { it.write("""{"jsonrpc":"2.0","id":1,"method":"ping"}""".toByteArray()) }
            }
            assertEquals(200, authed.responseCode)
            val body = authed.inputStream.bufferedReader().use { it.readText() }
            assertTrue(body.contains("\"jsonrpc\":\"2.0\""))
        } finally {
            server.stop()
        }
    }
}
