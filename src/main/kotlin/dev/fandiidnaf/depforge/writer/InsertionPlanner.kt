package dev.fandiidnaf.depforge.writer

import dev.fandiidnaf.depforge.catalog.AliasNormalizer
import dev.fandiidnaf.depforge.catalog.VersionCatalogEngine
import dev.fandiidnaf.depforge.model.FileChangePreview
import dev.fandiidnaf.depforge.model.ModuleInfo
import dev.fandiidnaf.depforge.model.ModuleType
import dev.fandiidnaf.depforge.model.ProjectSnapshot
import java.io.File

data class PlannedPluginInsert(
    val pluginId: String,
    val version: String,
    val preferredAlias: String? = null,
    val preferredVersionKey: String? = null,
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
    val createCatalogIfMissing: Boolean = true
)

object InsertionPlanner {

    fun plan(request: InsertionPlanRequest): List<FileChangePreview> {
        return planBatch(listOf(request))
    }

    /**
     * Plans one or more insertion requests cumulatively across libs.versions.toml, root build script,
     * and any number of target modules without writing intermediate state to disk.
     */
    fun planBatch(requests: List<InsertionPlanRequest>): List<FileChangePreview> {
        if (requests.isEmpty()) return emptyList()
        val first = requests.first()
        val snapshot = first.snapshot
        val rootDir = File(snapshot.rootDir)
        val useCatalog = first.useVersionCatalog && (snapshot.versionCatalogPath != null || first.createCatalogIfMissing)

        val catalogFile = snapshot.versionCatalogPath?.let(::File) ?: File(rootDir, "gradle/libs.versions.toml")
        val catalogIsNew = !catalogFile.exists()
        val originalCatalog = if (catalogFile.exists()) catalogFile.readText() else ""
        var updatedCatalog = if (useCatalog) {
            if (catalogIsNew) VersionCatalogEngine.createEmptyCatalog() else originalCatalog
        } else {
            originalCatalog
        }

        val rootBuildFile = snapshot.rootBuildFile?.let { File(it.buildFilePath) }
        val originalByPath = linkedMapOf<String, String>()
        val workingByPath = linkedMapOf<String, String>()

        if (rootBuildFile != null && rootBuildFile.exists()) {
            val content = rootBuildFile.readText()
            originalByPath[rootBuildFile.canonicalPath] = content
            workingByPath[rootBuildFile.canonicalPath] = content
        }

        for (request in requests) {
            val targetFile = File(request.targetModule.buildFilePath)
            val targetCanon = targetFile.canonicalPath
            if (!originalByPath.containsKey(targetCanon)) {
                val orig = if (targetFile.exists()) targetFile.readText() else ""
                originalByPath[targetCanon] = orig
                workingByPath[targetCanon] = orig
            }

            val rootCanon = rootBuildFile?.canonicalPath
            val targetIsSameAsRoot = rootCanon != null && targetCanon == rootCanon

            // 1. Plugins (2-file: root apply false + target module apply)
            for (plugin in request.plugins) {
                if (useCatalog) {
                    val model = VersionCatalogEngine.parse(updatedCatalog)
                    val existingPlugin = model.findPluginById(plugin.pluginId)
                    val alias = existingPlugin?.alias ?: plugin.preferredAlias
                        ?: AliasNormalizer.toKebabAlias(
                            plugin.pluginId.substringBeforeLast('.'),
                            plugin.pluginId.substringAfterLast('.'),
                            model.plugins.map { it.alias }.toSet()
                        )

                    if (existingPlugin == null) {
                        val candidateKey = plugin.preferredVersionKey?.takeIf { it.isNotBlank() }
                            ?: AliasNormalizer.toVersionKey(alias, model.versions.map { it.key }.toSet())
                        val existingVer = model.versions.firstOrNull {
                            AliasNormalizer.normalize(it.key) == AliasNormalizer.normalize(candidateKey)
                        }
                        if (existingVer == null) {
                            updatedCatalog = VersionCatalogEngine.upsertVersion(updatedCatalog, candidateKey, plugin.version)
                        }
                        val vKey = existingVer?.key ?: candidateKey
                        updatedCatalog = VersionCatalogEngine.insertPlugin(updatedCatalog, alias, plugin.pluginId, versionRef = vKey)
                    }

                    if (plugin.declareInRootApplyFalse && snapshot.rootBuildFile != null && rootCanon != null && !targetIsSameAsRoot) {
                        workingByPath[rootCanon] = BuildScriptWriter.insertPlugin(
                            content = workingByPath[rootCanon].orEmpty(),
                            dsl = snapshot.rootBuildFile.dsl,
                            catalogAlias = alias,
                            pluginId = plugin.pluginId,
                            applyFalse = true
                        )
                    }

                    if (plugin.applyInTargetModule) {
                        workingByPath[targetCanon] = BuildScriptWriter.insertPlugin(
                            content = workingByPath[targetCanon].orEmpty(),
                            dsl = request.targetModule.dsl,
                            catalogAlias = alias,
                            pluginId = plugin.pluginId,
                            applyFalse = false
                        )
                    }
                } else {
                    if (plugin.declareInRootApplyFalse && snapshot.rootBuildFile != null && rootCanon != null && !targetIsSameAsRoot) {
                        workingByPath[rootCanon] = BuildScriptWriter.insertPlugin(
                            content = workingByPath[rootCanon].orEmpty(),
                            dsl = snapshot.rootBuildFile.dsl,
                            pluginId = plugin.pluginId,
                            version = plugin.version,
                            applyFalse = true
                        )
                    }
                    if (plugin.applyInTargetModule) {
                        workingByPath[targetCanon] = BuildScriptWriter.insertPlugin(
                            content = workingByPath[targetCanon].orEmpty(),
                            dsl = request.targetModule.dsl,
                            pluginId = plugin.pluginId,
                            version = if (plugin.declareInRootApplyFalse && !targetIsSameAsRoot) null else plugin.version,
                            applyFalse = false
                        )
                    }
                }
            }

            // 2. Dependencies (Catalog + BOM + KMP sourceSets)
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
                            versionRef = vKey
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

                workingByPath[targetCanon] = BuildScriptWriter.insertDependency(
                    content = workingByPath[targetCanon].orEmpty(),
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
        for ((canonPath, orig) in originalByPath) {
            val updated = workingByPath[canonPath].orEmpty()
            if (updated != orig) {
                val f = File(canonPath)
                previews.add(
                    FileChangePreview(
                        relativePath = runCatching { f.relativeTo(rootDir).path }.getOrElse { f.name },
                        absolutePath = f.absolutePath,
                        originalContent = orig,
                        updatedContent = updated
                    )
                )
            }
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
