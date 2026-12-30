import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Identify the checked-out source in both CI and local debug builds.
val debugCommit = providers.exec {
    workingDir(rootProject.projectDir)
    commandLine("git", "rev-parse", "--short=8", "HEAD")
}.standardOutput.asText.map { it.trim() }
val debugVersionName = debugCommit.map { "debug-$it" }

// The native asset is the canonical input; package it without a second tracked copy.
abstract class FilmAssetsTask : DefaultTask() {
    @get:InputFile abstract val sourceFile: RegularFileProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @TaskAction fun copyAsset() {
        val target = outputDirectory.file("spektrafilm/SpektraHanatos2025Spectra.f32").get().asFile
        target.parentFile.mkdirs()
        sourceFile.get().asFile.copyTo(target, overwrite = true)
    }
}
val filmAssets = tasks.register<FilmAssetsTask>("generateFilmAssets") {
    sourceFile.set(rootProject.layout.projectDirectory.file("native/spektrafilm/assets/SpektraHanatos2025Spectra.f32"))
    outputDirectory.set(layout.buildDirectory.dir("generated/filmAssets"))
}
// The settings search index is generated from the settings sources at build time, so options added to a
// settings page are searchable with no change elsewhere. It reads every row title literal a settings page shows
// (title = "...", label = "...", or the first argument of the row composables), follows the calls from each page
// composable (SettingsSections.kt) and the page links (OpenSection / HubRow / home entries) to build the path.
abstract class SettingsSearchIndexTask : DefaultTask() {
    @get:InputDirectory abstract val sourceDirectory: DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    private class Fn(val name: String, val body: String)

