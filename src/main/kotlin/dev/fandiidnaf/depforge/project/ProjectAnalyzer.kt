package dev.fandiidnaf.depforge.project

import dev.fandiidnaf.depforge.catalog.AliasNormalizer
import dev.fandiidnaf.depforge.catalog.VersionCatalogEngine
import dev.fandiidnaf.depforge.catalog.VersionCatalogModel
import dev.fandiidnaf.depforge.model.BuildScriptDsl
import dev.fandiidnaf.depforge.model.CustomMavenRepo
import dev.fandiidnaf.depforge.model.DeclaredDependency
import dev.fandiidnaf.depforge.model.DeclaredPlugin
import dev.fandiidnaf.depforge.model.ModuleInfo
import dev.fandiidnaf.depforge.model.ModuleType
import dev.fandiidnaf.depforge.model.ProjectConstraints
import dev.fandiidnaf.depforge.model.ProjectSnapshot
import java.io.File
import java.util.Properties

object ProjectAnalyzer {

    private val includeCallRegex = Regex("""include\s*\(([^)]+)\)|include\s+([^\n\r]+)""")
    private val stringLiteralRegex = Regex("""["']([^"']+)["']""")
    private val projectDirRegex = Regex("""project\s*\(\s*["'](:[^"']+)["']\s*\)\.projectDir\s*=\s*(?:file|File)\s*\(\s*["']([^"']+)["']\s*\)""")
    private val includeBuildRegex = Regex("""includeBuild\s*\(\s*["']([^"']+)["']\s*\)""")
    private val mavenUrlRegex = Regex("""maven\s*(?:\(\s*(?:url\s*=\s*)?["']([^"']+)["']\s*\)|\{\s*url\s*(?:=|\s)\s*(?:uri\s*\(\s*)?["']([^"']+)["']\s*\)?\s*})""")
    private val tomlPathRegex = Regex("""from\s*\(\s*files\s*\(\s*["']([^"']+)["']\s*\)\s*\)""")

    private val aliasPluginRegex = Regex("""alias\s*\(\s*libs\.plugins\.([A-Za-z0-9_.-]+)\s*\)(.*)""")
    private val idPluginRegex = Regex("""id\s*(?:\(\s*["']([^"']+)["']\s*\)|["']([^"']+)["'])(?:\s+version\s*\(?\s*["']([^"']+)["']\s*\)?)?(.*)""")

    private val depLineRegex = Regex("""^\s*([A-Za-z0-9_]+)\s*(?:\((.+)\)|(.+))\s*$""")
    private val platformArgRegex = Regex("""^platform\s*\((.+)\)$""")
    private val libsAccessorRegex = Regex("""^libs\.([A-Za-z0-9_.-]+)$""")
    private val mavenCoordRegex = Regex("""^["']([^"':]+):([^"':]+)(?::([^"']+))?["']$""")

    private val compileSdkRegex = Regex("""compileSdk\s*(?:=|\s)\s*(\d+)""")
    private val minSdkRegex = Regex("""minSdk\s*(?:=|\s)\s*(\d+)""")
    private val targetSdkRegex = Regex("""targetSdk\s*(?:=|\s)\s*(\d+)""")
    private val jvmTargetRegex = Regex("""(?:jvmTarget|JvmTarget\.JVM_|JavaVersion\.VERSION_)(\d+(?:_\d+)?)""")

