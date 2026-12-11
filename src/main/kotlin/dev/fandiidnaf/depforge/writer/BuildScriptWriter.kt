package dev.fandiidnaf.depforge.writer

import dev.fandiidnaf.depforge.catalog.AliasNormalizer
import dev.fandiidnaf.depforge.model.BuildScriptDsl
import dev.fandiidnaf.depforge.model.SortMode

object BuildScriptWriter {

    private val compilerConfigurations = setOf(
        "ksp", "kspCommonMainMetadata", "kspAndroid", "kspIosArm64", "kspIosSimulatorArm64",
        "kspIosX64", "kspJvm", "kapt", "annotationProcessor"
    )

    private val configPriority = listOf(
        "api", "implementation", "compileOnly", "runtimeOnly",
        "ksp", "kapt", "annotationProcessor",
        "debugImplementation", "testImplementation", "androidTestImplementation"
    )

    /**
     * Inserts a plugin declaration into `plugins { ... }` block of a build script (`.kts` or `.gradle`),
     * deduplicating by normalized catalog alias or plugin ID.
     */
    fun insertPlugin(
        content: String,
        dsl: BuildScriptDsl,
        catalogAlias: String? = null,
        pluginId: String? = null,
        version: String? = null,
        applyFalse: Boolean = false
    ): String {
        val line = formatPluginLine(dsl, catalogAlias, pluginId, version, applyFalse)
        val blockBounds = findBlockBounds(content, Regex("""(?m)^\s*plugins\s*\{"""))

        if (blockBounds != null) {
            val blockBody = content.substring(blockBounds.first + 1, blockBounds.second)
            if (isPluginAlreadyDeclared(blockBody, catalogAlias, pluginId)) {
                return content
            }
            val lines = blockBody.lines().toMutableList()
            val indent = detectIndent(lines, defaultIndent = "    ")
            val insertAt = findPluginInsertLineIndex(lines, line.trim())
            lines.add(insertAt, "$indent${line.trim()}")
            val updatedBody = lines.joinToString("\n")
            return content.substring(0, blockBounds.first + 1) + updatedBody + content.substring(blockBounds.second)
        }

        val newBlock = "plugins {\n    ${line.trim()}\n}\n\n"
        return if (content.isBlank()) newBlock else newBlock + content
    }

