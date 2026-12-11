package dev.fandiidnaf.depforge.writer

import dev.fandiidnaf.depforge.catalog.AliasNormalizer
import dev.fandiidnaf.depforge.catalog.VersionCatalogEngine
import dev.fandiidnaf.depforge.model.FileChangePreview
import dev.fandiidnaf.depforge.model.ModuleInfo
import dev.fandiidnaf.depforge.model.ModuleType
import dev.fandiidnaf.depforge.model.ProjectSnapshot
import dev.fandiidnaf.depforge.model.SortMode
import java.io.File

data class PlannedPluginInsert(
    val pluginId: String,
    val version: String,
    val preferredAlias: String? = null,
    val declareInRootApplyFalse: Boolean = true,
    val applyInTargetModule: Boolean = true
)

data class PlannedDependencyInsert(
    val groupId: String,
    val artifactId: String,
    val version: String?,
    val configuration: String = "implementation",
    val targetSourceSet: String? = null,
    val isBomPlatform: Boolean = false,
    val isBomManagedMember: Boolean = false,
    val preferredAlias: String? = null,
    val sharedVersionKey: String? = null
)

data class InsertionPlanRequest(
    val snapshot: ProjectSnapshot,
    val targetModule: ModuleInfo,
    val plugins: List<PlannedPluginInsert> = emptyList(),
    val dependencies: List<PlannedDependencyInsert> = emptyList(),
    val useVersionCatalog: Boolean = true,
    val createCatalogIfMissing: Boolean = true,
    val sortMode: SortMode = SortMode.GROUPED_ALPHA
)

object InsertionPlanner {

