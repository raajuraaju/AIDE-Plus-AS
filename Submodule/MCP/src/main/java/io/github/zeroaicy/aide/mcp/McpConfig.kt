package io.github.zeroaicy.aide.mcp

import android.content.Context
import android.content.SharedPreferences
import android.os.Environment
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

data class McpConfig(
    val port: Int = DEFAULT_PORT,
    val authToken: String = "",
    val readOnly: Boolean = true,
    val workspaceDir: String = "",
    val allowExternalOrigins: Boolean = false
) {
    val endpointUrl: String
        get() = "http://127.0.0.1:$port/mcp"

    fun toClientConfigJson(): String {
        val safeToken = authToken.replace("\\", "\\\\").replace("\"", "\\\"")
        return """
            {
              "mcpServers": {
                "aide-plus": {
                  "url": "$endpointUrl",
                  "headers": {
                    "Authorization": "Bearer $safeToken"
                  }
                }
              }
            }
        """.trimIndent()
    }

    companion object {
        const val DEFAULT_PORT = 8765
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535
    }
}

data class McpAuditEntry(
    val timestampMs: Long,
    val action: String,
    val detail: String,
    val ok: Boolean
) {
    fun formattedLine(): String {
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        val badge = if (ok) "OK" else "DENY"
        return "[${fmt.format(Date(timestampMs))}] $badge  $action — $detail"
    }
}

object McpTokenUtils {
    private val secureRandom = SecureRandom()

    fun generateToken(byteLength: Int = 32): String {
        val bytes = ByteArray(byteLength)
        secureRandom.nextBytes(bytes)
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format(Locale.US, "%02x", b))
        }
        return sb.toString()
    }

    fun constantTimeEquals(expected: String, actual: String): Boolean {
        if (expected.isEmpty() || actual.isEmpty()) return false
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            actual.toByteArray(Charsets.UTF_8)
        )
    }
}

class McpConfigStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): McpConfig {
        var token = prefs.getString(KEY_TOKEN, null).orEmpty()
        if (token.isBlank()) {
            token = McpTokenUtils.generateToken()
            prefs.edit().putString(KEY_TOKEN, token).apply()
        }
        val port = prefs.getInt(KEY_PORT, McpConfig.DEFAULT_PORT)
            .coerceIn(McpConfig.MIN_PORT, McpConfig.MAX_PORT)
        val readOnly = prefs.getBoolean(KEY_READ_ONLY, true)
        val defaultWorkspace = File(
            Environment.getExternalStorageDirectory(),
            "AppProjects"
        ).absolutePath
        val workspaceDir = prefs.getString(KEY_WORKSPACE, defaultWorkspace)
            ?.takeIf { it.isNotBlank() }
            ?: defaultWorkspace
        return McpConfig(
            port = port,
            authToken = token,
            readOnly = readOnly,
            workspaceDir = workspaceDir
        )
    }

    fun save(config: McpConfig) {
        val clampedPort = config.port.coerceIn(McpConfig.MIN_PORT, McpConfig.MAX_PORT)
        prefs.edit()
            .putInt(KEY_PORT, clampedPort)
            .putString(KEY_TOKEN, config.authToken.ifBlank { McpTokenUtils.generateToken() })
            .putBoolean(KEY_READ_ONLY, config.readOnly)
            .putString(KEY_WORKSPACE, config.workspaceDir.trim())
            .apply()
    }

    fun regenerateToken(): String {
        val newToken = McpTokenUtils.generateToken()
        prefs.edit().putString(KEY_TOKEN, newToken).apply()
        return newToken
    }

    companion object {
        private const val PREFS_NAME = "aide_mcp_server_prefs"
        private const val KEY_PORT = "port"
        private const val KEY_TOKEN = "auth_token"
        private const val KEY_READ_ONLY = "read_only"
        private const val KEY_WORKSPACE = "workspace_dir"
    }
}

object McpAuditLog {
    private const val MAX_ENTRIES = 100
    private val entries = CopyOnWriteArrayList<McpAuditEntry>()
    private val listeners = CopyOnWriteArrayList<(List<McpAuditEntry>) -> Unit>()

    fun record(action: String, detail: String, ok: Boolean) {
        val entry = McpAuditEntry(
            timestampMs = System.currentTimeMillis(),
            action = action,
            detail = detail.take(240),
            ok = ok
        )
        entries.add(0, entry)
        while (entries.size > MAX_ENTRIES) {
            entries.removeAt(entries.size - 1)
        }
        val snapshot = snapshot()
        for (listener in listeners) {
            listener(snapshot)
        }
    }

    fun snapshot(): List<McpAuditEntry> = entries.toList()

    fun clear() {
        entries.clear()
        val snapshot = emptyList<McpAuditEntry>()
        for (listener in listeners) {
            listener(snapshot)
        }
    }

    fun addListener(listener: (List<McpAuditEntry>) -> Unit) {
        listeners.add(listener)
        listener(snapshot())
    }

    fun removeListener(listener: (List<McpAuditEntry>) -> Unit) {
        listeners.remove(listener)
    }
}
