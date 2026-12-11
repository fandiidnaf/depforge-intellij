package dev.fandiidnaf.depforge.compat

import dev.fandiidnaf.depforge.model.ProjectConstraints
import dev.fandiidnaf.depforge.repo.ModuleMetadataInfo
import dev.fandiidnaf.depforge.repo.ParsedPom
import dev.fandiidnaf.depforge.repo.VersionComparator

enum class CompatibilityStatus(val label: String) {
    COMPATIBLE("Compatible"),
    WARNING("Check Compatibility"),
    PRE_RELEASE("Pre-release")
}

data class CompatibilityEvaluation(
    val version: String,
    val status: CompatibilityStatus,
    val reasons: List<String> = emptyList(),
    val kspSuggestion: String? = null
)

object CompatibilityEngine {

    fun evaluate(
        groupId: String,
        artifactId: String,
        version: String,
        constraints: ProjectConstraints,
        pom: ParsedPom? = null,
        moduleMeta: ModuleMetadataInfo? = null
    ): CompatibilityEvaluation {
        val reasons = mutableListOf<String>()
        val isPre = VersionComparator.isPreRelease(version)
        if (isPre) {
            reasons.add("Pre-release version ($version)")
        }

        // Check JVM bytecode target compatibility
        val artifactJvm = moduleMeta?.minJvmVersion?.toIntOrNull()
        val projectJvm = constraints.jvmTarget?.substringBefore('.')?.toIntOrNull()
        if (artifactJvm != null && projectJvm != null && artifactJvm > projectJvm) {
            reasons.add("Requires JVM $artifactJvm (project targets JVM $projectJvm)")
        }

        // Check transitive kotlin-stdlib requirement if significantly newer major/minor than project Kotlin
        val projectKotlin = constraints.kotlinVersion
        if (projectKotlin != null && pom != null) {
            val stdlibVer = pom.dependencies
                .firstOrNull { it.groupId == "org.jetbrains.kotlin" && it.artifactId.startsWith("kotlin-stdlib") }
                ?.version
            if (stdlibVer != null && isMinorOrMajorNewer(stdlibVer, projectKotlin)) {
                reasons.add("Built against Kotlin $stdlibVer (project uses Kotlin $projectKotlin)")
            }
        }

        // Check AndroidX / AGP minimum compileSdk heuristics
        if (groupId.startsWith("androidx.") && constraints.compileSdk != null) {
            val major = VersionComparator.numericPrefix(version).firstOrNull() ?: 0
            if (artifactId == "core-ktx" && major >= 1) {
                val minor = VersionComparator.numericPrefix(version).getOrNull(1) ?: 0
                if (minor >= 15 && constraints.compileSdk < 35) {
                    reasons.add("core-ktx $version typically requires compileSdk 35+ (project has ${constraints.compileSdk})")
                }
            }
        }

        val status = when {
            reasons.any { !it.startsWith("Pre-release") } -> CompatibilityStatus.WARNING
            isPre -> CompatibilityStatus.PRE_RELEASE
            else -> CompatibilityStatus.COMPATIBLE
        }

        return CompatibilityEvaluation(version = version, status = status, reasons = reasons)
    }

    /**
     * Resolves matching KSP plugin version for the project's Kotlin version:
     * - Kotlin 2.3.0+ uses independent KSP 2.3.x+ versioning.
     * - Kotlin < 2.3.0 uses `<kotlinVersion>-<kspPatch>` prefix matching.
     */
    fun suggestKspVersion(projectKotlinVersion: String?, availableKspVersions: List<String>, includePreReleases: Boolean = false): String? {
        if (availableKspVersions.isEmpty()) return null
        val candidates = if (includePreReleases) availableKspVersions else availableKspVersions.filterNot { VersionComparator.isPreRelease(it) }
        val pool = candidates.ifEmpty { availableKspVersions }

        if (projectKotlinVersion.isNullOrBlank()) return pool.firstOrNull()

        val kotlinNums = VersionComparator.numericPrefix(projectKotlinVersion)
        val kMajor = kotlinNums.getOrElse(0) { 0L }
        val kMinor = kotlinNums.getOrElse(1) { 0L }

        return if (kMajor > 2L || (kMajor == 2L && kMinor >= 3L)) {
            // Standalone KSP 2.3+ versioning
            pool.firstOrNull { ver ->
                val nums = VersionComparator.numericPrefix(ver)
                nums.getOrElse(0) { 0L } >= 2L && nums.getOrElse(1) { 0L } >= 3L
            } ?: pool.firstOrNull()
        } else {
            // Legacy `<kotlinVersion>-<ksp>` suffix matching
            pool.firstOrNull { it.startsWith("$projectKotlinVersion-") }
                ?: pool.firstOrNull { it.startsWith("$kMajor.$kMinor.") }
                ?: pool.firstOrNull()
        }
    }

    fun selectBestVersion(
        versions: List<String>,
        constraints: ProjectConstraints,
        includePreReleases: Boolean
    ): String? {
        if (versions.isEmpty()) return null
        val filtered = if (includePreReleases) versions else versions.filterNot { VersionComparator.isPreRelease(it) }
        return (filtered.ifEmpty { versions }).firstOrNull()
    }

    private fun isMinorOrMajorNewer(candidate: String, baseline: String): Boolean {
        val c = VersionComparator.numericPrefix(candidate)
        val b = VersionComparator.numericPrefix(baseline)
        if (c.size < 2 || b.size < 2) return false
        if (c[0] != b[0]) return c[0] > b[0]
        return c[1] > b[1]
    }
}
