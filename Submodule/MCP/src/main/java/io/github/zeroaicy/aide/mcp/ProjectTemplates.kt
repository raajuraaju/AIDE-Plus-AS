package io.github.zeroaicy.aide.mcp

import java.io.File

data class ProjectTemplateSpec(
    val id: String,
    val title: String,
    val description: String,
    val stack: String,
    val minSdk: Int = 26,
    val targetSdk: Int = 35
)

object ProjectTemplates {

    val all: List<ProjectTemplateSpec> = listOf(
        ProjectTemplateSpec(
            id = "compose-m3-empty",
            title = "Empty Activity (Compose + Material 3)",
            description = "Modern Kotlin + Jetpack Compose + Material 3 with Edge-to-Edge and Dynamic Color.",
            stack = "Kotlin / Compose / Material 3"
        ),
        ProjectTemplateSpec(
            id = "views-m3-empty",
            title = "Empty Views Activity (Material 3)",
            description = "Classic Android Studio Views template with ViewBinding, Material 3, and WindowInsets.",
            stack = "Kotlin / XML / ViewBinding / Material 3"
        ),
        ProjectTemplateSpec(
            id = "compose-bottom-nav",
            title = "Bottom Navigation (Compose)",
            description = "3-tab Material 3 NavigationBar with Home, Explore, and Settings screens.",
            stack = "Kotlin / Compose / Material 3"
        ),
        ProjectTemplateSpec(
            id = "views-bottom-nav",
            title = "Bottom Navigation (Views)",
            description = "Material 3 BottomNavigationView with fragment switching and ViewBinding.",
            stack = "Kotlin / XML / ViewBinding / Material 3"
        ),
        ProjectTemplateSpec(
            id = "compose-mvvm-list",
            title = "MVVM List App (Compose)",
            description = "Clean ViewModel + StateFlow + Repository + LazyColumn search starter.",
            stack = "Kotlin / Compose / MVVM / StateFlow"
        ),
        ProjectTemplateSpec(
            id = "rest-api-starter",
            title = "REST API Starter (OkHttp + Gson)",
            description = "Async repository with OkHttp, Gson parsing, loading/error states, and Compose UI.",
            stack = "Kotlin / Compose / OkHttp / Gson"
        )
    )

    private val packageRegex = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    private val projectNameRegex = Regex("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$")

    fun find(id: String): ProjectTemplateSpec? = all.firstOrNull { it.id == id }

