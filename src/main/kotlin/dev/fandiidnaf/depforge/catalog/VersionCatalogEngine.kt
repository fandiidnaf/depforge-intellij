package dev.fandiidnaf.depforge.catalog

import dev.fandiidnaf.depforge.model.ArtifactKind
import dev.fandiidnaf.depforge.model.LibraryCategory
import dev.fandiidnaf.depforge.model.SortMode

data class CatalogVersionEntry(
    val key: String,
    val version: String,
    val rawLine: String,
    val leadingComments: List<String> = emptyList()
)

data class CatalogLibraryEntry(
    val alias: String,
    val groupId: String,
    val artifactId: String,
    val versionRef: String? = null,
    val inlineVersion: String? = null,
    val rawLine: String,
    val leadingComments: List<String> = emptyList()
) {
    val coordinate: String get() = "$groupId:$artifactId"
    val isBom: Boolean get() = artifactId.endsWith("-bom") || artifactId == "bom"
}

data class CatalogPluginEntry(
    val alias: String,
    val pluginId: String,
    val versionRef: String? = null,
    val inlineVersion: String? = null,
    val rawLine: String,
    val leadingComments: List<String> = emptyList()
)

data class CatalogBundleEntry(
    val alias: String,
    val members: List<String>,
    val rawLines: List<String>,
    val leadingComments: List<String> = emptyList()
)

data class VersionCatalogModel(
    val versions: List<CatalogVersionEntry> = emptyList(),
    val libraries: List<CatalogLibraryEntry> = emptyList(),
    val plugins: List<CatalogPluginEntry> = emptyList(),
    val bundles: List<CatalogBundleEntry> = emptyList()
) {
    fun resolveVersion(versionRef: String?, inlineVersion: String?): String? {
        if (!inlineVersion.isNullOrBlank()) return inlineVersion
        if (versionRef.isNullOrBlank()) return null
        val normalizedTarget = AliasNormalizer.normalize(versionRef)
        return versions.firstOrNull { AliasNormalizer.normalize(it.key) == normalizedTarget }?.version
    }

    fun findLibraryByCoordinate(groupId: String, artifactId: String): CatalogLibraryEntry? {
        return libraries.firstOrNull {
            it.groupId.equals(groupId, ignoreCase = true) && it.artifactId.equals(artifactId, ignoreCase = true)
        }
    }

    fun findLibraryByAlias(alias: String): CatalogLibraryEntry? {
        val norm = AliasNormalizer.normalize(alias)
        return libraries.firstOrNull { AliasNormalizer.normalize(it.alias) == norm }
    }

    fun findPluginById(pluginId: String): CatalogPluginEntry? {
        return plugins.firstOrNull { it.pluginId.equals(pluginId, ignoreCase = true) }
    }

    fun findPluginByAlias(alias: String): CatalogPluginEntry? {
        val norm = AliasNormalizer.normalize(alias)
        return plugins.firstOrNull { AliasNormalizer.normalize(it.alias) == norm }
    }
}

object VersionCatalogEngine {

    private enum class Section { NONE, VERSIONS, LIBRARIES, PLUGINS, BUNDLES, OTHER }

    private val sectionHeaderRegex = Regex("""^\s*\[([A-Za-z0-9_.-]+)]\s*$""")
    private val keyValueRegex = Regex("""^\s*([A-Za-z0-9_.-]+|"[^"]+")\s*=\s*(.+)$""")
    private val stringValueRegex = Regex("""^["']([^"']+)["']""")
    private val moduleRegex = Regex("""module\s*=\s*["']([^"':]+):([^"']+)["']""")
    private val groupRegex = Regex("""group\s*=\s*["']([^"']+)["']""")
    private val nameRegex = Regex("""name\s*=\s*["']([^"']+)["']""")
    private val idRegex = Regex("""id\s*=\s*["']([^"']+)["']""")
    private val versionRefRegex = Regex("""version\.ref\s*=\s*["']([^"']+)["']""")
    private val inlineVersionRegex = Regex("""(?:^|[,{\s])version\s*=\s*["']([^"']+)["']""")
    private val requireVersionRegex = Regex("""require\s*=\s*["']([^"']+)["']""")
    private val autoGroupCommentRegex = Regex("""^\s*#\s*---\s*.+?\s*---\s*$""")