    fun analyze(rootDir: File): ProjectSnapshot {
        val settingsFile = findBuildFile(rootDir, "settings.gradle.kts", "settings.gradle")
        val settingsContent = settingsFile?.readText().orEmpty()

        val catalogFile = resolveCatalogFile(rootDir, settingsContent)
        val catalogModel = if (catalogFile != null && catalogFile.exists()) {
            VersionCatalogEngine.parse(catalogFile.readText())
        } else {
            VersionCatalogModel()
        }

        val customRepos = parseCustomRepositories(settingsContent)
        val rootBuildFile = findBuildFile(rootDir, "build.gradle.kts", "build.gradle")
        val rootModuleInfo = rootBuildFile?.let {
            parseModule(":", rootDir.name, rootDir, it, catalogModel, isRoot = true)
        }

        val moduleSpecs = discoverModules(rootDir, settingsContent)
        val modules = mutableListOf<ModuleInfo>()
        for ((gradlePath, dir) in moduleSpecs) {
            val buildFile = findBuildFile(dir, "build.gradle.kts", "build.gradle") ?: continue
            modules.add(parseModule(gradlePath, dir.name, dir, buildFile, catalogModel, isRoot = false))
        }

        // Also include build-logic / buildSrc subprojects if present
        listOf("build-logic", "buildSrc").forEach { specialName ->
            val specialDir = File(rootDir, specialName)
            if (specialDir.isDirectory) {
                specialDir.walkTopDown().maxDepth(3)
                    .filter { it.isFile && (it.name == "build.gradle.kts" || it.name == "build.gradle") }
                    .forEach { buildFile ->
                        val dir = buildFile.parentFile
                        val rel = dir.relativeTo(rootDir).path.replace(File.separatorChar, ':')
                        val path = ":$rel"
                        if (modules.none { it.buildFilePath == buildFile.absolutePath }) {
                            modules.add(parseModule(path, dir.name, dir, buildFile, catalogModel, isRoot = false, isBuildLogic = true))
                        }
                    }
            }
        }

        val allRepos = (customRepos + modules.flatMap {
            parseCustomRepositories(File(it.buildFilePath).readText())
        } + (rootBuildFile?.let { parseCustomRepositories(it.readText()) } ?: emptyList()))
            .distinctBy { it.url.trimEnd('/') }

        val constraints = extractConstraints(rootDir, catalogModel, rootModuleInfo, modules, catalogFile != null && catalogFile.exists())

        return ProjectSnapshot(
            rootDir = rootDir.absolutePath,
            rootBuildFile = rootModuleInfo,
            settingsFilePath = settingsFile?.absolutePath,
            versionCatalogPath = catalogFile?.absolutePath,
            customRepositories = allRepos,
            modules = modules.sortedBy { it.gradlePath },
            constraints = constraints
        )
    }

    private fun resolveCatalogFile(rootDir: File, settingsContent: String): File? {
        val customPath = tomlPathRegex.find(settingsContent)?.groupValues?.get(1)
        if (!customPath.isNullOrBlank()) {
            val f = File(rootDir, customPath)
            if (f.exists()) return f
        }
        val defaultToml = File(rootDir, "gradle/libs.versions.toml")
        return if (defaultToml.exists()) defaultToml else null
    }

    private fun discoverModules(rootDir: File, settingsContent: String): List<Pair<String, File>> {
        val result = linkedMapOf<String, File>()
        val customDirs = mutableMapOf<String, File>()

        projectDirRegex.findAll(settingsContent).forEach { match ->
            val path = match.groupValues[1]
            val relDir = match.groupValues[2]
            customDirs[path] = File(rootDir, relDir)
        }

        includeCallRegex.findAll(settingsContent).forEach { match ->
            val args = match.groupValues[1].ifBlank { match.groupValues[2] }
            stringLiteralRegex.findAll(args).forEach { strMatch ->
                val rawPath = strMatch.groupValues[1].trim()
                if (rawPath.isNotBlank()) {
                    val normalizedPath = if (rawPath.startsWith(":")) rawPath else ":$rawPath"
                    val dir = customDirs[normalizedPath] ?: File(rootDir, normalizedPath.removePrefix(":").replace(':', File.separatorChar))
                    if (dir.isDirectory) {
                        result[normalizedPath] = dir
                    }
                }
            }
        }

        includeBuildRegex.findAll(settingsContent).forEach { match ->
            val buildDir = File(rootDir, match.groupValues[1])
            if (buildDir.isDirectory) {
                val buildFile = findBuildFile(buildDir, "build.gradle.kts", "build.gradle")
                if (buildFile != null) {
                    result[":${buildDir.name}"] = buildDir
                }
            }
        }

        return result.entries.map { it.key to it.value }
    }

    fun parseCustomRepositories(content: String): List<CustomMavenRepo> {
        val repos = mutableListOf<CustomMavenRepo>()
        mavenUrlRegex.findAll(content).forEach { m ->
            val url = m.groupValues[1].ifBlank { m.groupValues[2] }.trim()
            if (url.startsWith("http://") || url.startsWith("https://")) {
                val host = url.removePrefix("https://").removePrefix("http://").substringBefore('/')
                repos.add(CustomMavenRepo(name = host, url = url))
            }
        }
        return repos.distinctBy { it.url.trimEnd('/') }
    }

