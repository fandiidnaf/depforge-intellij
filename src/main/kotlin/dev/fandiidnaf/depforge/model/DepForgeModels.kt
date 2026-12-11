package dev.fandiidnaf.depforge.model

enum class RepoSource(val displayName: String, val badge: String) {
    MAVEN_CENTRAL("Maven Central", "MC"),
    GOOGLE_MAVEN("Google Maven", "Google"),
    GRADLE_PLUGIN_PORTAL("Gradle Plugin Portal", "Portal"),
    JITPACK("JitPack", "JitPack"),
    MAVEN_LOCAL("Maven Local", "Local"),
    CUSTOM_MAVEN("Custom Maven", "Custom")
}

enum class ArtifactKind {
    LIBRARY,
    BOM,
    GRADLE_PLUGIN
}

enum class ModuleType(val badge: String) {
    ROOT("ROOT"),
    KMP("KMP"),
    ANDROID_APP("APP"),
    ANDROID_LIBRARY("ANDROID"),
    KOTLIN_JVM("JVM"),
    JAVA_LIBRARY("JAVA"),
    CONVENTION_PLUGIN("BUILD-LOGIC"),
    UNKNOWN("MODULE")
}

enum class BuildScriptDsl(val fileName: String) {
    KOTLIN_DSL("build.gradle.kts"),
    GROOVY_DSL("build.gradle")
}

data class CustomMavenRepo(
    val name: String,
    val url: String
)

data class DeclaredDependency(
    val configuration: String,
    val sourceSet: String? = null,
    val rawExpression: String,
    val isBomPlatform: Boolean = false,
    val catalogAlias: String? = null,
    val groupId: String? = null,
    val artifactId: String? = null,
    val version: String? = null
)

data class DeclaredPlugin(
    val rawExpression: String,
    val catalogAlias: String? = null,
    val pluginId: String? = null,
    val version: String? = null,
    val applyFalse: Boolean = false
)

data class ModuleInfo(
    val gradlePath: String,
    val name: String,
    val dirPath: String,
    val buildFilePath: String,
    val dsl: BuildScriptDsl,
    val type: ModuleType,
    val sourceSets: List<String>,
    val appliedPlugins: List<DeclaredPlugin>,
    val declaredDependencies: List<DeclaredDependency>
)

data class ProjectConstraints(
    val kotlinVersion: String? = null,
    val agpVersion: String? = null,
    val gradleVersion: String? = null,
    val compileSdk: Int? = null,
    val minSdk: Int? = null,
    val targetSdk: Int? = null,
    val jvmTarget: String? = null,
    val usesVersionCatalog: Boolean = false
)

data class ProjectSnapshot(
    val rootDir: String,
    val rootBuildFile: ModuleInfo?,
    val settingsFilePath: String?,
    val versionCatalogPath: String?,
    val customRepositories: List<CustomMavenRepo>,
    val modules: List<ModuleInfo>,
    val constraints: ProjectConstraints
)

data class ArtifactCoordinate(
    val groupId: String,
    val artifactId: String,
    val latestVersion: String,
    val versions: List<String> = emptyList(),
    val repoSource: RepoSource = RepoSource.MAVEN_CENTRAL,
    val kind: ArtifactKind = ArtifactKind.LIBRARY,
    val pluginId: String? = null,
    val description: String? = null,
    val homepageUrl: String? = null,
    val scmUrl: String? = null,
    val licenses: List<String> = emptyList(),
    val kmpTargets: List<String> = emptyList()
) {
    val coordinate: String get() = "$groupId:$artifactId"
}

data class FileChangePreview(
    val relativePath: String,
    val absolutePath: String,
    val originalContent: String,
    val updatedContent: String,
    val isNewFile: Boolean = false
) {
    val hasChanges: Boolean get() = isNewFile || originalContent != updatedContent
}