    @TaskAction fun generate() {
        val files = sourceDirectory.get().asFile.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val functions = HashMap<String, MutableList<Fn>>()
        var sectionsSource = ""
        var modelsSource = ""
        for (file in files) {
            val text = stripComments(file.readText())
            if (file.name == "SettingsSections.kt") sectionsSource = text
            if (file.name == "SettingsModels.kt") modelsSource = text
            for (fn in parseFunctions(text)) functions.getOrPut(fn.name) { mutableListOf() }.add(fn)
        }
        val sectionTitles = LinkedHashMap<String, String>()
        Regex("""enum class SettingsSection\(val title: String\)\s*\{([^}]*)\}""").find(modelsSource)?.let { m ->
            Regex("""(\w+)\("([^"]*)"\)""").findAll(m.groupValues[1]).forEach { sectionTitles[it.groupValues[1]] = it.groupValues[2] }
        }
        check(sectionTitles.isNotEmpty()) { "SettingsSection enum not found" }
        // Page composable of each section: the first call in its `SettingsSection.X -> { ... }` branch.
        val pageOf = LinkedHashMap<String, String>()
        Regex("""SettingsSection\.(\w+)\s*->\s*\{\s*(\w+)\(""").findAll(sectionsSource).forEach {
            pageOf[it.groupValues[1]] = it.groupValues[2]
        }
        check(pageOf.isNotEmpty()) { "SettingsSectionContent branches not found" }

        val callRegex = Regex("""\b([A-Za-z_]\w*)\s*(?:<[^<>()]*>)?\s*\(""")
        fun closure(root: String): List<Fn> {
            val seen = HashSet<String>()
            val out = ArrayList<Fn>()
            val queue = ArrayDeque(listOf(root))
            while (queue.isNotEmpty()) {
                val name = queue.removeFirst()
                if (!seen.add(name)) continue
                val defs = functions[name] ?: continue
                for (fn in defs) {
                    out.add(fn)
                    callRegex.findAll(fn.body).forEach { call ->
                        val callee = call.groupValues[1]
                        // Another page's composable is that page's options, not this one's.
                        if (callee != name && callee in functions && callee !in pageOf.values) queue.add(callee)
                    }
                }
            }
            return out
        }

        val linkRegex = Regex("""SettingsSection\.(\w+)""")
        val homeRegex = Regex("""SettingsHomeEntry\(\s*SettingsSection\.(\w+)""")
        val titleRegexes = listOf(
            Regex("""\b(?:title|label)\s*=\s*"((?:[^"\\$]|\\[^$])*)""""),
            Regex("""\b(?:[A-Z]\w*Row|SettingsGroup)\(\s*"((?:[^"\\$]|\\[^$])*)"""")
        )

        // Page paths, breadth first from the home page.
        val homeBody = functions["SettingsHome"]?.joinToString("\n") { it.body } ?: error("SettingsHome not found")
        val path = LinkedHashMap<String, List<String>>()
        val queue = ArrayDeque<String>()
        homeRegex.findAll(homeBody).forEach { val s = it.groupValues[1]; if (s !in path) { path[s] = listOf(s); queue.add(s) } }
        val pageFunctions = HashMap<String, List<Fn>>()
        while (queue.isNotEmpty()) {
            val section = queue.removeFirst()
            val page = pageOf[section] ?: continue
            val fns = closure(page)
            pageFunctions[section] = fns
            for (fn in fns) linkRegex.findAll(fn.body).forEach {
                val target = it.groupValues[1]
                if (target in sectionTitles && target in pageOf && target !in path) {
                    path[target] = path.getValue(section) + target
                    queue.add(target)
                }
            }
        }

        // A row named like a page (a hub's link, a page's own group) is found as that page.
        val pageTitles = path.keys.map { sectionTitles.getValue(it).lowercase() }.toSet()
        val rows = LinkedHashSet<List<String>>()
        for ((section, sections) in path) {
            val where = sections.joinToString(" › ") { sectionTitles.getValue(it) }
            rows.add(listOf(sectionTitles.getValue(section), section, sections.dropLast(1).joinToString(" › ") { sectionTitles.getValue(it) }))
            for (fn in pageFunctions[section].orEmpty()) for (regex in titleRegexes) regex.findAll(fn.body).forEach {
                val title = it.groupValues[1].trim()
                // Skips code identifiers (camelCase) and one-letter labels.
                val identifier = Regex("[a-z]+[A-Z]\\w*").matches(title)
                if (title.length >= 2 && title.any { c -> c.isLetter() } && !identifier && title.lowercase() !in pageTitles) {
                    rows.add(listOf(title, section, where))
                }
            }
        }

        val out = StringBuilder()
        out.append("package com.rawr.camera.settings.ui;\n\n")
        out.append("// Generated by the generateSettingsSearchIndex task from the settings sources. Do not edit.\n")
        out.append("final class SettingsSearchIndexData {\n    private SettingsSearchIndexData() {}\n\n")
        out.append("    /** Rows of {title, SettingsSection name, page path}. */\n")
        out.append("    static final String[][] ENTRIES = {\n")
        for (row in rows) out.append("        {").append(row.joinToString(", ") { javaString(it) }).append("},\n")
        out.append("    };\n}\n")
        val target = outputDirectory.file("com/rawr/camera/settings/ui/SettingsSearchIndexData.java").get().asFile
        target.parentFile.mkdirs()
        target.writeText(out.toString())
    }

    private fun javaString(value: String): String {
        val sb = StringBuilder("\"")
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                // Kotlin escapes \" \\ \n \t \uXXXX are valid Java; \' too.
                sb.append(c).append(value[i + 1]); i += 2; continue
            }
            if (c.code < 0x20 || c.code > 0x7e) sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            i++
        }
        return sb.append('"').toString()
    }