    fun generate(
        workspaceRoot: File,
        templateId: String,
        projectName: String,
        packageName: String,
        appName: String = projectName
    ): List<String> {
        val spec = find(templateId)
            ?: throw IllegalArgumentException(
                "Unknown template '$templateId'. Available: ${all.joinToString { it.id }}"
            )
        val cleanProjectName = projectName.trim()
        require(projectNameRegex.matches(cleanProjectName)) {
            "Invalid projectName '$projectName'. Use letters, digits, '.', '_', or '-' (max 64 chars)."
        }
        val cleanPkg = packageName.trim()
        require(packageRegex.matches(cleanPkg)) {
            "Invalid packageName '$packageName'. Example: com.example.myapp"
        }
        val cleanAppName = appName.trim().ifBlank { cleanProjectName }
            .replace("\"", "")
            .replace("<", "")
            .replace(">", "")

        val canonicalRoot = workspaceRoot.canonicalFile
        val targetDir = File(canonicalRoot, cleanProjectName).canonicalFile
        if (!targetDir.path.startsWith(canonicalRoot.path + File.separator)) {
            throw SecurityException("Project path escapes workspace root.")
        }
        if (targetDir.exists() && targetDir.listFiles()?.isNotEmpty() == true) {
            throw IllegalArgumentException("Target directory already exists and is not empty: $cleanProjectName")
        }

        val isCompose = spec.id.startsWith("compose-") || spec.id == "rest-api-starter"
        val pkgPath = cleanPkg.replace('.', '/')
        val createdFiles = mutableListOf<String>()

        fun write(relPath: String, content: String) {
            val file = File(targetDir, relPath)
            file.parentFile?.mkdirs()
            file.writeText(content.trimStart('\n'), Charsets.UTF_8)
            createdFiles.add("$cleanProjectName/$relPath")
        }

        // Gradle root & version catalog
        write("settings.gradle.kts", settingsGradle(cleanProjectName))
        write("build.gradle.kts", rootBuildGradle(isCompose))
        write("gradle.properties", gradleProperties())
        write("gradle/libs.versions.toml", libsVersionsToml(isCompose, spec.id == "rest-api-starter"))
        write("app/build.gradle.kts", appBuildGradle(cleanPkg, spec, isCompose, spec.id == "rest-api-starter"))
        write("app/proguard-rules.pro", "# Add project-specific ProGuard/R8 rules here.\n")
        write("app/src/main/AndroidManifest.xml", androidManifest(cleanPkg, spec.id == "rest-api-starter"))
        write("app/src/main/res/values/strings.xml", stringsXml(cleanAppName))
        write("app/src/main/res/values/colors.xml", colorsXml())
        write("app/src/main/res/values/themes.xml", themesXml(cleanAppName, isCompose))
        write("app/src/main/res/values-night/themes.xml", themesNightXml(cleanAppName, isCompose))
        write("README.md", readmeMd(cleanAppName, cleanPkg, spec))

        if (isCompose) {
            write("app/src/main/java/$pkgPath/ui/theme/Theme.kt", composeThemeKt(cleanPkg))
        }

        when (spec.id) {
            "compose-m3-empty" -> {
                write("app/src/main/java/$pkgPath/MainActivity.kt", composeEmptyActivityKt(cleanPkg, cleanAppName))
            }
            "views-m3-empty" -> {
                write("app/src/main/java/$pkgPath/MainActivity.kt", viewsEmptyActivityKt(cleanPkg))
                write("app/src/main/res/layout/activity_main.xml", viewsEmptyLayoutXml(cleanAppName))
            }
            "compose-bottom-nav" -> {
                write("app/src/main/java/$pkgPath/MainActivity.kt", composeBottomNavActivityKt(cleanPkg, cleanAppName))
            }
            "views-bottom-nav" -> {
                write("app/src/main/java/$pkgPath/MainActivity.kt", viewsBottomNavActivityKt(cleanPkg))
                write("app/src/main/res/layout/activity_main.xml", viewsBottomNavLayoutXml())
                write("app/src/main/res/menu/bottom_nav_menu.xml", viewsBottomNavMenuXml())
            }
            "compose-mvvm-list" -> {
                write("app/src/main/java/$pkgPath/MainActivity.kt", composeMvvmActivityKt(cleanPkg, cleanAppName))
                write("app/src/main/java/$pkgPath/MainViewModel.kt", mvvmViewModelKt(cleanPkg))
            }
            "rest-api-starter" -> {
                write("app/src/main/java/$pkgPath/MainActivity.kt", restApiActivityKt(cleanPkg, cleanAppName))
                write("app/src/main/java/$pkgPath/ApiRepository.kt", restApiRepositoryKt(cleanPkg))
            }
        }

        return createdFiles
    }

    private fun settingsGradle(projectName: String) = """
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "$projectName"
include(":app")
"""

    private fun rootBuildGradle(isCompose: Boolean): String {
        val composeAlias = if (isCompose) "\n    alias(libs.plugins.kotlin.compose) apply false" else ""
        return """
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false$composeAlias
}
"""
    }

    private fun gradleProperties() = """
org.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8
android.useAndroidX=true
kotlin.code.style=official
android.nonTransitiveRClass=true
"""

    private fun libsVersionsToml(isCompose: Boolean, includeNetwork: Boolean): String {
        val composeVers = if (isCompose) "\ncomposeBom = \"2025.01.00\"\nactivityCompose = \"1.10.0\"\nlifecycleRuntimeCompose = \"2.8.7\"" else ""
        val netVers = if (includeNetwork) "\nokhttp = \"4.12.0\"\ngson = \"2.13.1\"" else ""
        val composeLibs = if (isCompose) """
androidx-activity-compose = { group = "androidx.activity", name = "activity-compose", version.ref = "activityCompose" }
androidx-compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
androidx-compose-ui = { group = "androidx.compose.ui", name = "ui" }
androidx-compose-ui-graphics = { group = "androidx.compose.ui", name = "ui-graphics" }
androidx-compose-ui-tooling-preview = { group = "androidx.compose.ui", name = "ui-tooling-preview" }
androidx-compose-material3 = { group = "androidx.compose.material3", name = "material3" }
androidx-lifecycle-runtime-compose = { group = "androidx.lifecycle", name = "lifecycle-runtime-compose", version.ref = "lifecycleRuntimeCompose" }
androidx-lifecycle-viewmodel-compose = { group = "androidx.lifecycle", name = "lifecycle-viewmodel-compose", version.ref = "lifecycleRuntimeCompose" }
""" else """
androidx-constraintlayout = { group = "androidx.constraintlayout", name = "constraintlayout", version.ref = "constraintlayout" }
"""
        val netLibs = if (includeNetwork) """
okhttp = { group = "com.squareup.okhttp3", name = "okhttp", version.ref = "okhttp" }
gson = { group = "com.google.code.gson", name = "gson", version.ref = "gson" }
""" else ""
        val composePlugin = if (isCompose) "\nkotlin-compose = { id = \"org.jetbrains.kotlin.plugin.compose\", version.ref = \"kotlin\" }" else ""
        val viewsVer = if (!isCompose) "\nconstraintlayout = \"2.2.2\"" else ""
        return """
[versions]
agp = "8.8.2"
kotlin = "2.1.0"
coreKtx = "1.16.0"
appcompat = "1.7.1"
material = "1.13.0"$viewsVer$composeVers$netVers

[libraries]
androidx-core-ktx = { group = "androidx.core", name = "core-ktx", version.ref = "coreKtx" }
androidx-appcompat = { group = "androidx.appcompat", name = "appcompat", version.ref = "appcompat" }
google-material = { group = "com.google.android.material", name = "material", version.ref = "material" }
$composeLibs$netLibs
[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
kotlin-android = { id = "org.jetbrains.kotlin.android", version.ref = "kotlin" }$composePlugin
"""
    }

