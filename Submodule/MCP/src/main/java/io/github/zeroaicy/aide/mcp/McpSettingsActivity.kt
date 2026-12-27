package io.github.zeroaicy.aide.mcp

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.io.File

/**
 * Modern Material 3 Control Hub for:
 * 1. Local loopback MCP server (start/stop, auth token, read-only guard, copy client JSON, audit log)
 * 2. Android Studio-style Modern Project Creator (Compose, Material 3, ViewBinding, MVVM, REST API)
 */
class McpSettingsActivity : AppCompatActivity() {

    private lateinit var store: McpConfigStore
    private lateinit var statusText: TextView
    private lateinit var endpointText: TextView
    private lateinit var tokenText: TextView
    private lateinit var auditLogText: TextView
    private lateinit var serverSwitch: MaterialSwitch
    private lateinit var readOnlySwitch: MaterialSwitch
    private lateinit var portInput: TextInputEditText
    private lateinit var workspaceInput: TextInputEditText

    private var tokenVisible = false
    private var suppressSwitchCallback = false

    private val notificationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Service runs regardless; notification shows if granted */ }

    private val stateListener: (McpServerState) -> Unit = { state ->
        runOnUiThread { renderServerState(state) }
    }

    private val auditListener: (List<McpAuditEntry>) -> Unit = { entries ->
        runOnUiThread { renderAuditLog(entries) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        store = McpConfigStore(this)

        setContentView(buildContentView())

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (intent?.action == "io.github.zeroaicy.aide.action.NEW_MODERN_PROJECT") {
            window.decorView.post { showNewProjectDialog() }
        }
    }

    override fun onStart() {
        super.onStart()
        McpForegroundService.addStateListener(stateListener)
        McpAuditLog.addListener(auditListener)
    }

    override fun onStop() {
        McpForegroundService.removeStateListener(stateListener)
        McpAuditLog.removeListener(auditListener)
        super.onStop()
    }

    private fun buildContentView(): LinearLayout {
        val config = store.load()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val toolbar = MaterialToolbar(this).apply {
            title = "AIDE+ AI Studio & MCP"
            subtitle = "Connect AI agents • Modern Android templates"
            setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            setNavigationOnClickListener { finish() }
        }
        root.addView(toolbar)

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }
        scroll.addView(content)
        root.addView(scroll)

        // --- Card 1: MCP Server Status ---
        val statusCard = createCard().also { content.addView(it) }
        val statusBody = cardBody(statusCard)
        statusBody.addView(sectionTitle("MCP Server (Loopback Only)"))

        statusText = bodyText("Stopped", bold = true).also { statusBody.addView(it) }
        endpointText = bodyText(config.endpointUrl, mono = true).also {
            it.setPadding(0, dp(4), 0, dp(8))
            statusBody.addView(it)
        }

        serverSwitch = MaterialSwitch(this).apply {
            text = "Enable AI Agent MCP Server"
            setOnCheckedChangeListener { _, checked ->
                if (suppressSwitchCallback) return@setOnCheckedChangeListener
                saveSettingsFromInputs()
                if (checked) McpForegroundService.start(this@McpSettingsActivity)
                else McpForegroundService.stop(this@McpSettingsActivity)
            }
        }
        statusBody.addView(serverSwitch)

        readOnlySwitch = MaterialSwitch(this).apply {
            text = "Read-Only Safety Mode (blocks writes)"
            isChecked = config.readOnly
            setOnCheckedChangeListener { _, checked ->
                val cur = store.load()
                store.save(cur.copy(readOnly = checked))
                McpAuditLog.record("CONFIG", "readOnly=$checked", true)
            }
        }
        statusBody.addView(readOnlySwitch)

        // --- Card 2: Connection & Security ---
        val configCard = createCard().also { content.addView(it) }
        val configBody = cardBody(configCard)
        configBody.addView(sectionTitle("Connection & Security"))

        val portLayout = TextInputLayout(this).apply { hint = "Port (1024–65535)" }
        portInput = TextInputEditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(config.port.toString())
        }
        portLayout.addView(portInput)
        configBody.addView(portLayout, lpMatchWrap(topDp = 8))

        val wsLayout = TextInputLayout(this).apply { hint = "Workspace Directory" }
        workspaceInput = TextInputEditText(this).apply {
            setText(config.workspaceDir)
        }
        wsLayout.addView(workspaceInput)
        configBody.addView(wsLayout, lpMatchWrap(topDp = 8))

        val saveBtn = MaterialButton(this).apply {
            text = "Save & Apply Settings"
            setOnClickListener {
                val saved = saveSettingsFromInputs()
                endpointText.text = saved.endpointUrl
                if (McpForegroundService.state().running) {
                    McpForegroundService.restart(this@McpSettingsActivity)
                }
                toast("Saved MCP settings")
            }
        }
        configBody.addView(saveBtn, lpMatchWrap(topDp = 12))

        tokenText = bodyText(maskedToken(config.authToken), mono = true).apply {
            setPadding(0, dp(12), 0, dp(4))
        }
        configBody.addView(tokenText)

        val tokenRow = buttonRow()
        tokenRow.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Show/Hide"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener {
                tokenVisible = !tokenVisible
                renderToken(store.load().authToken)
            }
        })
        tokenRow.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "New Token"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val updated = store.regenerateToken()
                renderToken(updated)
                McpAuditLog.record("SECURITY", "Bearer token regenerated", true)
                toast("Token regenerated")
            }
        })
        configBody.addView(tokenRow)

        configBody.addView(MaterialButton(this).apply {
            text = "Copy MCP Client Config JSON"
            setOnClickListener {
                copyText("AIDE+ MCP Config", store.load().toClientConfigJson())
                toast("Copied MCP JSON config")
            }
        }, lpMatchWrap(topDp = 8))

        // --- Card 3: Modern Android Studio Templates ---
        val templateCard = createCard().also { content.addView(it) }
        val templateBody = cardBody(templateCard)
        templateBody.addView(sectionTitle("Modern Project Templates"))
        templateBody.addView(bodyText(
            "Scaffold Jetpack Compose, Material 3, ViewBinding, MVVM, or REST API projects straight into your workspace."
        ))
        templateBody.addView(MaterialButton(this).apply {
            text = "New Modern Android Project"
            setOnClickListener { showNewProjectDialog() }
        }, lpMatchWrap(topDp = 12))

        // --- Card 4: Live Audit Log ---
        val logCard = createCard().also { content.addView(it) }
        val logBody = cardBody(logCard)
        val logHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        logHeader.addView(sectionTitle("Recent Agent Activity").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        logHeader.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = "Clear"
            setOnClickListener { McpAuditLog.clear() }
        })
        logBody.addView(logHeader)

        auditLogText = bodyText("No activity yet.", mono = true)
        logBody.addView(auditLogText, lpMatchWrap(topDp = 6))

        return root
    }

    private fun saveSettingsFromInputs(): McpConfig {
        val current = store.load()
        val port = portInput.text?.toString()?.toIntOrNull()
            ?.coerceIn(McpConfig.MIN_PORT, McpConfig.MAX_PORT)
            ?: current.port
        val ws = workspaceInput.text?.toString()?.trim().orEmpty()
            .ifBlank { current.workspaceDir }
        val updated = current.copy(
            port = port,
            workspaceDir = ws,
            readOnly = readOnlySwitch.isChecked
        )
        store.save(updated)
        return updated
    }

    private fun renderServerState(state: McpServerState) {
        suppressSwitchCallback = true
        serverSwitch.isChecked = state.running
        suppressSwitchCallback = false

        statusText.text = when {
            state.running -> "RUNNING • ${if (state.readOnly) "Read-Only" else "Read/Write"}"
            state.lastError != null -> "ERROR • ${state.lastError}"
            else -> "STOPPED"
        }
        endpointText.text = state.endpointUrl.ifBlank { store.load().endpointUrl }
    }

    private fun renderToken(token: String) {
        tokenText.text = if (tokenVisible) "Token: $token" else maskedToken(token)
    }

    private fun maskedToken(token: String): String {
        return if (token.length <= 10) "Token: ********"
        else "Token: ${token.take(6)}••••••••${token.takeLast(4)}"
    }

    private fun renderAuditLog(entries: List<McpAuditEntry>) {
        auditLogText.text = if (entries.isEmpty()) {
            "No activity yet."
        } else {
            entries.take(25).joinToString("\n") { it.formattedLine() }
        }
    }

    private fun showNewProjectDialog() {
        val templates = ProjectTemplates.all
        val labels = templates.map { "${it.title}\n${it.stack}" }.toTypedArray()

        MaterialAlertDialogBuilder(this)
            .setTitle("Choose Modern Template")
            .setItems(labels) { _, which ->
                showProjectDetailsDialog(templates[which])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showProjectDetailsDialog(spec: ProjectTemplateSpec) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        val nameInput = TextInputEditText(this).apply { setText("MyModernApp") }
        form.addView(TextInputLayout(this).apply {
            hint = "Project Name"
            addView(nameInput)
        }, lpMatchWrap())

        val pkgInput = TextInputEditText(this).apply { setText("com.example.modernapp") }
        form.addView(TextInputLayout(this).apply {
            hint = "Package Name"
            addView(pkgInput)
        }, lpMatchWrap(topDp = 12))

        MaterialAlertDialogBuilder(this)
            .setTitle(spec.title)
            .setMessage(spec.description)
            .setView(form)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Create") { _, _ ->
                val cfg = saveSettingsFromInputs()
                val name = nameInput.text?.toString().orEmpty()
                val pkg = pkgInput.text?.toString().orEmpty()
                runCatching {
                    ProjectTemplates.generate(
                        workspaceRoot = File(cfg.workspaceDir),
                        templateId = spec.id,
                        projectName = name,
                        packageName = pkg
                    )
                }.onSuccess { files ->
                    McpAuditLog.record("TEMPLATE", "Created $name (${files.size} files)", true)
                    toast("Created $name (${files.size} files)")
                }.onFailure { err ->
                    McpAuditLog.record("TEMPLATE", "Failed: ${err.message}", false)
                    toast("Error: ${err.message}")
                }
            }
            .show()
    }

    private fun createCard(): MaterialCardView = MaterialCardView(this).apply {
        radius = dp(16).toFloat()
        layoutParams = lpMatchWrap(topDp = 12)
    }

    private fun cardBody(card: MaterialCardView): LinearLayout {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        card.addView(body)
        return body
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, 0, 0, dp(6))
    }

    private fun bodyText(text: String, bold: Boolean = false, mono: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = if (mono) 12f else 14f
            if (mono) typeface = Typeface.MONOSPACE
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun buttonRow(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = lpMatchWrap(topDp = 8)
    }

    private fun lpMatchWrap(topDp: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(topDp) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun copyText(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