    private fun stripComments(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        var inString = false
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                sb.append(c)
                if (c == '\\' && i + 1 < text.length) { sb.append(text[i + 1]); i += 2; continue }
                if (c == '"') inString = false
                i++
                continue
            }
            if (c == '"') { inString = true; sb.append(c); i++; continue }
            if (c == '/' && i + 1 < text.length && text[i + 1] == '/') {
                while (i < text.length && text[i] != '\n') i++
                continue
            }
            if (c == '/' && i + 1 < text.length && text[i + 1] == '*') {
                val end = text.indexOf("*/", i + 2)
                i = if (end < 0) text.length else end + 2
                continue
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    // Index just past the string starting at [start] (a '"'), skipping templates such as "${if (a) "x" else "y"}".
    private fun skipString(text: String, start: Int): Int {
        val raw = text.startsWith("\"\"\"", start)
        var i = start + if (raw) 3 else 1
        while (i < text.length) {
            val c = text[i]
            if (!raw && c == '\\') { i += 2; continue }
            if (raw && text.startsWith("\"\"\"", i)) return i + 3
            if (!raw && c == '"') return i + 1
            if (c == '$' && i + 1 < text.length && text[i + 1] == '{') { i = skipBlock(text, i + 1); continue }
            i++
        }
        return text.length
    }

    // Index just past the block whose opening bracket is at [open].
    private fun skipBlock(text: String, open: Int): Int {
        val opening = text[open]
        val closing = if (opening == '{') '}' else ')'
        var depth = 0
        var i = open
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> { i = skipString(text, i); continue }
                c == '\'' && i + 2 < text.length -> {
                    // Char literal: '{', '"', '\n'.
                    val end = text.indexOf('\'', i + if (text[i + 1] == '\\') 3 else 2)
                    if (end in (i + 2)..(i + 8)) { i = end + 1; continue }
                }
                c == opening -> depth++
                c == closing -> { depth--; if (depth == 0) return i + 1 }
            }
            i++
        }
        return text.length
    }

    private fun parseFunctions(text: String): List<Fn> {
        val out = ArrayList<Fn>()
        val header = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""")
        var from = 0
        while (true) {
            val m = header.find(text, from) ?: break
            val paramsEnd = skipBlock(text, m.range.last)
            var i = paramsEnd
            // Skip a return type up to the body.
            while (i < text.length && text[i] != '{' && text[i] != '=' && text[i] != '\n') i++
            if (i < text.length && text[i] == '{') {
                val end = skipBlock(text, i)
                out.add(Fn(m.groupValues[1], text.substring(i, end)))
                from = i + 1 // nested local functions are found too
            } else {
                from = paramsEnd
            }
        }
        return out
    }
}
val settingsSearchIndex = tasks.register<SettingsSearchIndexTask>("generateSettingsSearchIndex") {
    sourceDirectory.set(layout.projectDirectory.dir("src/main/kotlin/com/rawr/camera/settings"))
    outputDirectory.set(layout.buildDirectory.dir("generated/settingsSearch"))
}
androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.outputs.forEach { it.versionName.set(debugVersionName) }
    }
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(filmAssets, FilmAssetsTask::outputDirectory)
        variant.sources.java?.addGeneratedSourceDirectory(settingsSearchIndex, SettingsSearchIndexTask::outputDirectory)
    }
}

android {
    namespace = "com.rawr.camera"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.rawr.camera"
        minSdk = 33
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += "arm64-v8a" }
        targetSdk = 36
        versionCode = 28
        versionName = "0.5.1"
    }

    ndkVersion = "29.0.14206865"

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions { unitTests.isIncludeAndroidResources = true }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets {
        // Register Kotlin directories in the Android source model used by AGP and IDEs.
        getByName("main").java.srcDir("src/main/kotlin")
        getByName("debug").java.srcDir("src/debug/kotlin")
        getByName("test").java.srcDir("src/test/kotlin")
        getByName("test").java.srcDir("src/uiTest/kotlin")
        getByName("androidTest").java.srcDirs("src/androidTest/kotlin", "src/uiTest/kotlin")
        // Preview/test fixtures belong in debug builds, never in the release APK. Release unit
        // tests compile the same sources directly because they do not inherit the debug variant.
        getByName("debug").java.srcDir("src/fixtures/kotlin")
        getByName("testRelease").java.srcDir("src/fixtures/kotlin")
        maybeCreate("testBenchmark").java.srcDir("src/fixtures/kotlin")
    }

    // Lowest precedence: the git-ignored signing/release.properties (keystore path relative to the repo root).
    val localSigning = Properties().apply {
        rootProject.file("signing/release.properties").takeIf { it.isFile }?.reader()?.use { load(it) }
    }
    val releaseSigning = listOf("STORE_FILE", "STORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD").associateWith { key ->
        providers.gradleProperty("rawr.signing.$key").orElse(providers.environmentVariable("RAWR_SIGNING_$key")).orNull
            ?: localSigning.getProperty("rawr.signing.$key")
    }
    require(releaseSigning.values.all { it == null } || releaseSigning.values.all { !it.isNullOrBlank() }) {
        "Provide all four RAWR_SIGNING_* values, or none for an unsigned release."
    }
    if (releaseSigning.values.all { it != null }) {
        signingConfigs.create("release") {
            storeFile = rootProject.file(requireNotNull(releaseSigning["STORE_FILE"]))
            storePassword = releaseSigning["STORE_PASSWORD"]
            keyAlias = releaseSigning["KEY_ALIAS"]
            keyPassword = releaseSigning["KEY_PASSWORD"]
        }
    }

    // X14U build: one fixed debug key so every CI build installs over the previous one.
    signingConfigs.getByName("debug") {
        storeFile = file("x14u-debug.keystore")
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
    }

    buildTypes {
        debug {
            // X14U build: its own app (installs beside Rawr and Rawr Debug).
            applicationIdSuffix = ".x14u"
            resValue("string", "app_name", "Rawr X14U")
            // Native EXIF Software tag; must match BuildConfig.VERSION_NAME.
            externalNativeBuild { cmake { arguments += "-DRAWR_VERSION_NAME=${debugVersionName.get()}" } }
        }
        release {
            externalNativeBuild { cmake { arguments += "-DRAWR_VERSION_NAME=${defaultConfig.versionName}" } }
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            ndk.debugSymbolLevel = "SYMBOL_TABLE"
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        create("benchmark") {
            initWith(getByName("release"))
            applicationIdSuffix = ".benchmark"
            resValue("string", "app_name", "Rawr Benchmark")
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    packaging {
        // Keep dependency license metadata in the APK (Apache-2.0 requires the
        // license and notices be redistributed). pickFirsts keeps one copy to
        // avoid duplicate-resource merge failures, rather than dropping them.
        resources.pickFirsts += "/META-INF/{AL2.0,LGPL2.1}"
        // libadrenotools locates its hook .so files through ApplicationInfo.nativeLibraryDir.
        // They must be extracted there rather than loaded directly from the APK.
        jniLibs.useLegacyPackaging = true
    }
    // Film lookup tables are opened with AAssetManager.openFd and must remain uncompressed.
    androidResources { noCompress += "f32" }

    lint {
        abortOnError = true
        warningsAsErrors = true
        checkReleaseBuilds = true
        // This app intentionally supports arm64 phones; dependency upgrades are reviewed separately.
        disable += setOf("ChromeOsAbiSupport", "GradleDependency")
    }
}

kotlin {
    jvmToolchain(17)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(project(":doom"))
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.datastore:datastore-preferences:1.2.1")
    implementation("androidx.media3:media3-muxer:1.10.0")
    implementation("sh.calvin.reorderable:reorderable:3.0.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation(kotlin("test"))
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.05.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    // Exercise portable capture/renderer recipes on the JVM rather than Android stub methods.
    testImplementation("org.json:json:20260719")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

// Keep Java compilation as strict as Kotlin compilation. There are currently no Java sources,
// but this protects future Android/application adapters from introducing unchecked warnings.
tasks.withType<org.gradle.api.tasks.compile.JavaCompile>().configureEach {
    // AGP's generated BuildConfig starts with a file-level documentation comment,
    // which javac 23+ reports as dangling. Keep user Java strict while excluding that
    // generated-source-only diagnostic only on compilers that recognize the lint key.
    val allLint = if (JavaVersion.current().isCompatibleWith(JavaVersion.VERSION_23)) {
        "-Xlint:all,-dangling-doc-comments"
    } else {
        "-Xlint:all"
    }
    options.compilerArgs.addAll(listOf(allLint, "-Werror"))
}

// AgxPresetSyncTest reads the native AgX preset table; rerun it when the header changes.
tasks.withType<Test>().configureEach {
    inputs.file(rootProject.file("native/tonemap_engine/include/tonemap/Agx.h"))
        .withPropertyName("agxPresetHeader").withPathSensitivity(PathSensitivity.RELATIVE)
}

// Kotlin LSP's Android importer reads generated source providers and javac arguments.
// Its prepare task currently misses BuildConfig and nested test preparation (upstream #253).
// Wire the producers into that task only during language-server import; ordinary Gradle
// builds retain their task graph, and the editor keeps both main and test source sets.
if (providers.systemProperty("com.jetbrains.ls.imports.gradle").orNull == "true") {
    tasks.matching { it.name == "prepareKotlinIdeaImport" }.configureEach {
        dependsOn(tasks.matching {
            (it.name.startsWith("generate") && it.name.endsWith("BuildConfig")) ||
                it.name.startsWith("javaPreCompile") ||
                (it.name.startsWith("process") && it.name.endsWith("Resources"))
        })
    }
}