    private fun appBuildGradle(
        pkg: String,
        spec: ProjectTemplateSpec,
        isCompose: Boolean,
        includeNetwork: Boolean
    ): String {
        val composePlugin = if (isCompose) "\n    alias(libs.plugins.kotlin.compose)" else ""
        val features = if (isCompose) "compose = true" else "viewBinding = true"
        val deps = buildString {
            appendLine("    implementation(libs.androidx.core.ktx)")
            appendLine("    implementation(libs.androidx.appcompat)")
            appendLine("    implementation(libs.google.material)")
            if (isCompose) {
                appendLine("    implementation(libs.androidx.activity.compose)")
                appendLine("    implementation(platform(libs.androidx.compose.bom))")
                appendLine("    implementation(libs.androidx.compose.ui)")
                appendLine("    implementation(libs.androidx.compose.ui.graphics)")
                appendLine("    implementation(libs.androidx.compose.ui.tooling.preview)")
                appendLine("    implementation(libs.androidx.compose.material3)")
                appendLine("    implementation(libs.androidx.lifecycle.runtime.compose)")
                appendLine("    implementation(libs.androidx.lifecycle.viewmodel.compose)")
            } else {
                appendLine("    implementation(libs.androidx.constraintlayout)")
            }
            if (includeNetwork) {
                appendLine("    implementation(libs.okhttp)")
                appendLine("    implementation(libs.gson)")
            }
        }
        return """
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)$composePlugin
}

android {
    namespace = "$pkg"
    compileSdk = ${spec.targetSdk}

    defaultConfig {
        applicationId = "$pkg"
        minSdk = ${spec.minSdk}
        targetSdk = ${spec.targetSdk}
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        $features
    }
}

dependencies {
$deps}
"""
    }

    private fun androidManifest(pkg: String, needsInternet: Boolean): String {
        val internetPerm = if (needsInternet) {
            "    <uses-permission android:name=\"android.permission.INTERNET\" />\n\n"
        } else ""
        return """
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

$internetPerm    <application
        android:allowBackup="true"
        android:label="@string/app_name"
        android:supportsRtl="true"
        android:theme="@style/Theme.App">
        <activity
            android:name=".MainActivity"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>

</manifest>
"""
    }

    private fun stringsXml(appName: String) = """
<resources>
    <string name="app_name">$appName</string>
</resources>
"""

    private fun colorsXml() = """
<resources>
    <color name="brand_primary">#355CE0</color>
    <color name="brand_on_primary">#FFFFFF</color>
    <color name="brand_surface_light">#F8F9FD</color>
    <color name="brand_surface_dark">#111318</color>
</resources>
"""

    private fun themesXml(appName: String, isCompose: Boolean): String {
        val parent = if (isCompose) "Theme.Material3.DayNight.NoActionBar" else "Theme.Material3.DayNight.NoActionBar"
        return """
<resources>
    <style name="Theme.App" parent="$parent">
        <item name="colorPrimary">@color/brand_primary</item>
        <item name="colorOnPrimary">@color/brand_on_primary</item>
    </style>
</resources>
"""
    }

    private fun themesNightXml(appName: String, isCompose: Boolean) = themesXml(appName, isCompose)