    private fun parseModule(
        gradlePath: String,
        name: String,
        dir: File,
        buildFile: File,
        catalog: VersionCatalogModel,
        isRoot: Boolean,
        isBuildLogic: Boolean = false
    ): ModuleInfo {
        val content = buildFile.readText()
        val dsl = if (buildFile.name.endsWith(".kts")) BuildScriptDsl.KOTLIN_DSL else BuildScriptDsl.GROOVY_DSL
        val plugins = parseDeclaredPlugins(content, catalog)
        val type = detectModuleType(content, plugins, isRoot, isBuildLogic)
        val sourceSets = if (type == ModuleType.KMP) detectKmpSourceSets(content, dir) else emptyList()
        val dependencies = parseDeclaredDependencies(content, catalog)

        return ModuleInfo(
            gradlePath = gradlePath,
            name = name,
            dirPath = dir.absolutePath,
            buildFilePath = buildFile.absolutePath,
            dsl = dsl,
            type = type,
            sourceSets = sourceSets,
            appliedPlugins = plugins,
            declaredDependencies = dependencies
        )
    }

    private fun detectModuleType(
        content: String,
        plugins: List<DeclaredPlugin>,
        isRoot: Boolean,
        isBuildLogic: Boolean
    ): ModuleType {
        if (isBuildLogic) return ModuleType.CONVENTION_PLUGIN
        val pluginIds = plugins.filterNot { it.applyFalse }.mapNotNull { it.pluginId?.lowercase() }.toSet()
        val aliases = plugins.filterNot { it.applyFalse }.mapNotNull { it.catalogAlias?.lowercase() }.toSet()

        if (isRoot && !content.contains("android {") && !content.contains("kotlin {") &&
            plugins.isNotEmpty() && plugins.all { it.applyFalse }
        ) {
            return ModuleType.ROOT
        }

        return when {
            pluginIds.any { it == "org.jetbrains.kotlin.multiplatform" || it == "com.android.kotlin.multiplatform.library" } ||
                content.contains("kotlin(\"multiplatform\")") ||
                aliases.any { it.contains("multiplatform") || it.contains("kmp") } ||
                content.contains("sourceSets {") || content.contains("sourceSets.getByName") -> ModuleType.KMP

            pluginIds.contains("com.android.application") ||
                content.contains("applicationId") ||
                aliases.any { it.contains("android.application") || it.contains("android-application") } -> ModuleType.ANDROID_APP

            pluginIds.contains("com.android.library") ||
                aliases.any { it.contains("android.library") || it.contains("android-library") } -> ModuleType.ANDROID_LIBRARY

            pluginIds.contains("kotlin-dsl") || content.contains("`kotlin-dsl`") -> ModuleType.CONVENTION_PLUGIN

            pluginIds.contains("org.jetbrains.kotlin.jvm") ||
                content.contains("kotlin(\"jvm\")") ||
                aliases.any { it.contains("kotlin.jvm") || it.contains("kotlin-jvm") } -> ModuleType.KOTLIN_JVM

            pluginIds.contains("java-library") || pluginIds.contains("java") -> ModuleType.JAVA_LIBRARY

            isRoot -> ModuleType.ROOT
            else -> ModuleType.UNKNOWN
        }
    }

    private fun detectKmpSourceSets(content: String, moduleDir: File): List<String> {
        val sets = linkedSetOf("commonMain", "commonTest")
        if (content.contains("androidTarget") || content.contains("androidLibrary") || content.contains("androidMain") ||
            File(moduleDir, "src/androidMain").isDirectory
        ) {
            sets.add("androidMain")
        }
        if (content.contains("ios") || content.contains("iosMain") || File(moduleDir, "src/iosMain").isDirectory) {
            sets.add("iosMain")
        }
        if (content.contains("jvm(") || content.contains("desktop") || content.contains("jvmMain") || File(moduleDir, "src/jvmMain").isDirectory) {
            sets.add("jvmMain")
        }
        if (content.contains("js(") || content.contains("jsMain") || File(moduleDir, "src/jsMain").isDirectory) {
            sets.add("jsMain")
        }
        if (content.contains("wasmJs") || content.contains("wasmJsMain") || File(moduleDir, "src/wasmJsMain").isDirectory) {
            sets.add("wasmJsMain")
        }
        Regex("""\b([a-z][A-Za-z0-9]*(?:Main|Test))(?:\.dependencies|\s+by\s+getting|\s*\{)""")
            .findAll(content)
            .forEach { sets.add(it.groupValues[1]) }
        return sets.toList()
    }

