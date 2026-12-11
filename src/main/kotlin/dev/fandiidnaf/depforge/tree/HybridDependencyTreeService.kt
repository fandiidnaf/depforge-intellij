package dev.fandiidnaf.depforge.tree

import dev.fandiidnaf.depforge.model.ProjectSnapshot
import dev.fandiidnaf.depforge.model.RepoSource
import dev.fandiidnaf.depforge.repo.FederatedSearchService
import java.io.File

data class DependencyTreeNode(
    val label: String,
    val coordinate: String? = null,
    val requestedVersion: String? = null,
    val resolvedVersion: String? = null,
    val scopeOrConfig: String? = null,
    val hasConflict: Boolean = false,
    val isRepeated: Boolean = false,
    val children: MutableList<DependencyTreeNode> = mutableListOf()
)

class HybridDependencyTreeService(
    private val searchService: FederatedSearchService
) {

    /**
     * Pre-install remote transitive tree built from POM / Gradle Module Metadata (depth-limited & cycle-safe).
     */
    fun buildRemoteTransitiveTree(
        groupId: String,
        artifactId: String,
        version: String,
        source: RepoSource,
        maxDepth: Int = 3
    ): DependencyTreeNode {
        val visited = mutableSetOf<String>()
        return expandRemoteNode(groupId, artifactId, version, source, "root", 0, maxDepth, visited)
    }

    private fun expandRemoteNode(
        groupId: String,
        artifactId: String,
        version: String?,
        source: RepoSource,
        scope: String,
        depth: Int,
        maxDepth: Int,
        visited: MutableSet<String>
    ): DependencyTreeNode {
        val coord = "$groupId:$artifactId"
        val label = if (version != null) "$coord:$version" else coord
        val alreadyVisited = !visited.add(coord)
        val node = DependencyTreeNode(
            label = if (alreadyVisited) "$label (*)" else label,
            coordinate = coord,
            resolvedVersion = version,
            scopeOrConfig = scope,
            isRepeated = alreadyVisited
        )
        if (alreadyVisited || depth >= maxDepth || version.isNullOrBlank()) {
            return node
        }

        val pom = searchService.fetchPom(groupId, artifactId, version, source)
        val deps = pom?.dependencies?.filter { !it.optional && it.scope in setOf("compile", "runtime") }.orEmpty()
        for (dep in deps.take(15)) {
            node.children.add(
                expandRemoteNode(
                    groupId = dep.groupId,
                    artifactId = dep.artifactId,
                    version = dep.version,
                    source = source,
                    scope = dep.scope,
                    depth = depth + 1,
                    maxDepth = maxDepth,
                    visited = visited
                )
            )
        }
        return node
    }

    /**
     * Instant project tree built directly from ProjectSnapshot (modules -> sourceSets -> direct/BOM deps)
     * with cross-module version conflict detection.
     */
    fun buildInstantProjectTree(snapshot: ProjectSnapshot): DependencyTreeNode {
        val root = DependencyTreeNode(label = File(snapshot.rootDir).name)

        // Detect coordinates used with different versions across the project
        val versionsByCoord = mutableMapOf<String, MutableSet<String>>()
        snapshot.modules.forEach { mod ->
            mod.declaredDependencies.forEach { dep ->
                val g = dep.groupId ?: return@forEach
                val a = dep.artifactId ?: return@forEach
                val v = dep.version ?: return@forEach
                versionsByCoord.getOrPut("$g:$a") { mutableSetOf() }.add(v)
            }
        }
        val conflictingCoords = versionsByCoord.filterValues { it.size > 1 }.keys

        for (mod in snapshot.modules) {
            val modNode = DependencyTreeNode(
                label = "${mod.gradlePath} [${mod.type.badge}]",
                scopeOrConfig = mod.dsl.fileName
            )

            if (mod.appliedPlugins.isNotEmpty()) {
                val pluginsNode = DependencyTreeNode(label = "Plugins (${mod.appliedPlugins.size})")
                mod.appliedPlugins.forEach { p ->
                    val pLabel = buildString {
                        append(p.pluginId ?: p.catalogAlias ?: p.rawExpression)
                        if (!p.version.isNullOrBlank()) append(":${p.version}")
                        if (p.applyFalse) append(" (apply false)")
                    }
                    pluginsNode.children.add(DependencyTreeNode(label = pLabel, resolvedVersion = p.version))
                }
                modNode.children.add(pluginsNode)
            }

            val groupedBySs = mod.declaredDependencies.groupBy { it.sourceSet ?: "dependencies" }
            for ((ss, deps) in groupedBySs) {
                val ssNode = DependencyTreeNode(label = "$ss (${deps.size})")
                for (dep in deps) {
                    val coord = if (dep.groupId != null && dep.artifactId != null) "${dep.groupId}:${dep.artifactId}" else null
                    val conflict = coord != null && coord in conflictingCoords
                    val label = buildString {
                        append(dep.configuration).append(": ")
                        if (dep.isBomPlatform) append("platform(")
                        append(coord ?: dep.catalogAlias ?: dep.rawExpression)
                        if (!dep.version.isNullOrBlank()) append(":${dep.version}")
                        if (dep.isBomPlatform) append(")")
                        if (conflict) append(" [Version conflict across modules]")
                    }
                    ssNode.children.add(
                        DependencyTreeNode(
                            label = label,
                            coordinate = coord,
                            resolvedVersion = dep.version,
                            scopeOrConfig = dep.configuration,
                            hasConflict = conflict
                        )
                    )
                }
                modNode.children.add(ssNode)
            }

            root.children.add(modNode)
        }
        return root
    }

    /**
     * Executes Gradle `dependencies` task asynchronously for accurate full transitive graph & conflict resolution.
     */
    fun resolveFullGradleTree(
        rootDir: File,
        moduleGradlePath: String,
        configuration: String? = null
    ): Result<DependencyTreeNode> {
        return runCatching {
            val gradlew = File(rootDir, "gradlew")
            val exec = if (gradlew.isFile) gradlew.absolutePath else "gradle"
            val task = if (moduleGradlePath == ":" || moduleGradlePath.isBlank()) {
                "dependencies"
            } else {
                "${moduleGradlePath}:dependencies"
            }
            val cmd = mutableListOf(exec, task, "--console=plain")
            if (!configuration.isNullOrBlank()) {
                cmd.add("--configuration")
                cmd.add(configuration)
            }

            val process = ProcessBuilder(cmd)
                .directory(rootDir)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            val exit = process.waitFor()
            if (exit != 0 && !output.contains("+---") && !output.contains("\\---")) {
                error("Gradle dependencies failed (exit $exit):\n${output.takeLast(800)}")
            }
            parseGradleDependenciesOutput(moduleGradlePath.ifBlank { ":" }, output)
        }
    }

    /**
     * Parses ASCII output from `./gradlew :module:dependencies --console=plain`.
     */
    fun parseGradleDependenciesOutput(rootLabel: String, output: String): DependencyTreeNode {
        val root = DependencyTreeNode(label = rootLabel)
        var currentConfigNode: DependencyTreeNode? = null
        val stack = mutableListOf<Pair<Int, DependencyTreeNode>>()

        val configHeaderRegex = Regex("""^([A-Za-z0-9_]+)(?: - .+)?$""")
        val treeLineRegex = Regex("""^([|+\\\-\s]*?)(\+---|\\---)\s+(.+)$""")

        for (rawLine in output.lines()) {
            val line = rawLine.trimEnd()
            if (line.isBlank() || line.startsWith("No dependencies")) continue

            val treeMatch = treeLineRegex.matchEntire(line)
            if (treeMatch != null && currentConfigNode != null) {
                val prefix = treeMatch.groupValues[1]
                val depth = prefix.length / 5 + 1
                val payload = treeMatch.groupValues[3].trim()
                val node = parseGradleTreePayload(payload)

                while (stack.isNotEmpty() && stack.last().first >= depth) {
                    stack.removeAt(stack.lastIndex)
                }
                val parent = stack.lastOrNull()?.second ?: currentConfigNode
                parent.children.add(node)
                stack.add(depth to node)
                continue
            }

            if (!line.startsWith(" ") && !line.startsWith("|") && !line.startsWith("+") && !line.startsWith("\\")) {
                val cfgMatch = configHeaderRegex.matchEntire(line)
                if (cfgMatch != null && !line.startsWith("> Task") && !line.startsWith("BUILD")) {
                    val cfgName = cfgMatch.groupValues[1]
                    if (cfgName.endsWith("Classpath") || cfgName.endsWith("Dependencies") ||
                        cfgName == "implementation" || cfgName == "api" || cfgName.contains("Main")
                    ) {
                        currentConfigNode = DependencyTreeNode(label = cfgName)
                        root.children.add(currentConfigNode)
                        stack.clear()
                    }
                }
            }
        }
        return root
    }

    private fun parseGradleTreePayload(payload: String): DependencyTreeNode {
        val isRepeated = payload.endsWith("(*)")
        val clean = payload.removeSuffix("(*)").removeSuffix("(c)").removeSuffix("(n)").trim()
        val hasConflict = clean.contains(" -> ")
        val parts = clean.split(" -> ")
        val left = parts[0].trim()
        val right = parts.getOrNull(1)?.trim()

        val segs = left.split(':')
        val coord = if (segs.size >= 2) "${segs[0]}:${segs[1]}" else null
        val requested = segs.getOrNull(2)
        val resolved = right ?: requested

        return DependencyTreeNode(
            label = payload,
            coordinate = coord,
            requestedVersion = requested,
            resolvedVersion = resolved,
            hasConflict = hasConflict,
            isRepeated = isRepeated
        )
    }
}