    private fun composeThemeKt(pkg: String) = """
package $pkg.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LightColors = lightColorScheme(
    primary = Color(0xFF355CE0),
    onPrimary = Color.White,
    background = Color(0xFFF8F9FD),
    surface = Color(0xFFF8F9FD)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB6C4FF),
    onPrimary = Color(0xFF002A96),
    background = Color(0xFF111318),
    surface = Color(0xFF111318)
)

@Composable
fun AppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
"""

    private fun composeEmptyActivityKt(pkg: String, appName: String) = """
package $pkg

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import $pkg.ui.theme.AppTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    HomeScreen(
                        title = "$appName",
                        modifier = Modifier.padding(innerPadding)
                    )
                }
            }
        }
    }
}

@Composable
fun HomeScreen(title: String, modifier: Modifier = Modifier) {
    var count by remember { mutableIntStateOf(0) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text = title, style = MaterialTheme.typography.headlineMedium)
        Text(
            text = "Built with Jetpack Compose & Material 3",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Button(onClick = { count++ }) {
            Text(text = if (count == 0) "Get Started" else "Tapped ${'$'}count times")
        }
    }
}
"""

    private fun viewsEmptyActivityKt(pkg: String) = """
package $pkg

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import $pkg.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        var count = 0
        binding.actionButton.setOnClickListener {
            count++
            binding.subtitleText.text = "Tapped ${'$'}count times"
        }
    }
}
"""

    private fun viewsEmptyLayoutXml(appName: String) = """
<?xml version="1.0" encoding="utf-8"?>
<androidx.constraintlayout.widget.ConstraintLayout
    xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:padding="24dp">

    <TextView
        android:id="@+id/titleText"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:text="$appName"
        android:textAppearance="?attr/textAppearanceHeadlineMedium"
        app:layout_constraintBottom_toTopOf="@id/subtitleText"
        app:layout_constraintEnd_toEndOf="parent"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintTop_toTopOf="parent"
        app:layout_constraintVertical_chainStyle="packed" />

    <TextView
        android:id="@+id/subtitleText"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginTop="8dp"
        android:text="Material 3 + ViewBinding + Edge-to-Edge"
        android:textAppearance="?attr/textAppearanceBodyMedium"
        app:layout_constraintBottom_toTopOf="@id/actionButton"
        app:layout_constraintEnd_toEndOf="parent"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintTop_toBottomOf="@id/titleText" />

    <com.google.android.material.button.MaterialButton
        android:id="@+id/actionButton"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginTop="20dp"
        android:text="Get Started"
        app:layout_constraintBottom_toBottomOf="parent"
        app:layout_constraintEnd_toEndOf="parent"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintTop_toBottomOf="@id/subtitleText" />

</androidx.constraintlayout.widget.ConstraintLayout>
"""

    private fun composeBottomNavActivityKt(pkg: String, appName: String) = """
package $pkg

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import $pkg.ui.theme.AppTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                BottomNavApp("$appName")
            }
        }
    }
}

@Composable
fun BottomNavApp(appName: String) {
    val tabs = listOf("Home", "Explore", "Settings")
    var selected by remember { mutableIntStateOf(0) }

    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { index, label ->
                    NavigationBarItem(
                        selected = selected == index,
                        onClick = { selected = index },
                        icon = { Text(label.take(1)) },
                        label = { Text(label) }
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "${'$'}appName — ${'$'}{tabs[selected]}",
                style = MaterialTheme.typography.headlineSmall
            )
        }
    }
}
"""

    private fun viewsBottomNavActivityKt(pkg: String) = """
package $pkg

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import $pkg.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            binding.tabLabel.text = item.title
            true
        }
    }
}
"""

    private fun viewsBottomNavLayoutXml() = """
<?xml version="1.0" encoding="utf-8"?>
<androidx.constraintlayout.widget.ConstraintLayout
    xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:app="http://schemas.android.com/apk/res-auto"
    android:layout_width="match_parent"
    android:layout_height="match_parent">

    <TextView
        android:id="@+id/tabLabel"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:text="Home"
        android:textAppearance="?attr/textAppearanceHeadlineSmall"
        app:layout_constraintBottom_toTopOf="@id/bottomNav"
        app:layout_constraintEnd_toEndOf="parent"
        app:layout_constraintStart_toStartOf="parent"
        app:layout_constraintTop_toTopOf="parent" />

    <com.google.android.material.bottomnavigation.BottomNavigationView
        android:id="@+id/bottomNav"
        android:layout_width="0dp"
        android:layout_height="wrap_content"
        app:layout_constraintBottom_toBottomOf="parent"
        app:layout_constraintEnd_toEndOf="parent"
        app:layout_constraintStart_toStartOf="parent"
        app:menu="@menu/bottom_nav_menu" />

</androidx.constraintlayout.widget.ConstraintLayout>
"""