    fun parse(content: String): VersionCatalogModel {
        val versions = mutableListOf<CatalogVersionEntry>()
        val libraries = mutableListOf<CatalogLibraryEntry>()
        val plugins = mutableListOf<CatalogPluginEntry>()
        val bundles = mutableListOf<CatalogBundleEntry>()

        var section = Section.NONE
        val pendingComments = mutableListOf<String>()
        val lines = content.lines()
        var idx = 0

        while (idx < lines.size) {
            val line = lines[idx]
            val trimmed = line.trim()

            if (trimmed.isEmpty()) {
                pendingComments.clear()
                idx++
                continue
            }

            if (trimmed.startsWith("#")) {
                if (!autoGroupCommentRegex.matches(trimmed)) {
                    pendingComments.add(line)
                }
                idx++
                continue
            }

            val headerMatch = sectionHeaderRegex.matchEntire(trimmed)
            if (headerMatch != null) {
                pendingComments.clear()
                section = when (headerMatch.groupValues[1].lowercase()) {
                    "versions" -> Section.VERSIONS
                    "libraries" -> Section.LIBRARIES
                    "plugins" -> Section.PLUGINS
                    "bundles" -> Section.BUNDLES
                    else -> Section.OTHER
                }
                idx++
                continue
            }

            val kvMatch = keyValueRegex.matchEntire(line)
            if (kvMatch != null) {
                val rawKey = kvMatch.groupValues[1].trim().removeSurrounding("\"")
                val rhsStart = kvMatch.groupValues[2].trim()

                // Collect multi-line values for inline tables { ... } or arrays [ ... ]
                val collectedLines = mutableListOf(line)
                var combinedRhs = rhsStart
                var openBraces = countBalance(rhsStart, '{', '}')
                var openBrackets = countBalance(rhsStart, '[', ']')
                while ((openBraces > 0 || openBrackets > 0) && idx + 1 < lines.size) {
                    idx++
                    val nextLine = lines[idx]
                    collectedLines.add(nextLine)
                    combinedRhs += " " + nextLine.trim()
                    openBraces += countBalance(nextLine, '{', '}')
                    openBrackets += countBalance(nextLine, '[', ']')
                }

                val commentsSnapshot = pendingComments.toList()
                pendingComments.clear()
                val singleRaw = collectedLines.joinToString("\n")

                when (section) {
                    Section.VERSIONS -> {
                        val ver = stringValueRegex.find(combinedRhs)?.groupValues?.get(1)
                            ?: requireVersionRegex.find(combinedRhs)?.groupValues?.get(1)
                            ?: combinedRhs.trim()
                        versions.add(CatalogVersionEntry(rawKey, ver, singleRaw, commentsSnapshot))
                    }
                    Section.LIBRARIES -> {
                        parseLibraryEntry(rawKey, combinedRhs, singleRaw, commentsSnapshot)?.let(libraries::add)
                    }
                    Section.PLUGINS -> {
                        parsePluginEntry(rawKey, combinedRhs, singleRaw, commentsSnapshot)?.let(plugins::add)
                    }
                    Section.BUNDLES -> {
                        val members = Regex("""["']([^"']+)["']""").findAll(combinedRhs).map { it.groupValues[1] }.toList()
                        bundles.add(CatalogBundleEntry(rawKey, members, collectedLines.toList(), commentsSnapshot))
                    }
                    else -> Unit
                }
            }
            idx++
        }

        return VersionCatalogModel(versions, libraries, plugins, bundles)
    }