    fun formatPluginLine(
        dsl: BuildScriptDsl,
        catalogAlias: String? = null,
        pluginId: String? = null,
        version: String? = null,
        applyFalse: Boolean = false
    ): String {
        val suffix = if (applyFalse) " apply false" else ""
        return if (!catalogAlias.isNullOrBlank()) {
            val accessor = AliasNormalizer.toGradleAccessor(catalogAlias)
            "alias(libs.plugins.$accessor)$suffix"
        } else {
            val id = requireNotNull(pluginId) { "Either catalogAlias or pluginId must be provided" }
            val base = if (dsl == BuildScriptDsl.KOTLIN_DSL) """id("$id")""" else """id '$id'"""
            val withVer = if (!version.isNullOrBlank()) {
                if (dsl == BuildScriptDsl.KOTLIN_DSL) """$base version "$version"""" else """$base version '$version'"""
            } else base
            "$withVer$suffix"
        }
    }

    /**
     * Inserts a dependency line into either a KMP sourceSet block or top-level `dependencies { ... }`.
     * Compiler configurations (ksp/kapt) are always routed to top-level `dependencies { ... }`.
     */
    fun insertDependency(
        content: String,
        dsl: BuildScriptDsl,
        configuration: String,
        expression: String,
        isBomPlatform: Boolean = false,
        targetSourceSet: String? = null,
        isKmpModule: Boolean = false
    ): String {
        val formattedLine = formatDependencyCall(dsl, configuration, expression, isBomPlatform)
        val useSourceSet = isKmpModule && !targetSourceSet.isNullOrBlank() && configuration !in compilerConfigurations

        if (useSourceSet) {
            return insertIntoKmpSourceSet(content, targetSourceSet!!, formattedLine, isBomPlatform)
        }

        val topDepsBounds = findTopLevelDependenciesBlock(content)
        if (topDepsBounds != null) {
            val body = content.substring(topDepsBounds.first + 1, topDepsBounds.second)
            if (isDependencyAlreadyPresent(body, expression, isBomPlatform)) {
                return content
            }
            val updatedBody = insertDependencyLineInBody(body, formattedLine, isBomPlatform, defaultIndent = "    ")
            return content.substring(0, topDepsBounds.first + 1) + updatedBody + content.substring(topDepsBounds.second)
        }

        val block = "\ndependencies {\n    $formattedLine\n}\n"
        return content.trimEnd() + "\n" + block
    }

    fun formatDependencyCall(
        dsl: BuildScriptDsl,
        configuration: String,
        expression: String,
        isBomPlatform: Boolean
    ): String {
        val wrapped = if (isBomPlatform) "platform($expression)" else expression
        return if (dsl == BuildScriptDsl.KOTLIN_DSL) {
            "$configuration($wrapped)"
        } else {
            if (isBomPlatform) "$configuration $wrapped" else "$configuration $wrapped"
        }
    }

    /**
     * Organizes all `dependencies { ... }` blocks in the build script:
     * pins `platform(...)` BOMs first, groups by configuration priority, and sorts A-Z inside each group.
     */
    fun organizeDependencies(content: String, sortMode: SortMode): String {
        val matches = Regex("""(?m)^\s*(?:[A-Za-z0-9_]+\.)?dependencies\s*\{""").findAll(content).toList()
        if (matches.isEmpty()) return content

        val result = StringBuilder(content)
        // Process from bottom to top so indices remain valid
        for (match in matches.reversed()) {
            val openIdx = result.indexOf('{', match.range.first)
            val closeIdx = findMatchingBrace(result, openIdx) ?: continue
            val body = result.substring(openIdx + 1, closeIdx)
            val organizedBody = organizeDependencyBody(body, sortMode)
            result.replace(openIdx + 1, closeIdx, organizedBody)
        }
        return result.toString()
    }

    fun updateHardcodedDependencyVersion(
        content: String,
        groupId: String,
        artifactId: String,
        newVersion: String
    ): String {
        val escapedGroup = Regex.escape(groupId)
        val escapedArtifact = Regex.escape(artifactId)
        val coordRegex = Regex("""(["'])$escapedGroup:$escapedArtifact:([^"']+)\1""")
        return coordRegex.replace(content) { match ->
            val q = match.groupValues[1]
            "$q$groupId:$artifactId:$newVersion$q"
        }
    }

    private fun insertIntoKmpSourceSet(
        content: String,
        sourceSet: String,
        formattedLine: String,
        isBomPlatform: Boolean
    ): String {
        // 1. Modern KMP style: `commonMain.dependencies { ... }`
        val modernBounds = findBlockBounds(content, Regex("""(?m)^\s*$sourceSet\.dependencies\s*\{"""))
        if (modernBounds != null) {
            val body = content.substring(modernBounds.first + 1, modernBounds.second)
            if (isDependencyAlreadyPresent(body, extractInnerArg(formattedLine), isBomPlatform)) return content
            val updatedBody = insertDependencyLineInBody(body, formattedLine, isBomPlatform, defaultIndent = "            ")
            return content.substring(0, modernBounds.first + 1) + updatedBody + content.substring(modernBounds.second)
        }

        // 2. Legacy KMP style: `val commonMain by getting { dependencies { ... } }` or `commonMain { dependencies { ... } }`
        val legacySsBounds = findBlockBounds(
            content,
            Regex("""(?m)^\s*(?:val\s+)?$sourceSet(?:\s+by\s+getting)?\s*\{""")
        )
        if (legacySsBounds != null) {
            val ssBody = content.substring(legacySsBounds.first + 1, legacySsBounds.second)
            val innerDeps = findBlockBounds(ssBody, Regex("""(?m)^\s*dependencies\s*\{"""))
            if (innerDeps != null) {
                val depBody = ssBody.substring(innerDeps.first + 1, innerDeps.second)
                if (isDependencyAlreadyPresent(depBody, extractInnerArg(formattedLine), isBomPlatform)) return content
                val updatedDepBody = insertDependencyLineInBody(depBody, formattedLine, isBomPlatform, defaultIndent = "                ")
                val updatedSsBody = ssBody.substring(0, innerDeps.first + 1) + updatedDepBody + ssBody.substring(innerDeps.second)
                return content.substring(0, legacySsBounds.first + 1) + updatedSsBody + content.substring(legacySsBounds.second)
            }
        }

        // 3. Create `<sourceSet>.dependencies { ... }` inside `sourceSets { ... }`
        val sourceSetsBounds = findBlockBounds(content, Regex("""(?m)^\s*sourceSets\s*\{"""))
        if (sourceSetsBounds != null) {
            val ssIndent = "        "
            val insertion = "\n$ssIndent$sourceSet.dependencies {\n$ssIndent    $formattedLine\n$ssIndent}\n    "
            return content.substring(0, sourceSetsBounds.second) + insertion + content.substring(sourceSetsBounds.second)
        }

        // 4. Create `kotlin { sourceSets { ... } }` if missing completely
        val kotlinBounds = findBlockBounds(content, Regex("""(?m)^\s*kotlin\s*\{"""))
        if (kotlinBounds != null) {
            val insertion = "\n    sourceSets {\n        $sourceSet.dependencies {\n            $formattedLine\n        }\n    }\n"
            return content.substring(0, kotlinBounds.second) + insertion + content.substring(kotlinBounds.second)
        }

        return content.trimEnd() + "\n\nkotlin {\n    sourceSets {\n        $sourceSet.dependencies {\n            $formattedLine\n        }\n    }\n}\n"
    }

    private fun organizeDependencyBody(body: String, sortMode: SortMode): String {
        val rawLines = body.lines()
        val indent = detectIndent(rawLines, defaultIndent = "    ")
        val entries = mutableListOf<Pair<List<String>, String>>()
        val pendingComments = mutableListOf<String>()

        for (rawLine in rawLines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) {
                pendingComments.clear()
                continue
            }
            if (trimmed.startsWith("//")) {
                if (!trimmed.startsWith("// ---")) {
                    pendingComments.add("$indent$trimmed")
                }
                continue
            }
            entries.add(pendingComments.toList() to "$indent$trimmed")
            pendingComments.clear()
        }

        if (entries.isEmpty()) return body

        val boms = entries.filter { it.second.contains("platform(") }
            .sortedBy { it.second.trim().lowercase() }
        val nonBoms = entries.filterNot { it.second.contains("platform(") }

        val sortedNonBoms = nonBoms.sortedWith(
            compareBy<Pair<List<String>, String>>(
                { (_, line) ->
                    val cfg = extractConfigName(line.trim())
                    val idx = configPriority.indexOf(cfg)
                    if (idx >= 0) idx else 100
                },
                { (_, line) -> extractConfigName(line.trim()).lowercase() },
                { (_, line) -> line.trim().lowercase() }
            )
        )

        val out = mutableListOf<String>()
        if (boms.isNotEmpty()) {
            if (sortMode == SortMode.GROUPED_ALPHA) out.add("$indent// --- BOMs ---")
            boms.forEach { (comments, line) ->
                out.addAll(comments)
                out.add(line)
            }
            if (sortedNonBoms.isNotEmpty()) out.add("")
        }

        var lastCfg: String? = null
        sortedNonBoms.forEach { (comments, line) ->
            val cfg = extractConfigName(line.trim())
            if (sortMode == SortMode.GROUPED_ALPHA && cfg != lastCfg) {
                if (lastCfg != null) out.add("")
                out.add("$indent// --- $cfg ---")
                lastCfg = cfg
            }
            out.addAll(comments)
            out.add(line)
        }

        val closingIndent = indent.dropLast(4).coerceAtLeast("")
        return "\n" + out.joinToString("\n") + "\n$closingIndent"
    }

    private fun insertDependencyLineInBody(
        body: String,
        formattedLine: String,
        isBomPlatform: Boolean,
        defaultIndent: String
    ): String {
        val lines = body.lines().toMutableList()
        val indent = detectIndent(lines, defaultIndent)
        val trimmedNew = formattedLine.trim()
        val newCfg = extractConfigName(trimmedNew)
        val newPriority = configPriority.indexOf(newCfg).let { if (it >= 0) it else 100 }

        if (isBomPlatform) {
            val firstNonEmpty = lines.indexOfFirst { it.trim().isNotEmpty() }
            val insertAt = if (firstNonEmpty >= 0) firstNonEmpty else lines.size
            lines.add(insertAt, "$indent$trimmedNew")
            return normalizeBodyNewlines(lines, indent)
        }

        var insertAt = -1
        for (i in lines.indices) {
            val t = lines[i].trim()
            if (t.isEmpty() || t.startsWith("//") || t.contains("platform(")) continue
            val existingCfg = extractConfigName(t)
            val existingPriority = configPriority.indexOf(existingCfg).let { if (it >= 0) it else 100 }
            if (existingPriority > newPriority) {
                insertAt = i
                break
            }
            if (existingPriority == newPriority && existingCfg == newCfg && t.lowercase() > trimmedNew.lowercase()) {
                insertAt = i
                break
            }
        }

        if (insertAt == -1) {
            val lastCode = lines.indexOfLast { it.trim().isNotEmpty() }
            insertAt = if (lastCode >= 0) lastCode + 1 else lines.size
        }

        lines.add(insertAt, "$indent$trimmedNew")
        return normalizeBodyNewlines(lines, indent)
    }

    private fun normalizeBodyNewlines(lines: MutableList<String>, indent: String): String {
        val cleaned = lines.toMutableList()
        if (cleaned.isNotEmpty() && cleaned.first().trim().isNotEmpty()) {
            cleaned.add(0, "")
        }
        val closingIndent = indent.dropLast(4).coerceAtLeast("")
        if (cleaned.isEmpty() || cleaned.last().trim().isNotEmpty()) {
            cleaned.add(closingIndent)
        }
        return cleaned.joinToString("\n")
    }

    private fun isPluginAlreadyDeclared(blockBody: String, catalogAlias: String?, pluginId: String?): Boolean {
        val normAlias = catalogAlias?.let { AliasNormalizer.normalize(it) }
        for (raw in blockBody.lines()) {
            val line = raw.substringBefore("//").trim()
            if (normAlias != null) {
                val aliasMatch = Regex("""libs\.plugins\.([A-Za-z0-9_.-]+)""").find(line)
                if (aliasMatch != null && AliasNormalizer.normalize(aliasMatch.groupValues[1]) == normAlias) {
                    return true
                }
            }
            if (!pluginId.isNullOrBlank() && (line.contains("\"$pluginId\"") || line.contains("'$pluginId'"))) {
                return true
            }
        }
        return false
    }

    private fun isDependencyAlreadyPresent(blockBody: String, expression: String, isBomPlatform: Boolean): Boolean {
        val normTarget = expression.trim().removeSurrounding("\"").removeSurrounding("'")
        val isLibs = normTarget.startsWith("libs.")
        val normLibs = if (isLibs) AliasNormalizer.normalize(normTarget.removePrefix("libs.")) else null
        val groupArtifact = if (!isLibs && normTarget.contains(':')) {
            val parts = normTarget.split(':')
            if (parts.size >= 2) "${parts[0]}:${parts[1]}" else null
        } else null

        for (raw in blockBody.lines()) {
            val line = raw.substringBefore("//").trim()
            if (isBomPlatform && !line.contains("platform(")) continue
            if (normLibs != null) {
                val m = Regex("""libs\.([A-Za-z0-9_.-]+)""").find(line)
                if (m != null && AliasNormalizer.normalize(m.groupValues[1]) == normLibs) return true
            }
            if (groupArtifact != null && line.contains(groupArtifact)) return true
        }
        return false
    }

    private fun findPluginInsertLineIndex(lines: List<String>, newLine: String): Int {
        var lastNonEmpty = -1
        for (i in lines.indices) {
            val t = lines[i].trim()
            if (t.isEmpty() || t.startsWith("//")) continue
            lastNonEmpty = i
            if (t.lowercase() > newLine.lowercase()) {
                return i
            }
        }
        return when {
            lastNonEmpty >= 0 -> lastNonEmpty + 1
            lines.size > 1 -> 1
            else -> lines.size
        }
    }

    private fun findTopLevelDependenciesBlock(content: String): Pair<Int, Int>? {
        val matches = Regex("""(?m)^dependencies\s*\{""").findAll(content).toList()
        for (m in matches) {
            val openIdx = content.indexOf('{', m.range.first)
            val closeIdx = findMatchingBrace(content, openIdx) ?: continue
            return openIdx to closeIdx
        }
        return null
    }

    private fun findBlockBounds(content: CharSequence, headerRegex: Regex): Pair<Int, Int>? {
        val match = headerRegex.find(content) ?: return null
        val openIdx = content.indexOf('{', match.range.first)
        if (openIdx < 0) return null
        val closeIdx = findMatchingBrace(content, openIdx) ?: return null
        return openIdx to closeIdx
    }

    fun findMatchingBrace(content: CharSequence, openIdx: Int): Int? {
        if (openIdx < 0 || openIdx >= content.length) return null
        var depth = 0
        var inString = false
        var quoteChar = '"'
        var inLineComment = false
        var inBlockComment = false
        var i = openIdx
        while (i < content.length) {
            val c = content[i]
            val next = if (i + 1 < content.length) content[i + 1] else '\u0000'

            if (inLineComment) {
                if (c == '\n') inLineComment = false
                i++
                continue
            }
            if (inBlockComment) {
                if (c == '*' && next == '/') {
                    inBlockComment = false
                    i += 2
                    continue
                }
                i++
                continue
            }
            if (inString) {
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == quoteChar) inString = false
                i++
                continue
            }

            if (c == '/' && next == '/') {
                inLineComment = true
                i += 2
                continue
            }
            if (c == '/' && next == '*') {
                inBlockComment = true
                i += 2
                continue
            }
            when (c) {
                '"', '\'' -> {
                    inString = true
                    quoteChar = c
                }
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return null
    }

    private fun detectIndent(lines: List<String>, defaultIndent: String): String {
        return lines.firstNotNullOfOrNull { line ->
            if (line.isBlank()) null else line.takeWhile { it == ' ' || it == '\t' }.ifEmpty { null }
        } ?: defaultIndent
    }

    private fun extractConfigName(line: String): String {
        return line.substringBefore('(').substringBefore(' ').trim()
    }

    private fun extractInnerArg(formattedLine: String): String {
        val inner = formattedLine.substringAfter('(', formattedLine.substringAfter(' ')).substringBeforeLast(')')
        return inner.removePrefix("platform(").removeSuffix(")").trim()
    }

    private fun String.coerceAtLeast(fallback: String): String = if (isEmpty()) fallback else this
}