    private fun viewsBottomNavMenuXml() = """
<?xml version="1.0" encoding="utf-8"?>
<menu xmlns:android="http://schemas.android.com/apk/res/android">
    <item android:id="@+id/nav_home" android:title="Home" />
    <item android:id="@+id/nav_explore" android:title="Explore" />
    <item android:id="@+id/nav_settings" android:title="Settings" />
</menu>
"""

    private fun mvvmViewModelKt(pkg: String) = """
package $pkg

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ItemUi(val id: Int, val title: String, val subtitle: String)

data class MainUiState(
    val query: String = "",
    val items: List<ItemUi> = listOf(
        ItemUi(1, "Material 3 Theme", "Dynamic color + Edge-to-Edge"),
        ItemUi(2, "MVVM Architecture", "ViewModel + immutable StateFlow"),
        ItemUi(3, "Modern Gradle Setup", "Version Catalog (libs.versions.toml)")
    )
) {
    val filteredItems: List<ItemUi>
        get() = if (query.isBlank()) items else items.filter {
            it.title.contains(query, ignoreCase = true) ||
                it.subtitle.contains(query, ignoreCase = true)
        }
}

class MainViewModel : ViewModel() {
    private val _state = MutableStateFlow(MainUiState())
    val state: StateFlow<MainUiState> = _state.asStateFlow()

    fun onQueryChange(query: String) {
        _state.update { it.copy(query = query) }
    }

    fun addItem(title: String) {
        if (title.isBlank()) return
        _state.update { current ->
            val nextId = (current.items.maxOfOrNull { it.id } ?: 0) + 1
            current.copy(items = current.items + ItemUi(nextId, title.trim(), "Created locally"))
        }
    }
}
"""

    private fun composeMvvmActivityKt(pkg: String, appName: String) = """
package $pkg

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import $pkg.ui.theme.AppTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                MvvmScreen("$appName")
            }
        }
    }
}

@Composable
fun MvvmScreen(title: String, vm: MainViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = { vm.addItem("New Item ${'$'}{state.items.size + 1}") }) {
                Text("+")
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(
                value = state.query,
                onValueChange = vm::onQueryChange,
                label = { Text("Search") },
                modifier = Modifier.fillMaxWidth()
            )
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.filteredItems, key = { it.id }) { item ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(text = item.title, style = MaterialTheme.typography.titleMedium)
                            Text(text = item.subtitle, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}
"""

    private fun restApiRepositoryKt(pkg: String) = """
package $pkg

import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class RepoSummary(val name: String, val description: String?)

class ApiRepository {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
    private val gson = Gson()

    suspend fun fetchSample(url: String): Result<RepoSummary> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    error("HTTP ${'$'}{response.code}: ${'$'}{response.message}")
                }
                val body = response.body?.string().orEmpty()
                gson.fromJson(body, RepoSummary::class.java)
            }
        }
    }
}
"""

    private fun restApiActivityKt(pkg: String, appName: String) = """
package $pkg

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import $pkg.ui.theme.AppTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                RestApiScreen("$appName")
            }
        }
    }
}

@Composable
fun RestApiScreen(title: String) {
    val repo = remember { ApiRepository() }
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Tap Fetch to test OkHttp + Gson") }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text = title, style = MaterialTheme.typography.headlineMedium)
            if (loading) {
                CircularProgressIndicator()
            } else {
                Text(text = status, style = MaterialTheme.typography.bodyMedium)
            }
            Button(
                enabled = !loading,
                onClick = {
                    loading = true
                    scope.launch {
                        val res = repo.fetchSample("https://api.github.com/repos/ZeroAicy/AIDE-Plus-AS")
                        status = res.fold(
                            onSuccess = { "${'$'}{it.name}: ${'$'}{it.description ?: "No description"}" },
                            onFailure = { "Error: ${'$'}{it.message}" }
                        )
                        loading = false
                    }
                }
            ) {
                Text("Fetch Data")
            }
        }
    }
}
"""

    private fun readmeMd(appName: String, pkg: String, spec: ProjectTemplateSpec) = """
# $appName

Generated by **AIDE+ Modern Templates** (via MCP / AI Studio Hub).

- **Template**: `${spec.id}` — ${spec.title}
- **Package**: `$pkg`
- **Stack**: ${spec.stack}
- **SDK**: `minSdk ${spec.minSdk}`, `targetSdk ${spec.targetSdk}`
"""
}