    private fun parseLibraryEntry(
        alias: String,
        rhs: String,
        rawLine: String,
        comments: List<String>
    ): CatalogLibraryEntry? {
        val compact = stripInlineComment(rhs).trim()
        // Short string syntax: alias = "group:artifact:version"
        if (compact.startsWith("\"") || compact.startsWith("'")) {
            val coord = compact.trim('"', '\'')
            val parts = coord.split(':')
            if (parts.size >= 2) {
                return CatalogLibraryEntry(
                    alias = alias,
                    groupId = parts[0],
                    artifactId = parts[1],
                    inlineVersion = parts.getOrNull(2),
                    rawLine = rawLine,
                    leadingComments = comments
                )
            }
            return null
        }

        val modMatch = moduleRegex.find(compact)
        val group = modMatch?.groupValues?.get(1) ?: groupRegex.find(compact)?.groupValues?.get(1) ?: return null
        val name = modMatch?.groupValues?.get(2) ?: nameRegex.find(compact)?.groupValues?.get(1) ?: return null
        val versionRef = versionRefRegex.find(compact)?.groupValues?.get(1)
        val inlineVer = if (versionRef == null) {
            inlineVersionRegex.find(compact)?.groupValues?.get(1)
                ?: requireVersionRegex.find(compact)?.groupValues?.get(1)
        } else null

        return CatalogLibraryEntry(
            alias = alias,
            groupId = group,
            artifactId = name,
            versionRef = versionRef,
            inlineVersion = inlineVer,
            rawLine = rawLine,
            leadingComments = comments
        )
    }

    private fun parsePluginEntry(
        alias: String,
        rhs: String,
        rawLine: String,
        comments: List<String>
    ): CatalogPluginEntry? {
        val compact = stripInlineComment(rhs).trim()
        if (compact.startsWith("\"") || compact.startsWith("'")) {
            val parts = compact.trim('"', '\'').split(':')
            if (parts.isNotEmpty()) {
                return CatalogPluginEntry(
                    alias = alias,
                    pluginId = parts[0],
                    inlineVersion = parts.getOrNull(1),
                    rawLine = rawLine,
                    leadingComments = comments
                )
            }
        }
        val pluginId = idRegex.find(compact)?.groupValues?.get(1) ?: return null
        val versionRef = versionRefRegex.find(compact)?.groupValues?.get(1)
        val inlineVer = if (versionRef == null) {
            inlineVersionRegex.find(compact)?.groupValues?.get(1)
                ?: requireVersionRegex.find(compact)?.groupValues?.get(1)
        } else null
        return CatalogPluginEntry(
            alias = alias,
            pluginId = pluginId,
            versionRef = versionRef,
            inlineVersion = inlineVer,
            rawLine = rawLine,
            leadingComments = comments
        )
    }

    fun formatVersionLine(key: String, version: String): String = """$key = "$version""""

    fun formatLibraryLine(
        alias: String,
        groupId: String,
        artifactId: String,
        versionRef: String? = null,
        inlineVersion: String? = null
    ): String {
        return when {
            !versionRef.isNullOrBlank() ->
                """$alias = { group = "$groupId", name = "$artifactId", version.ref = "$versionRef" }"""
            !inlineVersion.isNullOrBlank() ->
                """$alias = { group = "$groupId", name = "$artifactId", version = "$inlineVersion" }"""
            else ->
                """$alias = { group = "$groupId", name = "$artifactId" }"""
        }
    }

    fun formatPluginLine(
        alias: String,
        pluginId: String,
        versionRef: String? = null,
        inlineVersion: String? = null
    ): String {
        return when {
            !versionRef.isNullOrBlank() ->
                """$alias = { id = "$pluginId", version.ref = "$versionRef" }"""
            !inlineVersion.isNullOrBlank() ->
                """$alias = { id = "$pluginId", version = "$inlineVersion" }"""
            else ->
                """$alias = { id = "$pluginId" }"""
        }
    }