    fun plan(request: InsertionPlanRequest): List<FileChangePreview> {
        val snapshot = request.snapshot
        val rootDir = File(snapshot.rootDir)
        val useCatalog = request.useVersionCatalog && (snapshot.versionCatalogPath != null || request.createCatalogIfMissing)

        val catalogFile = snapshot.versionCatalogPath?.let(::File) ?: File(rootDir, "gradle/libs.versions.toml")
        val catalogIsNew = !catalogFile.exists()
        val originalCatalog = if (catalogFile.exists()) catalogFile.readText() else ""
        var updatedCatalog = if (useCatalog) {
            if (catalogIsNew) VersionCatalogEngine.createEmptyCatalog() else originalCatalog
        } else {
            originalCatalog
        }

        val rootBuildFile = snapshot.rootBuildFile?.let { File(it.buildFilePath) }
        val originalRoot = rootBuildFile?.takeIf { it.exists() }?.readText().orEmpty()
        var updatedRoot = originalRoot

        val targetBuildFile = File(request.targetModule.buildFilePath)
        val originalTarget = if (targetBuildFile.exists()) targetBuildFile.readText() else ""
        var updatedTarget = originalTarget
        val targetIsSameAsRoot = rootBuildFile != null && targetBuildFile.canonicalPath == rootBuildFile.canonicalPath

        // 1. Plan Plugins (2-file: root apply false + target module apply)
        for (plugin in request.plugins) {
            if (useCatalog) {
                val model = VersionCatalogEngine.parse(updatedCatalog)
                val existingPlugin = model.findPluginById(plugin.pluginId)
                val alias = existingPlugin?.alias ?: plugin.preferredAlias
                    ?: AliasNormalizer.toKebabAlias(plugin.pluginId.substringBeforeLast('.'), plugin.pluginId.substringAfterLast('.'), model.plugins.map { it.alias }.toSet())

                if (existingPlugin == null) {
                    val vKey = AliasNormalizer.toVersionKey(alias, model.versions.map { it.key }.toSet())
                    updatedCatalog = VersionCatalogEngine.upsertVersion(updatedCatalog, vKey, plugin.version)
                    updatedCatalog = VersionCatalogEngine.insertPlugin(updatedCatalog, alias, plugin.pluginId, versionRef = vKey)
                }

                if (plugin.declareInRootApplyFalse && snapshot.rootBuildFile != null && !targetIsSameAsRoot) {
                    updatedRoot = BuildScriptWriter.insertPlugin(
                        content = updatedRoot,
                        dsl = snapshot.rootBuildFile.dsl,
                        catalogAlias = alias,
                        pluginId = plugin.pluginId,
                        applyFalse = true
                    )
                }

                if (plugin.applyInTargetModule) {
                    val targetContent = if (targetIsSameAsRoot) updatedRoot else updatedTarget
                    val result = BuildScriptWriter.insertPlugin(
                        content = targetContent,
                        dsl = request.targetModule.dsl,
                        catalogAlias = alias,
                        pluginId = plugin.pluginId,
                        applyFalse = false
                    )
                    if (targetIsSameAsRoot) updatedRoot = result else updatedTarget = result
                }
            } else {
                if (plugin.declareInRootApplyFalse && snapshot.rootBuildFile != null && !targetIsSameAsRoot) {
                    updatedRoot = BuildScriptWriter.insertPlugin(
                        content = updatedRoot,
                        dsl = snapshot.rootBuildFile.dsl,
                        pluginId = plugin.pluginId,
                        version = plugin.version,
                        applyFalse = true
                    )
                }
                if (plugin.applyInTargetModule) {
                    val targetContent = if (targetIsSameAsRoot) updatedRoot else updatedTarget
                    val result = BuildScriptWriter.insertPlugin(
                        content = targetContent,
                        dsl = request.targetModule.dsl,
                        pluginId = plugin.pluginId,
                        version = if (plugin.declareInRootApplyFalse && !targetIsSameAsRoot) null else plugin.version,
                        applyFalse = false
                    )
                    if (targetIsSameAsRoot) updatedRoot = result else updatedTarget = result
                }
            }
        }

        // 2. Plan Dependencies (Catalog + BOM + KMP sourceSets)
        val isKmp = request.targetModule.type == ModuleType.KMP
        for (dep in request.dependencies) {
            val expr: String
            if (useCatalog) {
                val model = VersionCatalogEngine.parse(updatedCatalog)
                val existingLib = model.findLibraryByCoordinate(dep.groupId, dep.artifactId)
                val alias = existingLib?.alias ?: dep.preferredAlias
                    ?: AliasNormalizer.toKebabAlias(dep.groupId, dep.artifactId, model.libraries.map { it.alias }.toSet())

                if (existingLib == null) {
                    val vKey: String? = if (!dep.isBomManagedMember && !dep.version.isNullOrBlank()) {
                        val candidateKey = dep.sharedVersionKey
                            ?: AliasNormalizer.toVersionKey(alias, model.versions.map { it.key }.toSet())
                        val existingVer = model.versions.firstOrNull { AliasNormalizer.normalize(it.key) == AliasNormalizer.normalize(candidateKey) }
                        if (existingVer == null) {
                            updatedCatalog = VersionCatalogEngine.upsertVersion(updatedCatalog, candidateKey, dep.version)
                        }
                        existingVer?.key ?: candidateKey
                    } else null

                    updatedCatalog = VersionCatalogEngine.insertLibrary(
                        content = updatedCatalog,
                        alias = alias,
                        groupId = dep.groupId,
                        artifactId = dep.artifactId,
                        versionRef = vKey,
                        sortMode = request.sortMode
                    )
                }
                expr = "libs.${AliasNormalizer.toGradleAccessor(alias)}"
            } else {
                val coord = if (!dep.isBomManagedMember && !dep.version.isNullOrBlank()) {
                    "${dep.groupId}:${dep.artifactId}:${dep.version}"
                } else {
                    "${dep.groupId}:${dep.artifactId}"
                }
                expr = "\"$coord\""
            }

            if (targetIsSameAsRoot) {
                updatedRoot = BuildScriptWriter.insertDependency(
                    content = updatedRoot,
                    dsl = request.targetModule.dsl,
                    configuration = dep.configuration,
                    expression = expr,
                    isBomPlatform = dep.isBomPlatform,
                    targetSourceSet = dep.targetSourceSet,
                    isKmpModule = isKmp
                )
            } else {
                updatedTarget = BuildScriptWriter.insertDependency(
                    content = updatedTarget,
                    dsl = request.targetModule.dsl,
                    configuration = dep.configuration,
                    expression = expr,
                    isBomPlatform = dep.isBomPlatform,
                    targetSourceSet = dep.targetSourceSet,
                    isKmpModule = isKmp
                )
            }
        }

        val previews = mutableListOf<FileChangePreview>()
        if (useCatalog && (catalogIsNew || updatedCatalog != originalCatalog)) {
            previews.add(
                FileChangePreview(
                    relativePath = catalogFile.relativeTo(rootDir).path,
                    absolutePath = catalogFile.absolutePath,
                    originalContent = originalCatalog,
                    updatedContent = updatedCatalog,
                    isNewFile = catalogIsNew
                )
            )
        }
        if (rootBuildFile != null && updatedRoot != originalRoot) {
            previews.add(
                FileChangePreview(
                    relativePath = rootBuildFile.relativeTo(rootDir).path,
                    absolutePath = rootBuildFile.absolutePath,
                    originalContent = originalRoot,
                    updatedContent = updatedRoot
                )
            )
        }
        if (!targetIsSameAsRoot && updatedTarget != originalTarget) {
            previews.add(
                FileChangePreview(
                    relativePath = targetBuildFile.relativeTo(rootDir).path,
                    absolutePath = targetBuildFile.absolutePath,
                    originalContent = originalTarget,
                    updatedContent = updatedTarget
                )
            )
        }
        return previews
    }

    fun applyChanges(changes: List<FileChangePreview>) {
        for (change in changes) {
            if (!change.hasChanges) continue
            val file = File(change.absolutePath)
            file.parentFile?.mkdirs()
            file.writeText(change.updatedContent)
        }
    }
}