    fun parseDeclaredPlugins(content: String, catalog: VersionCatalogModel): List<DeclaredPlugin> {
        val result = mutableListOf<DeclaredPlugin>()
        val pluginsBlock = extractBraceBlock(content, "plugins") ?: return result
        for (rawLine in pluginsBlock.lines()) {
            val line = rawLine.substringBefore("//").trim()
            if (line.isBlank()) continue
            val applyFalse = Regex("""\bapply\s*(?:\(\s*)?false\b""").containsMatchIn(line)

            val aliasMatch = aliasPluginRegex.matchEntire(line)
            if (aliasMatch != null) {
                val accessor = aliasMatch.groupValues[1]
                val entry = catalog.findPluginByAlias(accessor)
                val resolvedVer = entry?.let { catalog.resolveVersion(it.versionRef, it.inlineVersion) }
                result.add(
                    DeclaredPlugin(
                        rawExpression = line,
                        catalogAlias = accessor,
                        pluginId = entry?.pluginId,
                        version = resolvedVer,
                        applyFalse = applyFalse
                    )
                )
                continue
            }

            val idMatch = idPluginRegex.matchEntire(line)
            if (idMatch != null) {
                val pluginId = idMatch.groupValues[1].ifBlank { idMatch.groupValues[2] }
                val version = idMatch.groupValues[3].ifBlank { null }
                result.add(
                    DeclaredPlugin(
                        rawExpression = line,
                        pluginId = pluginId,
                        version = version,
                        applyFalse = applyFalse
                    )
                )
            }
        }
        return result
    }

    fun parseDeclaredDependencies(content: String, catalog: VersionCatalogModel): List<DeclaredDependency> {
        val result = mutableListOf<DeclaredDependency>()
        val lines = content.lines()
        val braceStack = ArrayDeque<String>()
        var activeSourceSet: String? = null
        var inDependenciesBlock = false
        var depBlockDepth = -1
        var depth = 0

        for (rawLine in lines) {
            val line = rawLine.substringBefore("//").trim()
            if (line.isEmpty()) continue

            val openCount = line.count { it == '{' }
            val closeCount = line.count { it == '}' }

            // Track sourceSet entry like `commonMain.dependencies {` or `val androidMain by getting {`
            Regex("""(?:val\s+)?([A-Za-z0-9_]+)(?:\.dependencies|\s+by\s+getting)\s*\{""").find(line)?.let { m ->
                val name = m.groupValues[1]
                if (name.endsWith("Main") || name.endsWith("Test")) {
                    activeSourceSet = name
                }
            }

            if (!inDependenciesBlock && Regex("""^(?:[A-Za-z0-9_]+\.)?dependencies\s*\{""").containsMatchIn(line)) {
                inDependenciesBlock = true
                depBlockDepth = depth + openCount - closeCount
                if (line.endsWith("{") && closeCount == 0) {
                    depth += openCount
                    continue
                }
            }

            if (inDependenciesBlock && depth >= depBlockDepth) {
                parseDependencyLine(line, if (braceStack.contains("sourceSets") || activeSourceSet != null) activeSourceSet else null, catalog)
                    ?.let(result::add)
            }

            if (line.contains("sourceSets")) braceStack.addLast("sourceSets")
            depth += openCount - closeCount
            if (inDependenciesBlock && depth < depBlockDepth) {
                inDependenciesBlock = false
                depBlockDepth = -1
            }
            if (closeCount > 0 && depth <= 1) {
                activeSourceSet = null
                if (braceStack.isNotEmpty() && braceStack.last() == "sourceSets") {
                    braceStack.removeLast()
                }
            }
        }
        return result
    }