    fun createEmptyCatalog(): String = """
        [versions]

        [libraries]

        [plugins]
    """.trimIndent() + "\n"

    /**
     * Inserts a version entry alphabetically into [versions] without disturbing existing ordering/comments.
     */
    fun upsertVersion(content: String, key: String, version: String): String {
        val base = content.ifBlank { createEmptyCatalog() }
        val lines = base.lines().toMutableList()
        val normTarget = AliasNormalizer.normalize(key)
        val sectionBounds = findSectionBounds(lines, "versions")

        if (sectionBounds == null) {
            val insertBlock = listOf("[versions]", formatVersionLine(key, version), "")
            return (insertBlock + lines).joinToString("\n").ensureTrailingNewline()
        }

        // Replace existing key if present
        for (i in sectionBounds.first until sectionBounds.second) {
            val m = keyValueRegex.matchEntire(lines[i]) ?: continue
            val existingKey = m.groupValues[1].trim().removeSurrounding("\"")
            if (AliasNormalizer.normalize(existingKey) == normTarget) {
                lines[i] = formatVersionLine(existingKey, version)
                return lines.joinToString("\n").ensureTrailingNewline()
            }
        }

        val insertIdx = findAlphabeticalInsertIndex(lines, sectionBounds.first, sectionBounds.second, key)
        lines.add(insertIdx, formatVersionLine(key, version))
        return lines.joinToString("\n").ensureTrailingNewline()
    }

    /**
     * Inserts or updates a library entry positionally (A-Z or within matching category group if present).
     */
    fun insertLibrary(
        content: String,
        alias: String,
        groupId: String,
        artifactId: String,
        versionRef: String? = null,
        inlineVersion: String? = null,
        sortMode: SortMode = SortMode.GROUPED_ALPHA
    ): String {
        val base = content.ifBlank { createEmptyCatalog() }
        val model = parse(base)
        if (model.findLibraryByCoordinate(groupId, artifactId) != null || model.findLibraryByAlias(alias) != null) {
            return base
        }

        val lines = base.lines().toMutableList()
        val newLine = formatLibraryLine(alias, groupId, artifactId, versionRef, inlineVersion)
        val bounds = findSectionBounds(lines, "libraries")
        if (bounds == null) {
            val additions = mutableListOf("", "[libraries]")
            if (sortMode == SortMode.GROUPED_ALPHA) {
                val cat = LibraryCategory.classify(groupId, artifactId)
                additions.add("# --- ${cat.displayName} ---")
            }
            additions.add(newLine)
            return (lines + additions).joinToString("\n").ensureTrailingNewline()
        }

        val category = LibraryCategory.classify(groupId, artifactId)
        val insertIdx = if (sortMode == SortMode.GROUPED_ALPHA) {
            findGroupedInsertIndex(lines, bounds.first, bounds.second, alias, category)
        } else {
            findAlphabeticalInsertIndex(lines, bounds.first, bounds.second, alias)
        }

        if (insertIdx is InsertTarget.InsideGroup) {
            lines.add(insertIdx.index, newLine)
        } else if (insertIdx is InsertTarget.CreateGroup) {
            val block = mutableListOf<String>()
            if (insertIdx.index > bounds.first && lines[insertIdx.index - 1].isNotBlank()) {
                block.add("")
            }
            block.add("# --- ${category.displayName} ---")
            block.add(newLine)
            lines.addAll(insertIdx.index, block)
        }
        return lines.joinToString("\n").ensureTrailingNewline()
    }

