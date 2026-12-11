package dev.fandiidnaf.depforge.updater

import dev.fandiidnaf.depforge.catalog.AliasNormalizer
import dev.fandiidnaf.depforge.catalog.VersionCatalogEngine
import dev.fandiidnaf.depforge.compat.CompatibilityEngine
import dev.fandiidnaf.depforge.compat.CompatibilityStatus
import dev.fandiidnaf.depforge.model.FileChangePreview
import dev.fandiidnaf.depforge.model.ProjectSnapshot
import dev.fandiidnaf.depforge.repo.FederatedSearchService
import dev.fandiidnaf.depforge.repo.VersionBump
import dev.fandiidnaf.depforge.repo.VersionComparator
import dev.fandiidnaf.depforge.writer.BuildScriptWriter
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors

enum class UpdateTargetKind {
    CATALOG_VERSION_KEY,
    CATALOG_INLINE_LIBRARY,
    CATALOG_INLINE_PLUGIN,
    HARDCODED_BUILD_SCRIPT
}

data class DependencyUpdateItem(
    val id: String,
    val displayName: String,
    val coordinateOrPluginId: String,
    val currentVersion: String,
    val latestVersion: String,
    val bump: VersionBump,
    val compatibilityStatus: CompatibilityStatus,
    val compatibilityReasons: List<String>,
    val targetKind: UpdateTargetKind,
    val targetKeyOrAlias: String,
    val affectedFilePath: String,
    val groupId: String? = null,
    val artifactId: String? = null,
    val availableVersions: List<String> = emptyList()
)