    private fun parseDependencyLine(line: String, sourceSet: String?, catalog: VersionCatalogModel): DeclaredDependency? {
        if (line.startsWith("dependencies") || line == "{" || line == "}") return null
        val match = depLineRegex.matchEntire(line) ?: return null
        val config = match.groupValues[1]
        if (config in setOf("kotlin", "android", "plugins", "sourceSets", "repositories", "defaultConfig")) return null
        val rawArg = (match.groupValues[2].ifBlank { match.groupValues[3] }).trim()

        val platformMatch = platformArgRegex.matchEntire(rawArg)
        val isPlatform = platformMatch != null
        val innerArg = platformMatch?.groupValues?.get(1)?.trim() ?: rawArg

        val libsMatch = libsAccessorRegex.matchEntire(innerArg)
        if (libsMatch != null) {
            val alias = libsMatch.groupValues[1]
            val entry = catalog.findLibraryByAlias(alias)
            val resolvedVer = entry?.let { catalog.resolveVersion(it.versionRef, it.inlineVersion) }
            return DeclaredDependency(
                configuration = config,
                sourceSet = sourceSet,
                rawExpression = line,
                isBomPlatform = isPlatform,
                catalogAlias = alias,
                groupId = entry?.groupId,
                artifactId = entry?.artifactId,
                version = resolvedVer
            )
        }

        val coordMatch = mavenCoordRegex.matchEntire(innerArg)
        if (coordMatch != null) {
            return DeclaredDependency(
                configuration = config,
                sourceSet = sourceSet,
                rawExpression = line,
                isBomPlatform = isPlatform,
                groupId = coordMatch.groupValues[1],
                artifactId = coordMatch.groupValues[2],
                version = coordMatch.groupValues[3].ifBlank { null }
            )
        }

        return DeclaredDependency(
            configuration = config,
            sourceSet = sourceSet,
            rawExpression = line,
            isBomPlatform = isPlatform
        )
    }

    private fun extractConstraints(
        rootDir: File,
        catalog: VersionCatalogModel,
        rootModule: ModuleInfo?,
        modules: List<ModuleInfo>,
        usesCatalog: Boolean
    ): ProjectConstraints {
        val gradlePropsFile = File(rootDir, "gradle/wrapper/gradle-wrapper.properties")
        val gradleVersion = if (gradlePropsFile.exists()) {
            val props = Properties().apply { gradlePropsFile.inputStream().use(::load) }
            val url = props.getProperty("distributionUrl").orEmpty()
            Regex("""gradle-([0-9.]+(?:-[A-Za-z0-9]+)?)-(?:bin|all)\.zip""").find(url)?.groupValues?.get(1)
        } else null

        val allPlugins = (rootModule?.appliedPlugins.orEmpty()) + modules.flatMap { it.appliedPlugins }
        val kotlinVersion = allPlugins.firstOrNull {
            it.pluginId?.startsWith("org.jetbrains.kotlin.") == true && !it.version.isNullOrBlank()
        }?.version ?: catalog.versions.firstOrNull {
            AliasNormalizer.normalize(it.key) == "kotlin"
        }?.version

        val agpVersion = allPlugins.firstOrNull {
            it.pluginId in setOf("com.android.application", "com.android.library", "com.android.kotlin.multiplatform.library") &&
                !it.version.isNullOrBlank()
        }?.version ?: catalog.versions.firstOrNull {
            AliasNormalizer.normalize(it.key) in setOf("agp", "android.gradle.plugin")
        }?.version

        val allTexts = modules.map { File(it.buildFilePath).readText() }
        val compileSdk = allTexts.firstNotNullOfOrNull { compileSdkRegex.find(it)?.groupValues?.get(1)?.toIntOrNull() }
        val minSdk = allTexts.firstNotNullOfOrNull { minSdkRegex.find(it)?.groupValues?.get(1)?.toIntOrNull() }
        val targetSdk = allTexts.firstNotNullOfOrNull { targetSdkRegex.find(it)?.groupValues?.get(1)?.toIntOrNull() }
        val jvmTarget = allTexts.firstNotNullOfOrNull {
            jvmTargetRegex.find(it)?.groupValues?.get(1)?.replace('_', '.')
        }

        return ProjectConstraints(
            kotlinVersion = kotlinVersion,
            agpVersion = agpVersion,
            gradleVersion = gradleVersion,
            compileSdk = compileSdk,
            minSdk = minSdk,
            targetSdk = targetSdk,
            jvmTarget = jvmTarget,
            usesVersionCatalog = usesCatalog
        )
    }

    private fun extractBraceBlock(content: String, blockName: String): String? {
        val headerRegex = Regex("""(?m)^\s*$blockName\s*\{""")
        val match = headerRegex.find(content) ?: return null
        val openBraceIdx = content.indexOf('{', match.range.first)
        if (openBraceIdx < 0) return null
        var depth = 0
        for (i in openBraceIdx until content.length) {
            when (content[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return content.substring(openBraceIdx + 1, i)
                    }
                }
            }
        }
        return null
    }

    private fun findBuildFile(dir: File, vararg names: String): File? {
        return names.map { File(dir, it) }.firstOrNull { it.isFile }
    }
}