    fun insertPlugin(
        content: String,
        alias: String,
        pluginId: String,
        versionRef: String? = null,
        inlineVersion: String? = null
    ): String {
        val base = content.ifBlank { createEmptyCatalog() }
        val model = parse(base)
        if (model.findPluginById(pluginId) != null || model.findPluginByAlias(alias) != null) {
            return base
        }

        val lines = base.lines().toMutableList()
        val newLine = formatPluginLine(alias, pluginId, versionRef, inlineVersion)
        val bounds = findSectionBounds(lines, "plugins")
        if (bounds == null) {
            return (lines + listOf("", "[plugins]", newLine)).joinToString("\n").ensureTrailingNewline()
        }

        val insertIdx = findAlphabeticalInsertIndex(lines, bounds.first, bounds.second, alias)
        lines.add(insertIdx, newLine)
        return lines.joinToString("\n").ensureTrailingNewline()
    }

    fun updateVersion(content: String, key: String, newVersion: String): String {
        return upsertVersion(content, key, newVersion)
    }

    fun updateLibraryInlineVersion(content: String, alias: String, newVersion: String): String {
        val model = parse(content)
        val entry = model.findLibraryByAlias(alias) ?: return content
        if (entry.versionRef != null) {
            return updateVersion(content, entry.versionRef, newVersion)
        }
        val lines = content.lines().toMutableList()
        val bounds = findSectionBounds(lines, "libraries") ?: return content
        val normAlias = AliasNormalizer.normalize(alias)
        for (i in bounds.first until bounds.second) {
            val m = keyValueRegex.matchEntire(lines[i]) ?: continue
            val k = m.groupValues[1].trim().removeSurrounding("\"")
            if (AliasNormalizer.normalize(k) == normAlias) {
                lines[i] = formatLibraryLine(entry.alias, entry.groupId, entry.artifactId, inlineVersion = newVersion)
                break
            }
        }
        return lines.joinToString("\n").ensureTrailingNewline()
    }

    fun updatePluginInlineVersion(content: String, alias: String, newVersion: String): String {
        val model = parse(content)
        val entry = model.findPluginByAlias(alias) ?: return content
        if (entry.versionRef != null) {
            return updateVersion(content, entry.versionRef, newVersion)
        }
        val lines = content.lines().toMutableList()
        val bounds = findSectionBounds(lines, "plugins") ?: return content
        val normAlias = AliasNormalizer.normalize(alias)
        for (i in bounds.first until bounds.second) {
            val m = keyValueRegex.matchEntire(lines[i]) ?: continue
            val k = m.groupValues[1].trim().removeSurrounding("\"")
            if (AliasNormalizer.normalize(k) == normAlias) {
                lines[i] = formatPluginLine(entry.alias, entry.pluginId, inlineVersion = newVersion)
                break
            }
        }
        return lines.joinToString("\n").ensureTrailingNewline()
    }

