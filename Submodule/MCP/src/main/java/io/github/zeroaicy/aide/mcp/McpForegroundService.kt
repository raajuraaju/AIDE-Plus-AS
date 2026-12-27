package io.github.zeroaicy.aide.mcp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

data class McpServerState(
    val running: Boolean = false,
    val endpointUrl: String = "",
    val readOnly: Boolean = true,
    val lastError: String? = null
)

class McpForegroundService : Service() {

    private var server: McpHttpServer? = null
    private lateinit var store: McpConfigStore

    override fun onCreate() {
        super.onCreate()
        store = McpConfigStore(this)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopMcpServer()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                stopMcpServer()
                startMcpServer()
            }
            else -> startMcpServer()
        }
        return START_STICKY
    }

    private fun startMcpServer() {
        if (server?.isRunning() == true) return
        val config = store.load()
        val notification = buildNotification("Starting on 127.0.0.1:${config.port}...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val registry = McpToolRegistry(
            workspaceRootProvider = { File(store.load().workspaceDir) },
            readOnlyProvider = { store.load().readOnly },
            buildLogProvider = {
                val candidate = File(filesDir, "build.log")
                if (candidate.isFile) candidate else null
            },
            auditSink = { action, detail, ok -> McpAuditLog.record(action, detail, ok) }
        )
        val protocol = McpProtocol(registry)
        val newServer = McpHttpServer(
            port = config.port,
            authTokenProvider = { store.load().authToken },
            protocol = protocol,
            auditSink = { action, detail, ok -> McpAuditLog.record(action, detail, ok) }
        )

        try {
            newServer.start()
            server = newServer
            val mode = if (config.readOnly) "Read-Only" else "Read/Write"
            val statusText = "Listening on http://127.0.0.1:${newServer.boundPort}/mcp ($mode)"
            updateNotification(statusText)
            McpAuditLog.record("SERVER", "Started ($statusText)", true)
            updateState(
                McpServerState(
                    running = true,
                    endpointUrl = "http://127.0.0.1:${newServer.boundPort}/mcp",
                    readOnly = config.readOnly,
                    lastError = null
                )
            )
        } catch (e: Exception) {
            McpAuditLog.record("SERVER", "Failed to start: ${e.message}", false)
            updateState(
                McpServerState(
                    running = false,
                    endpointUrl = config.endpointUrl,
                    readOnly = config.readOnly,
                    lastError = e.message ?: "Failed to bind port ${config.port}"
                )
            )
            stopSelf()
        }
    }

    private fun stopMcpServer() {
        val wasRunning = server?.isRunning() == true
        server?.stop()
        server = null
        if (wasRunning) {
            McpAuditLog.record("SERVER", "Stopped", true)
        }
        val config = store.load()
        updateState(
            McpServerState(
                running = false,
                endpointUrl = config.endpointUrl,
                readOnly = config.readOnly,
                lastError = null
            )
        )
    }

    override fun onDestroy() {
        stopMcpServer()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AI MCP Server",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows status while the local loopback MCP server is running."
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, McpSettingsActivity::class.java)
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, McpForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("AIDE+ AI MCP Server")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    companion object {
        const val ACTION_START = "io.github.zeroaicy.aide.mcp.START"
        const val ACTION_STOP = "io.github.zeroaicy.aide.mcp.STOP"
        const val ACTION_RESTART = "io.github.zeroaicy.aide.mcp.RESTART"

        private const val CHANNEL_ID = "aide_mcp_server_channel"
        private const val NOTIFICATION_ID = 42087

        @Volatile
        private var currentState = McpServerState()
        private val listeners = CopyOnWriteArrayList<(McpServerState) -> Unit>()

        fun state(): McpServerState = currentState

        fun addStateListener(listener: (McpServerState) -> Unit) {
            listeners.add(listener)
            listener(currentState)
        }

        fun removeStateListener(listener: (McpServerState) -> Unit) {
            listeners.remove(listener)
        }

        private fun updateState(state: McpServerState) {
            currentState = state
            for (l in listeners) {
                l(state)
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, McpForegroundService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, McpForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun restart(context: Context) {
            val intent = Intent(context, McpForegroundService::class.java).apply {
                action = ACTION_RESTART
            }
            context.startForegroundService(intent)
        }
    }
}
