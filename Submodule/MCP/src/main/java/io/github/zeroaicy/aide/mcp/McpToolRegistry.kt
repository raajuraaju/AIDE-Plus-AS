package io.github.zeroaicy.aide.mcp

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.io.File
import java.util.regex.Pattern

data class McpToolDefinition(
    val name: String,
    val description: String,
    val inputSchema: JsonObject
)

data class McpToolResult(
    val text: String,
    val isError: Boolean = false
)

fun interface McpAuditSink {
    fun record(action: String, detail: String, ok: Boolean)
}

/**
 * Hardened workspace tool registry for AI agents.
 * Every file operation canonicalizes paths and enforces strict containment inside workspaceRoot.
 */
class McpToolRegistry(
    private val workspaceRootProvider: () -> File,
    private val readOnlyProvider: () -> Boolean,
    private val buildLogProvider: () -> File? = { null },
    private val auditSink: McpAuditSink = McpAuditSink { _, _, _ -> }
) {
    private val gson = Gson()
    private val ignoredDirs = setOf(".git", ".gradle", "build", "node_modules", ".idea")

    fun listTools(): List<McpToolDefinition> = listOf(
        McpToolDefinition(
            name = "workspace_info",
            description = "Get active AIDE+ workspace directory, readOnly status, top-level projects, and available template count.",
            inputSchema = schema()
        ),
        McpToolDefinition(
            name = "list_files",
            description = "List files and directories under a workspace-relative path (skips .git, .gradle, build).",
            inputSchema = schema(
                "path" to prop("string", "Relative directory path (empty or '.' for workspace root)."),
                "maxDepth" to prop("integer", "Traversal depth, 1..6 (default 2)."),
                "limit" to prop("integer", "Max entries to return, 1..500 (default 150).")
            )
        ),
        McpToolDefinition(
            name = "read_file",
            description = "Read a UTF-8 text file inside the workspace with optional 1-based line range.",
            inputSchema = schema(
                required = listOf("path"),
                "path" to prop("string", "Relative file path inside workspace."),
                "startLine" to prop("integer", "1-based start line (default 1)."),
                "endLine" to prop("integer", "1-based inclusive end line (default startLine + 299).")
            )
        ),
        McpToolDefinition(
            name = "write_file",
            description = "Create or overwrite a UTF-8 file inside the workspace (blocked in readOnly mode).",
            inputSchema = schema(
                required = listOf("path", "content"),
                "path" to prop("string", "Relative file path inside workspace."),
                "content" to prop("string", "Full file contents to write.")
            )
        ),
        McpToolDefinition(
            name = "edit_file",
            description = "Replace an exact target snippet inside a workspace file (blocked in readOnly mode).",
            inputSchema = schema(
                required = listOf("path", "target", "replacement"),
                "path" to prop("string", "Relative file path inside workspace."),
                "target" to prop("string", "Exact text to find."),
                "replacement" to prop("string", "Replacement text.")
            )
        ),
        McpToolDefinition(
            name = "delete_file",
            description = "Delete a single file inside the workspace (blocked in readOnly mode).",
            inputSchema = schema(
                required = listOf("path"),
                "path" to prop("string", "Relative file path inside workspace.")
            )
        ),
        McpToolDefinition(
            name = "search_files",
            description = "Search text (literal or regex) across workspace source files.",
            inputSchema = schema(
                required = listOf("query"),
                "query" to prop("string", "Search query."),
                "path" to prop("string", "Optional relative subdirectory to search."),
                "regex" to prop("boolean", "Treat query as regex (default false)."),
                "caseSensitive" to prop("boolean", "Case-sensitive search (default false)."),
                "maxHits" to prop("integer", "Maximum matches to return, 1..200 (default 50).")
            )
        ),
        McpToolDefinition(
            name = "list_templates",
            description = "List built-in Android Studio-style modern project templates.",
            inputSchema = schema()
        ),
        McpToolDefinition(
            name = "create_project",
            description = "Scaffold a modern Android project (Compose, Material 3, ViewBinding, MVVM, REST API) into the workspace (blocked in readOnly mode).",
            inputSchema = schema(
                required = listOf("templateId", "projectName", "packageName"),
                "templateId" to prop("string", "Template ID from list_templates."),
                "projectName" to prop("string", "Folder name for the new project."),
                "packageName" to prop("string", "Android applicationId / package name (e.g. com.example.myapp)."),
                "appName" to prop("string", "Optional display app name.")
            )
        ),
        McpToolDefinition(
            name = "get_diagnostics",
            description = "Audit an Android project for Android 14–16 compatibility issues (SDK levels, missing android:exported, legacy Support Library).",
            inputSchema = schema(
                "projectPath" to prop("string", "Relative project folder path (default '.').")
            )
        ),
        McpToolDefinition(
            name = "get_build_log",
            description = "Read the latest build log output if available.",
            inputSchema = schema(
                "tailLines" to prop("integer", "Number of trailing lines to return (default 200, max 1000).")
            )
        )
    )

    fun callTool(name: String, args: JsonObject): McpToolResult {
        return try {
            val result = when (name) {
                "workspace_info" -> handleWorkspaceInfo()
                "list_files" -> handleListFiles(args)
                "read_file" -> handleReadFile(args)
                "write_file" -> {
                    requireWritable(name)
                    handleWriteFile(args)
                }
                "edit_file" -> {
                    requireWritable(name)
                    handleEditFile(args)
                }
                "delete_file" -> {
                    requireWritable(name)
                    handleDeleteFile(args)
                }
                "search_files" -> handleSearchFiles(args)
                "list_templates" -> handleListTemplates()
                "create_project" -> {
                    requireWritable(name)
                    handleCreateProject(args)
                }
                "get_diagnostics" -> handleDiagnostics(args)
                "get_build_log" -> handleBuildLog(args)
                else -> throw IllegalArgumentException("Unknown tool: $name")
            }
            auditSink.record(name, summarizeArgs(args), !result.isError)
            result
        } catch (e: SecurityException) {
            auditSink.record(name, "DENIED: ${e.message}", false)
            McpToolResult("Access denied: ${e.message}", isError = true)
        } catch (e: Exception) {
            auditSink.record(name, "ERROR: ${e.message}", false)
            McpToolResult("Error: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
    }

    private fun requireWritable(toolName: String) {
        if (readOnlyProvider()) {
            throw SecurityException("MCP server is in read-only mode. Disable Read-Only in AI MCP Server settings to run '$toolName'.")
        }
    }

    private fun workspaceRoot(): File {
        val root = workspaceRootProvider().canonicalFile
        if (!root.exists()) {
            root.mkdirs()
        }
        return root
    }

    private fun resolveInsideWorkspace(relativePath: String): File {
        val trimmed = relativePath.trim().replace('\\', '/')
        val root = workspaceRoot()
        if (trimmed.isEmpty() || trimmed == ".") return root
        if (trimmed.startsWith("/") || trimmed.contains('\u0000')) {
            throw SecurityException("Only workspace-relative paths are allowed: '$relativePath'")
        }
        val candidate = File(root, trimmed).canonicalFile
        if (candidate != root && !candidate.path.startsWith(root.path + File.separator)) {
            throw SecurityException("Path escapes workspace root: '$relativePath'")
        }
        return candidate
    }

    private fun handleWorkspaceInfo(): McpToolResult {
        val root = workspaceRoot()
        val projects = root.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name.lowercase() }
            ?.map { dir ->
                val isAndroid = File(dir, "app/build.gradle.kts").exists() ||
                    File(dir, "app/build.gradle").exists() ||
                    File(dir, "AndroidManifest.xml").exists()
                mapOf(
                    "name" to dir.name,
                    "isAndroidProject" to isAndroid
                )
            }
            ?: emptyList()

        val payload = mapOf(
            "workspaceRoot" to root.absolutePath,
            "exists" to root.exists(),
            "readOnly" to readOnlyProvider(),
            "projectCount" to projects.size,
            "projects" to projects,
            "availableTemplates" to ProjectTemplates.all.size
        )
        return McpToolResult(gson.toJson(payload))
    }

    private fun handleListFiles(args: JsonObject): McpToolResult {
        val rel = args.str("path", ".")
        val maxDepth = args.int("maxDepth", 2).coerceIn(1, 6)
        val limit = args.int("limit", 150).coerceIn(1, 500)
        val root = workspaceRoot()
        val base = resolveInsideWorkspace(rel)
        if (!base.exists()) {
            return McpToolResult("Directory not found: $rel", isError = true)
        }
        if (!base.isDirectory) {
            return McpToolResult("Not a directory: $rel", isError = true)
        }

        val items = mutableListOf<String>()
        var truncated = false

        fun walk(dir: File, depth: Int) {
            if (depth > maxDepth || truncated) return
            val children = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) ?: return
            for (child in children) {
                if (items.size >= limit) {
                    truncated = true
                    return
                }
                if (child.isDirectory && child.name in ignoredDirs) continue
                val relative = child.canonicalFile.path.removePrefix(root.path).trimStart(File.separatorChar)
                items.add(if (child.isDirectory) "$relative/" else relative)
                if (child.isDirectory && depth < maxDepth) {
                    walk(child, depth + 1)
                }
            }
        }
        walk(base, 1)

        val payload = mapOf(
            "base" to rel,
            "count" to items.size,
            "truncated" to truncated,
            "entries" to items
        )
        return McpToolResult(gson.toJson(payload))
    }

    private fun handleReadFile(args: JsonObject): McpToolResult {
        val rel = args.reqStr("path")
        val file = resolveInsideWorkspace(rel)
        if (!file.exists() || !file.isFile) {
            return McpToolResult("File not found: $rel", isError = true)
        }
        if (file.length() > MAX_READ_BYTES) {
            return McpToolResult("File exceeds 2 MB safety limit (${file.length()} bytes): $rel", isError = true)
        }
        val lines = file.readLines(Charsets.UTF_8)
        val start = args.int("startLine", 1).coerceAtLeast(1)
        val end = args.int("endLine", start + 299).coerceAtLeast(start).coerceAtMost(lines.size.coerceAtLeast(1))
        val slice = if (lines.isEmpty() || start > lines.size) {
            emptyList()
        } else {
            lines.subList(start - 1, end).mapIndexed { idx, line -> "${start + idx}: $line" }
        }
        val header = "File: $rel (${lines.size} lines, showing $start..${if (lines.isEmpty()) 0 else end})\n"
        return McpToolResult(header + slice.joinToString("\n"))
    }

    private fun handleWriteFile(args: JsonObject): McpToolResult {
        val rel = args.reqStr("path")
        val content = args.reqStr("content", allowEmpty = true)
        if (content.toByteArray(Charsets.UTF_8).size > MAX_WRITE_BYTES) {
            return McpToolResult("Content exceeds 2 MB safety limit.", isError = true)
        }
        val file = resolveInsideWorkspace(rel)
        if (file == workspaceRoot()) {
            return McpToolResult("Cannot overwrite workspace root.", isError = true)
        }
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        return McpToolResult("Wrote ${content.toByteArray(Charsets.UTF_8).size} bytes to $rel")
    }

    private fun handleEditFile(args: JsonObject): McpToolResult {
        val rel = args.reqStr("path")
        val target = args.reqStr("target")
        val replacement = args.reqStr("replacement", allowEmpty = true)
        val file = resolveInsideWorkspace(rel)
        if (!file.exists() || !file.isFile) {
            return McpToolResult("File not found: $rel", isError = true)
        }
        val original = file.readText(Charsets.UTF_8)
        val occurrences = countOccurrences(original, target)
        if (occurrences == 0) {
            return McpToolResult("Target snippet not found in $rel", isError = true)
        }
        if (occurrences > 1) {
            return McpToolResult(
                "Target snippet matched $occurrences times in $rel. Provide more surrounding context for an exact edit.",
                isError = true
            )
        }
        val updated = original.replace(target, replacement)
        file.writeText(updated, Charsets.UTF_8)
        return McpToolResult("Edited $rel successfully (1 replacement).")
    }

    private fun handleDeleteFile(args: JsonObject): McpToolResult {
        val rel = args.reqStr("path")
        val file = resolveInsideWorkspace(rel)
        if (!file.exists()) {
            return McpToolResult("File not found: $rel", isError = true)
        }
        if (file.isDirectory) {
            return McpToolResult("Refusing to delete directory via delete_file: $rel", isError = true)
        }
        val deleted = file.delete()
        return if (deleted) {
            McpToolResult("Deleted $rel")
        } else {
            McpToolResult("Failed to delete $rel", isError = true)
        }
    }

    private fun handleSearchFiles(args: JsonObject): McpToolResult {
        val query = args.reqStr("query")
        val rel = args.str("path", ".")
        val isRegex = args.bool("regex", false)
        val caseSensitive = args.bool("caseSensitive", false)
        val maxHits = args.int("maxHits", 50).coerceIn(1, 200)

        val root = workspaceRoot()
        val base = resolveInsideWorkspace(rel)
        if (!base.exists()) {
            return McpToolResult("Path not found: $rel", isError = true)
        }

        val flags = if (caseSensitive) 0 else Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
        val pattern = if (isRegex) {
            Pattern.compile(query, flags)
        } else {
            Pattern.compile(Pattern.quote(query), flags)
        }

        val hits = mutableListOf<Map<String, Any>>()
        fun scan(dir: File) {
            if (hits.size >= maxHits) return
            val children = dir.listFiles() ?: return
            for (child in children) {
                if (hits.size >= maxHits) return
                if (child.isDirectory) {
                    if (child.name !in ignoredDirs) scan(child)
                } else if (child.isFile && child.length() <= MAX_SEARCH_FILE_BYTES && isTextExtension(child.extension)) {
                    val relative = child.canonicalFile.path.removePrefix(root.path).trimStart(File.separatorChar)
                    runCatching {
                        child.useLines(Charsets.UTF_8) { seq ->
                            var lineNo = 0
                            for (line in seq) {
                                lineNo++
                                if (pattern.matcher(line).find()) {
                                    hits.add(
                                        mapOf(
                                            "file" to relative,
                                            "line" to lineNo,
                                            "text" to line.take(200)
                                        )
                                    )
                                    if (hits.size >= maxHits) return@useLines
                                }
                            }
                        }
                    }
                }
            }
        }
        if (base.isFile) {
            val parent = base.parentFile ?: root
            val relative = base.canonicalFile.path.removePrefix(root.path).trimStart(File.separatorChar)
            base.useLines(Charsets.UTF_8) { seq ->
                var lineNo = 0
                for (line in seq) {
                    lineNo++
                    if (pattern.matcher(line).find()) {
                        hits.add(mapOf("file" to relative, "line" to lineNo, "text" to line.take(200)))
                        if (hits.size >= maxHits) break
                    }
                }
            }
            @Suppress("UNUSED_VARIABLE")
            val ignored = parent
        } else {
            scan(base)
        }

        return McpToolResult(gson.toJson(mapOf("hitCount" to hits.size, "hits" to hits)))
    }

    private fun handleListTemplates(): McpToolResult {
        return McpToolResult(gson.toJson(mapOf("templates" to ProjectTemplates.all)))
    }

    private fun handleCreateProject(args: JsonObject): McpToolResult {
        val templateId = args.reqStr("templateId")
        val projectName = args.reqStr("projectName")
        val packageName = args.reqStr("packageName")
        val appName = args.str("appName", projectName)

        val files = ProjectTemplates.generate(
            workspaceRoot = workspaceRoot(),
            templateId = templateId,
            projectName = projectName,
            packageName = packageName,
            appName = appName
        )
        return McpToolResult(
            gson.toJson(
                mapOf(
                    "created" to true,
                    "templateId" to templateId,
                    "projectName" to projectName,
                    "packageName" to packageName,
                    "fileCount" to files.size,
                    "files" to files
                )
            )
        )
    }

    private fun handleDiagnostics(args: JsonObject): McpToolResult {
        val rel = args.str("projectPath", ".")
        val projectDir = resolveInsideWorkspace(rel)
        if (!projectDir.exists() || !projectDir.isDirectory) {
            return McpToolResult("Project directory not found: $rel", isError = true)
        }

        val issues = mutableListOf<Map<String, String>>()
        val checkedFiles = mutableListOf<String>()

        fun addIssue(severity: String, file: String, message: String) {
            issues.add(mapOf("severity" to severity, "file" to file, "message" to message))
        }

        val manifestCandidates = listOf(
            "app/src/main/AndroidManifest.xml",
            "src/main/AndroidManifest.xml",
            "AndroidManifest.xml"
        )
        for (m in manifestCandidates) {
            val f = File(projectDir, m)
            if (f.isFile) {
                checkedFiles.add(m)
                val xml = f.readText(Charsets.UTF_8)
                if (Regex("<(activity|service|receiver)[^>]*>\\s*<intent-filter", RegexOption.IGNORE_CASE).containsMatchIn(xml)) {
                    val componentPattern = Regex("<(activity|service|receiver)\\b([^>]*)>([\\s\\S]*?)</\\1>")
                    for (match in componentPattern.findAll(xml)) {
                        val attrs = match.groupValues[2]
                        val body = match.groupValues[3]
                        if (body.contains("<intent-filter") && !attrs.contains("android:exported=")) {
                            addIssue("ERROR", m, "Component with <intent-filter> is missing explicit android:exported (required on Android 12+).")
                        }
                    }
                }
                if (xml.contains("android.support.")) {
                    addIssue("WARN", m, "Legacy android.support.* class reference found. Consider migrating to AndroidX.")
                }
                val dupPerm = Regex("uses-permission[^>]*android:name=\"([^\"]+)\"")
                    .findAll(xml)
                    .groupingBy { it.groupValues[1] }
                    .eachCount()
                    .filterValues { it > 1 }
                for ((perm, count) in dupPerm) {
                    addIssue("WARN", m, "Duplicate <uses-permission> '$perm' declared $count times.")
                }
            }
        }

        val gradleCandidates = listOf("app/build.gradle.kts", "app/build.gradle", "build.gradle.kts", "build.gradle")
        for (g in gradleCandidates) {
            val f = File(projectDir, g)
            if (f.isFile) {
                checkedFiles.add(g)
                val text = f.readText(Charsets.UTF_8)
                val targetSdk = Regex("targetSdk(?:Version)?\\s*=?\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull()
                if (targetSdk != null && targetSdk < 34) {
                    addIssue("WARN", g, "targetSdk is $targetSdk (Google Play / newer Android phones expect 34–35+).")
                }
                if (text.contains("com.android.support:")) {
                    addIssue("WARN", g, "Legacy com.android.support dependency detected. Migrate to AndroidX.")
                }
                if (text.contains("jcenter(")) {
                    addIssue("WARN", g, "Deprecated jcenter() repository detected. Replace with mavenCentral().")
                }
            }
        }

        val payload = mapOf(
            "projectPath" to rel,
            "checkedFiles" to checkedFiles,
            "issueCount" to issues.size,
            "issues" to issues
        )
        return McpToolResult(gson.toJson(payload))
    }

    private fun handleBuildLog(args: JsonObject): McpToolResult {
        val tailLines = args.int("tailLines", 200).coerceIn(1, 1000)
        val logFile = buildLogProvider()
        if (logFile == null || !logFile.isFile) {
            return McpToolResult("No build log available yet.")
        }
        val lines = logFile.readLines(Charsets.UTF_8)
        val tail = if (lines.size <= tailLines) lines else lines.subList(lines.size - tailLines, lines.size)
        return McpToolResult("Log: ${logFile.name} (${tail.size}/${lines.size} lines)\n" + tail.joinToString("\n"))
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        var count = 0
        var idx = 0
        while (true) {
            val found = haystack.indexOf(needle, idx)
            if (found < 0) break
            count++
            idx = found + needle.length
        }
        return count
    }

    private fun isTextExtension(ext: String): Boolean {
        return ext.lowercase() in setOf(
            "kt", "kts", "java", "xml", "gradle", "toml", "json", "properties",
            "md", "txt", "pro", "c", "cpp", "h", "hpp", "cmake", "sh", "js", "ts", "html", "css", "yml", "yaml"
        )
    }

    private fun summarizeArgs(args: JsonObject): String {
        val path = args.get("path")?.takeIf { it.isJsonPrimitive }?.asString
        val project = args.get("projectName")?.takeIf { it.isJsonPrimitive }?.asString
        val query = args.get("query")?.takeIf { it.isJsonPrimitive }?.asString
        return when {
            project != null -> "project=$project"
            path != null -> "path=$path"
            query != null -> "query=${query.take(40)}"
            else -> "{}"
        }
    }

    private fun prop(type: String, description: String): JsonObject = JsonObject().apply {
        addProperty("type", type)
        addProperty("description", description)
    }

    private fun schema(
        vararg properties: Pair<String, JsonObject>,
        required: List<String> = emptyList()
    ): JsonObject = JsonObject().apply {
        addProperty("type", "object")
        val propsObj = JsonObject()
        for ((k, v) in properties) {
            propsObj.add(k, v)
        }
        add("properties", propsObj)
        if (required.isNotEmpty()) {
            val reqArr = JsonArray()
            required.forEach { reqArr.add(it) }
            add("required", reqArr)
        }
    }

    private fun schema(
        required: List<String>,
        vararg properties: Pair<String, JsonObject>
    ): JsonObject = schema(*properties, required = required)

    private fun JsonObject.str(key: String, default: String): String =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString ?: default

    private fun JsonObject.reqStr(key: String, allowEmpty: Boolean = false): String {
        val value = get(key)?.takeIf { it.isJsonPrimitive }?.asString
            ?: throw IllegalArgumentException("Missing required string parameter: '$key'")
        if (!allowEmpty && value.isEmpty()) {
            throw IllegalArgumentException("Parameter '$key' must not be empty")
        }
        return value
    }

    private fun JsonObject.int(key: String, default: Int): Int =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() } ?: default

    private fun JsonObject.bool(key: String, default: Boolean): Boolean =
        get(key)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asBoolean }.getOrNull() } ?: default

    companion object {
        private const val MAX_READ_BYTES = 2 * 1024 * 1024L
        private const val MAX_WRITE_BYTES = 2 * 1024 * 1024
        private const val MAX_SEARCH_FILE_BYTES = 1 * 1024 * 1024L
    }
}