    /**
     * Full catalog organizer: cleanly sorts [versions], [libraries], [plugins], [bundles]
     * either Alphabetically (A-Z) or Grouped by Category + A-Z while preserving custom comments.
     */
    fun organize(content: String, sortMode: SortMode): String {
        val model = parse(content)
        val out = mutableListOf<String>()

        // Preserve any file-header comments before the first [section]
        val leadingFileComments = content.lines().takeWhile { sectionHeaderRegex.matchEntire(it.trim()) == null }
            .filter { it.trim().startsWith("#") && !autoGroupCommentRegex.matches(it.trim()) }
        if (leadingFileComments.isNotEmpty()) {
            out.addAll(leadingFileComments)
            out.add("")
        }

        // [versions]
        if (model.versions.isNotEmpty()) {
            out.add("[versions]")
            if (sortMode == SortMode.GROUPED_ALPHA) {
                val versionCategory = buildVersionCategoryMap(model)
                val grouped = model.versions.groupBy { versionCategory[it.key] ?: LibraryCategory.OTHER }
                    .toSortedMap(compareBy<LibraryCategory> { it.sortOrder }.thenBy { it.displayName })
                var firstGroup = true
                for ((cat, entries) in grouped) {
                    if (!firstGroup) out.add("")
                    firstGroup = false
                    out.add("# --- ${cat.displayName} ---")
                    entries.sortedBy { it.key.lowercase() }.forEach { entry ->
                        out.addAll(entry.leadingComments)
                        out.add(entry.rawLine)
                    }
                }
            } else {
                model.versions.sortedBy { it.key.lowercase() }.forEach { entry ->
                    out.addAll(entry.leadingComments)
                    out.add(entry.rawLine)
                }
            }
            out.add("")
        }

        // [libraries]
        if (model.libraries.isNotEmpty()) {
            out.add("[libraries]")
            if (sortMode == SortMode.GROUPED_ALPHA) {
                val grouped = model.libraries.groupBy {
                    LibraryCategory.classify(it.groupId, it.artifactId, if (it.isBom) ArtifactKind.BOM else ArtifactKind.LIBRARY)
                }.toSortedMap(compareBy<LibraryCategory> { it.sortOrder }.thenBy { it.displayName })
                var firstGroup = true
                for ((cat, entries) in grouped) {
                    if (!firstGroup) out.add("")
                    firstGroup = false
                    out.add("# --- ${cat.displayName} ---")
                    entries.sortedBy { it.alias.lowercase() }.forEach { entry ->
                        out.addAll(entry.leadingComments)
                        out.add(entry.rawLine)
                    }
                }
            } else {
                model.libraries.sortedBy { it.alias.lowercase() }.forEach { entry ->
                    out.addAll(entry.leadingComments)
                    out.add(entry.rawLine)
                }
            }
            out.add("")
        }

        // [bundles]
        if (model.bundles.isNotEmpty()) {
            out.add("[bundles]")
            model.bundles.sortedBy { it.alias.lowercase() }.forEach { bundle ->
                out.addAll(bundle.leadingComments)
                out.addAll(bundle.rawLines)
            }
            out.add("")
        }

        // [plugins]
        if (model.plugins.isNotEmpty()) {
            out.add("[plugins]")
            model.plugins.sortedBy { it.alias.lowercase() }.forEach { plugin ->
                out.addAll(plugin.leadingComments)
                out.add(plugin.rawLine)
            }
            out.add("")
        }

        return out.joinToString("\n").trimEnd() + "\n"
    }

    private fun buildVersionCategoryMap(model: VersionCatalogModel): Map<String, LibraryCategory> {
        val map = mutableMapOf<String, LibraryCategory>()
        model.libraries.forEach { lib ->
            val ref = lib.versionRef ?: return@forEach
            val cat = LibraryCategory.classify(lib.groupId, lib.artifactId, if (lib.isBom) ArtifactKind.BOM else ArtifactKind.LIBRARY)
            map.putIfAbsent(ref, cat)
        }
        model.plugins.forEach { plugin ->
            val ref = plugin.versionRef ?: return@forEach
            map.putIfAbsent(ref, LibraryCategory.BUILD_PLUGINS)
        }
        model.versions.forEach { ver ->
            if (!map.containsKey(ver.key)) {
                val k = ver.key.lowercase()
                map[ver.key] = when {
                    k.contains("agp") || k.contains("gradle") || k.contains("ksp") -> LibraryCategory.BUILD_PLUGINS
                    k.contains("kotlin") || k.contains("coroutines") -> LibraryCategory.KOTLIN_CORE
                    k.contains("compose") -> LibraryCategory.COMPOSE
                    k.contains("androidx") || k.contains("core") || k.contains("lifecycle") -> LibraryCategory.ANDROIDX
                    k.contains("ktor") || k.contains("okhttp") || k.contains("retrofit") -> LibraryCategory.NETWORKING
                    k.contains("room") || k.contains("sqldelight") -> LibraryCategory.DATABASE
                    k.contains("koin") || k.contains("hilt") -> LibraryCategory.DI_ASYNC
                    k.contains("junit") || k.contains("mockk") || k.contains("turbine") -> LibraryCategory.TESTING
                    else -> LibraryCategory.OTHER
                }
            }
        }
        return map
    }