class CentralUpdateScanner(
    private val searchService: FederatedSearchService
) {
    private val pool = Executors.newFixedThreadPool(6)

    fun scan(snapshot: ProjectSnapshot, includePreReleases: Boolean = false): List<DependencyUpdateItem> {
        val tasks = mutableListOf<Callable<DependencyUpdateItem?>>()
        val seenCatalogVersionKeys = mutableSetOf<String>()

        val catalogPath = snapshot.versionCatalogPath
        if (catalogPath != null && File(catalogPath).isFile) {
            val catalog = VersionCatalogEngine.parse(File(catalogPath).readText())

            for (lib in catalog.libraries) {
                val curVer = catalog.resolveVersion(lib.versionRef, lib.inlineVersion) ?: continue
                if (lib.versionRef != null) {
                    val normKey = AliasNormalizer.normalize(lib.versionRef)
                    if (!seenCatalogVersionKeys.add(normKey)) continue
                }
                tasks.add(Callable {
                    val versions = searchService.fetchAllVersions(
                        groupId = lib.groupId,
                        artifactId = lib.artifactId,
                        customRepos = snapshot.customRepositories
                    )
                    buildUpdateItem(
                        id = if (lib.versionRef != null) "toml-ver:${lib.versionRef}" else "toml-lib:${lib.alias}",
                        displayName = lib.versionRef ?: lib.alias,
                        coord = lib.coordinate,
                        currentVersion = curVer,
                        versions = versions,
                        includePreReleases = includePreReleases,
                        snapshot = snapshot,
                        targetKind = if (lib.versionRef != null) UpdateTargetKind.CATALOG_VERSION_KEY else UpdateTargetKind.CATALOG_INLINE_LIBRARY,
                        targetKeyOrAlias = lib.versionRef ?: lib.alias,
                        affectedFilePath = catalogPath,
                        groupId = lib.groupId,
                        artifactId = lib.artifactId
                    )
                })
            }

            for (plugin in catalog.plugins) {
                val curVer = catalog.resolveVersion(plugin.versionRef, plugin.inlineVersion) ?: continue
                if (plugin.versionRef != null) {
                    val normKey = AliasNormalizer.normalize(plugin.versionRef)
                    if (!seenCatalogVersionKeys.add(normKey)) continue
                }
                tasks.add(Callable {
                    val versions = searchService.fetchAllVersions(
                        groupId = plugin.pluginId,
                        artifactId = "${plugin.pluginId}.gradle.plugin",
                        pluginId = plugin.pluginId,
                        customRepos = snapshot.customRepositories
                    )
                    buildUpdateItem(
                        id = if (plugin.versionRef != null) "toml-ver:${plugin.versionRef}" else "toml-plugin:${plugin.alias}",
                        displayName = plugin.versionRef ?: plugin.alias,
                        coord = plugin.pluginId,
                        currentVersion = curVer,
                        versions = versions,
                        includePreReleases = includePreReleases,
                        snapshot = snapshot,
                        targetKind = if (plugin.versionRef != null) UpdateTargetKind.CATALOG_VERSION_KEY else UpdateTargetKind.CATALOG_INLINE_PLUGIN,
                        targetKeyOrAlias = plugin.versionRef ?: plugin.alias,
                        affectedFilePath = catalogPath
                    )
                })
            }
        }

        // Scan hardcoded coordinates in modules & root build file
        val allModules = listOfNotNull(snapshot.rootBuildFile) + snapshot.modules
        val seenHardcoded = mutableSetOf<String>()
        for (mod in allModules) {
            for (dep in mod.declaredDependencies) {
                if (dep.catalogAlias != null) continue
                val g = dep.groupId ?: continue
                val a = dep.artifactId ?: continue
                val curVer = dep.version ?: continue
                val key = "${mod.buildFilePath}|$g:$a"
                if (!seenHardcoded.add(key)) continue

                tasks.add(Callable {
                    val versions = searchService.fetchAllVersions(g, a, customRepos = snapshot.customRepositories)
                    buildUpdateItem(
                        id = "hardcoded:$key",
                        displayName = "${mod.gradlePath} ($a)",
                        coord = "$g:$a",
                        currentVersion = curVer,
                        versions = versions,
                        includePreReleases = includePreReleases,
                        snapshot = snapshot,
                        targetKind = UpdateTargetKind.HARDCODED_BUILD_SCRIPT,
                        targetKeyOrAlias = "$g:$a",
                        affectedFilePath = mod.buildFilePath,
                        groupId = g,
                        artifactId = a
                    )
                })
            }
        }

        val futures = pool.invokeAll(tasks)
        return futures.mapNotNull { runCatching { it.get() }.getOrNull() }
            .sortedWith(compareBy<DependencyUpdateItem>({ it.bump.ordinal }, { it.displayName.lowercase() }))
    }

    private fun buildUpdateItem(
        id: String,
        displayName: String,
        coord: String,
        currentVersion: String,
        versions: List<String>,
        includePreReleases: Boolean,
        snapshot: ProjectSnapshot,
        targetKind: UpdateTargetKind,
        targetKeyOrAlias: String,
        affectedFilePath: String,
        groupId: String? = null,
        artifactId: String? = null
    ): DependencyUpdateItem? {
        if (versions.isEmpty()) return null
        val allowPre = includePreReleases || VersionComparator.isPreRelease(currentVersion)
        val candidate = searchService.pickLatest(versions, allowPre) ?: return null
        if (VersionComparator.compare(candidate, currentVersion) <= 0) return null

        val eval = CompatibilityEngine.evaluate(
            groupId = groupId ?: coord,
            artifactId = artifactId ?: coord,
            version = candidate,
            constraints = snapshot.constraints
        )
        return DependencyUpdateItem(
            id = id,
            displayName = displayName,
            coordinateOrPluginId = coord,
            currentVersion = currentVersion,
            latestVersion = candidate,
            bump = VersionComparator.classifyBump(currentVersion, candidate),
            compatibilityStatus = eval.status,
            compatibilityReasons = eval.reasons,
            targetKind = targetKind,
            targetKeyOrAlias = targetKeyOrAlias,
            affectedFilePath = affectedFilePath,
            groupId = groupId,
            artifactId = artifactId,
            availableVersions = versions
        )
    }

    fun planUpdates(snapshot: ProjectSnapshot, updates: List<DependencyUpdateItem>): List<FileChangePreview> {
        val rootDir = File(snapshot.rootDir)
        val byFile = updates.groupBy { it.affectedFilePath }
        val previews = mutableListOf<FileChangePreview>()

        for ((path, items) in byFile) {
            val file = File(path)
            if (!file.isFile) continue
            val original = file.readText()
            var updated = original
            for (item in items) {
                updated = when (item.targetKind) {
                    UpdateTargetKind.CATALOG_VERSION_KEY ->
                        VersionCatalogEngine.updateVersion(updated, item.targetKeyOrAlias, item.latestVersion)
                    UpdateTargetKind.CATALOG_INLINE_LIBRARY ->
                        VersionCatalogEngine.updateLibraryInlineVersion(updated, item.targetKeyOrAlias, item.latestVersion)
                    UpdateTargetKind.CATALOG_INLINE_PLUGIN ->
                        VersionCatalogEngine.updatePluginInlineVersion(updated, item.targetKeyOrAlias, item.latestVersion)
                    UpdateTargetKind.HARDCODED_BUILD_SCRIPT -> {
                        val g = item.groupId ?: continue
                        val a = item.artifactId ?: continue
                        BuildScriptWriter.updateHardcodedDependencyVersion(updated, g, a, item.latestVersion)
                    }
                }
            }
            if (updated != original) {
                previews.add(
                    FileChangePreview(
                        relativePath = file.relativeTo(rootDir).path,
                        absolutePath = file.absolutePath,
                        originalContent = original,
                        updatedContent = updated
                    )
                )
            }
        }
        return previews
    }
}