    private sealed class InsertTarget {
        data class InsideGroup(val index: Int) : InsertTarget()
        data class CreateGroup(val index: Int) : InsertTarget()
    }

    private fun findGroupedInsertIndex(
        lines: List<String>,
        start: Int,
        end: Int,
        alias: String,
        category: LibraryCategory
    ): InsertTarget {
        val headerText = "# --- ${category.displayName} ---"
        var groupStart = -1
        for (i in start until end) {
            if (lines[i].trim() == headerText) {
                groupStart = i + 1
                break
            }
        }

        if (groupStart != -1) {
            var groupEnd = groupStart
            while (groupEnd < end) {
                val t = lines[groupEnd].trim()
                if (autoGroupCommentRegex.matches(t)) break
                groupEnd++
            }
            val pos = findAlphabeticalInsertIndex(lines, groupStart, groupEnd, alias)
            return InsertTarget.InsideGroup(pos)
        }

        // Check if existing file uses group headers; if yes, place new group in sortOrder
        val hasAnyGroupHeader = (start until end).any { autoGroupCommentRegex.matches(lines[it].trim()) }
        if (!hasAnyGroupHeader) {
            return InsertTarget.InsideGroup(findAlphabeticalInsertIndex(lines, start, end, alias))
        }

        var insertPos = end
        for (i in start until end) {
            val t = lines[i].trim()
            if (autoGroupCommentRegex.matches(t)) {
                val label = t.removePrefix("#").trim().removeSurrounding("---").trim()
                val existingCat = LibraryCategory.entries.firstOrNull { it.displayName == label }
                if (existingCat != null && existingCat.sortOrder > category.sortOrder) {
                    insertPos = i
                    break
                }
            }
        }
        while (insertPos > start && lines[insertPos - 1].isBlank()) {
            insertPos--
        }
        return InsertTarget.CreateGroup(insertPos)
    }

    private fun findAlphabeticalInsertIndex(lines: List<String>, start: Int, end: Int, newKey: String): Int {
        var lastEntryEnd = start
        val targetLower = newKey.lowercase()
        var i = start
        while (i < end) {
            val m = keyValueRegex.matchEntire(lines[i])
            if (m != null) {
                val existingKey = m.groupValues[1].trim().removeSurrounding("\"").lowercase()
                if (existingKey > targetLower) {
                    return i
                }
                lastEntryEnd = i + 1
            }
            i++
        }
        return lastEntryEnd
    }

    private fun findSectionBounds(lines: List<String>, sectionName: String): Pair<Int, Int>? {
        var start = -1
        for (i in lines.indices) {
            val m = sectionHeaderRegex.matchEntire(lines[i].trim()) ?: continue
            val name = m.groupValues[1].lowercase()
            if (start == -1 && name == sectionName.lowercase()) {
                start = i + 1
            } else if (start != -1) {
                return start to i
            }
        }
        return if (start != -1) start to lines.size else null
    }

    private fun countBalance(text: String, open: Char, close: Char): Int {
        var inString = false
        var quoteChar = '"'
        var delta = 0
        for (c in text) {
            if (inString) {
                if (c == quoteChar) inString = false
            } else {
                when (c) {
                    '"', '\'' -> {
                        inString = true
                        quoteChar = c
                    }
                    '#' -> break
                    open -> delta++
                    close -> delta--
                }
            }
        }
        return delta
    }

    private fun stripInlineComment(text: String): String {
        var inString = false
        var quoteChar = '"'
        for (i in text.indices) {
            val c = text[i]
            if (inString) {
                if (c == quoteChar) inString = false
            } else {
                when (c) {
                    '"', '\'' -> {
                        inString = true
                        quoteChar = c
                    }
                    '#' -> return text.substring(0, i)
                }
            }
        }
        return text
    }

    private fun String.ensureTrailingNewline(): String = if (endsWith("\n")) this else "$this\n"
}
