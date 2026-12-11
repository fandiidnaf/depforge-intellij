package dev.fandiidnaf.depforge.repo

import com.google.gson.JsonParser
import dev.fandiidnaf.depforge.model.ArtifactCoordinate
import dev.fandiidnaf.depforge.model.ArtifactKind
import dev.fandiidnaf.depforge.model.CustomMavenRepo
import dev.fandiidnaf.depforge.model.RepoSource
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import javax.xml.parsers.DocumentBuilderFactory

interface HttpTransport {
    fun get(url: String, headers: Map<String, String> = emptyMap()): String?
}

class DefaultHttpTransport : HttpTransport {
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(6))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    override fun get(url: String, headers: Map<String, String>): String? {
        val maxAttempts = if (url.contains("search.maven.org")) 2 else 1
        repeat(maxAttempts) { attempt ->
            val result = runCatching {
                val builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(12))
                    .header("User-Agent", "DepForge-IntelliJ/1.0.0")
                    .GET()
                headers.forEach { (k, v) -> builder.header(k, v) }
                val resp = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
                if (resp.statusCode() in 200..299) resp.body() else null
            }.getOrNull()
            if (result != null) return result
            if (attempt + 1 < maxAttempts) Thread.sleep(250)
        }
        return null
    }
}

object MavenMetadataXmlParser {
    fun parseVersions(xml: String): List<String> {
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
            val nodes = doc.getElementsByTagName("version")
            val versions = mutableListOf<String>()
            for (i in 0 until nodes.length) {
                nodes.item(i).textContent?.trim()?.takeIf { it.isNotEmpty() }?.let(versions::add)
            }
            versions.distinct().sortedWith(VersionComparator.reversed())
        }.getOrElse { emptyList() }
    }
}

class MavenCentralClient(
    private val http: HttpTransport,
    private val cache: DiskCache
) {
    private val metadataTtl = 2 * 60 * 60 * 1000L
    private val dirHrefRegex = Regex("""href="([A-Za-z0-9._-]+)/"""")
    private val kmpLeafSuffixes = listOf(
        "-androidnativearm32", "-androidnativearm64", "-androidnativex64", "-androidnativex86",
        "-iosarm32", "-iosarm64", "-iossimulatorarm64", "-iosx64",
        "-macosarm64", "-macosx64", "-linuxarm64", "-linuxx64", "-mingwx64",
        "-tvosarm64", "-tvossimulatorarm64", "-tvosx64",
        "-watchosarm32", "-watchosarm64", "-watchosdevicearm64", "-watchossimulatorarm64", "-watchosx64",
        "-metadata", "-wasm-js", "-wasm", "-js", "-jvm"
    )

    fun search(query: String, limit: Int = 30): List<ArtifactCoordinate> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()

        val collected = linkedMapOf<String, ArtifactCoordinate>()
        fun addAllUnique(items: List<ArtifactCoordinate>) {
            for (item in items) {
                val key = "${item.groupId}:${item.artifactId}"
                collected.putIfAbsent(key, item)
            }
        }

        // 1. Direct coordinate search: `group:artifact` or `group:partial`
        if (trimmed.contains(':') && !trimmed.contains(' ')) {
            val g = trimmed.substringBefore(':').trim()
            val a = trimmed.substringAfter(':').trim()
            if (g.isNotEmpty()) {
                addAllUnique(browseGroupOnRepo1(g, artifactFilter = a.ifBlank { null }, limit = limit))
            }
            if (collected.isEmpty()) {
                val solrQ = if (a.isNotEmpty()) "g:$g AND a:*$a*" else "g:$g"
                addAllUnique(solrSearch(solrQ, limit))
            }
            return collected.values.toList()
        }

        // 2. Dotted ID search (exact groupId like `app.cash.sqldelight` or partial prefix like `app.cash.sql`)
        if (trimmed.contains('.') && !trimmed.contains(' ')) {
            addAllUnique(browseGroupOnRepo1(trimmed, artifactFilter = null, limit = limit))
            if (collected.isEmpty() && trimmed.count { it == '.' } >= 1) {
                val parentGroup = trimmed.substringBeforeLast('.')
                val lastPrefix = trimmed.substringAfterLast('.').lowercase()
                val childDirs = listDirectoryEntries(parentGroup)
                    .filter { it.lowercase().startsWith(lastPrefix) }
                    .take(3)
                for (child in childDirs) {
                    val subGroup = "$parentGroup.$child"
                    addAllUnique(browseGroupOnRepo1(subGroup, artifactFilter = null, limit = limit / 2))
                }
            }
            addAllUnique(solrSearch(trimmed, limit))
            return collected.values.toList()
        }

        // 3. Keyword search + automatic group expansion on top active matched groups
        val solrHits = solrSearchWithTimestamp(trimmed, rows = 30)
        val topGroupsToExpand = solrHits
            .filter { (art, _) -> art.groupId.lowercase().contains(trimmed.lowercase()) }
            .sortedWith(
                compareByDescending<Pair<ArtifactCoordinate, Long>> { (art, _) ->
                    art.kind == ArtifactKind.GRADLE_PLUGIN
                }.thenByDescending { (_, ts) -> ts }
            )
            .map { it.first.groupId }
            .distinct()
            .take(2)

        for (group in topGroupsToExpand) {
            addAllUnique(browseGroupOnRepo1(group, artifactFilter = null, limit = 24))
        }
        addAllUnique(solrHits.map { it.first })
        return collected.values.toList()
    }

    fun browseGroupOnRepo1(
        groupId: String,
        artifactFilter: String? = null,
        limit: Int = 25
    ): List<ArtifactCoordinate> {
        val entries = listDirectoryEntries(groupId)
        if (entries.isEmpty()) return emptyList()

        val entrySet = entries.toSet()
        val filterLower = artifactFilter?.lowercase()
        val filtered = entries.filter { name ->
            val matchesFilter = filterLower == null || name.lowercase().contains(filterLower)
            val isRedundantKmpLeaf = filterLower == null && kmpLeafSuffixes.any { suffix ->
                name.endsWith(suffix) && entrySet.contains(name.removeSuffix(suffix))
            }
            matchesFilter && !isRedundantKmpLeaf
        }.take(limit)

        return filtered.parallelStream().map { artifactId ->
            val versions = fetchVersions(groupId, artifactId)
            val latest = versions.firstOrNull { !VersionComparator.isPreRelease(it) } ?: versions.firstOrNull()
                ?: return@map null
            val kind = classifyKind(artifactId, packaging = null)
            ArtifactCoordinate(
                groupId = groupId,
                artifactId = artifactId,
                latestVersion = latest,
                versions = versions,
                repoSource = RepoSource.MAVEN_CENTRAL,
                kind = kind,
                pluginId = if (kind == ArtifactKind.GRADLE_PLUGIN) artifactId.removeSuffix(".gradle.plugin") else null
            )
        }.toList().filterNotNull()
    }

    private fun listDirectoryEntries(groupOrPath: String): List<String> {
        val cleanPath = groupOrPath.trim('.').replace('.', '/')
        if (cleanPath.isBlank()) return emptyList()
        val url = "https://repo1.maven.org/maven2/$cleanPath/"
        val html = cache.getIfFresh("mc_dir:$url", 60 * 60 * 1000L) ?: http.get(url)?.also {
            cache.put("mc_dir:$url", it)
        } ?: return emptyList()

        return dirHrefRegex.findAll(html)
            .map { it.groupValues[1] }
            .filter { it != ".." && it != "." }
            .distinct()
            .toList()
    }

    private fun solrSearch(rawQuery: String, limit: Int): List<ArtifactCoordinate> {
        return solrSearchWithTimestamp(rawQuery, limit).map { it.first }
    }

    private fun solrSearchWithTimestamp(rawQuery: String, rows: Int): List<Pair<ArtifactCoordinate, Long>> {
        val url = "https://search.maven.org/solrsearch/select?q=${urlEncode(rawQuery)}&rows=$rows&wt=json"
        val body = cache.getIfFresh("mc_search_v2:$url", 15 * 60 * 1000L) ?: http.get(url)?.also {
            cache.put("mc_search_v2:$url", it)
        } ?: return emptyList()

        return runCatching {
            val root = JsonParser.parseString(body).asJsonObject
            val docs = root.getAsJsonObject("response")?.getAsJsonArray("docs") ?: return emptyList()
            docs.mapNotNull { el ->
                val obj = el.asJsonObject
                val g = obj.get("g")?.asString ?: return@mapNotNull null
                val a = obj.get("a")?.asString ?: return@mapNotNull null
                val v = obj.get("latestVersion")?.asString ?: return@mapNotNull null
                val ts = obj.get("timestamp")?.asLong ?: 0L
                val packaging = obj.get("p")?.asString?.lowercase()
                val kind = classifyKind(a, packaging)
                val pluginId = if (kind == ArtifactKind.GRADLE_PLUGIN) a.removeSuffix(".gradle.plugin") else null
                ArtifactCoordinate(
                    groupId = g,
                    artifactId = a,
                    latestVersion = v,
                    versions = listOf(v),
                    repoSource = RepoSource.MAVEN_CENTRAL,
                    kind = kind,
                    pluginId = pluginId
                ) to ts
            }
        }.getOrElse { emptyList() }
    }

    private fun classifyKind(artifactId: String, packaging: String?): ArtifactKind = when {
        artifactId.endsWith("-bom") || artifactId == "bom" || (packaging == "pom" && artifactId.contains("bom")) -> ArtifactKind.BOM
        artifactId.endsWith(".gradle.plugin") -> ArtifactKind.GRADLE_PLUGIN
        else -> ArtifactKind.LIBRARY
    }

    fun fetchVersions(groupId: String, artifactId: String): List<String> {
        val path = "${groupId.replace('.', '/')}/$artifactId/maven-metadata.xml"
        val url = "https://repo1.maven.org/maven2/$path"
        val xml = cache.getIfFresh("mc_meta:$url", metadataTtl) ?: http.get(url)?.also {
            cache.put("mc_meta:$url", it)
        } ?: return emptyList()
        return MavenMetadataXmlParser.parseVersions(xml)
    }

    fun fetchPom(groupId: String, artifactId: String, version: String): ParsedPom? {
        val path = "${groupId.replace('.', '/')}/$artifactId/$version/$artifactId-$version.pom"
        val url = "https://repo1.maven.org/maven2/$path"
        val xml = cache.getIfFresh("mc_pom:$url", 24 * 60 * 60 * 1000L) ?: http.get(url)?.also {
            cache.put("mc_pom:$url", it)
        } ?: return null
        return PomParser.parse(xml)
    }

    fun fetchModuleMetadata(groupId: String, artifactId: String, version: String): ModuleMetadataInfo? {
        val path = "${groupId.replace('.', '/')}/$artifactId/$version/$artifactId-$version.module"
        val url = "https://repo1.maven.org/maven2/$path"
        val json = cache.getIfFresh("mc_mod:$url", 24 * 60 * 60 * 1000L) ?: http.get(url)?.also {
            cache.put("mc_mod:$url", it)
        } ?: return null
        return ModuleMetadataParser.parse(json)
    }
}

class GoogleMavenClient(
    private val http: HttpTransport,
    private val cache: DiskCache
) {
    private val baseUrl = "https://dl.google.com/dl/android/maven2"
    private val indexTtl = 12 * 60 * 60 * 1000L

    fun listGroups(): List<String> {
        val url = "$baseUrl/master-index.xml"
        val xml = cache.getIfFresh("gmaven_master", indexTtl) ?: http.get(url)?.also {
            cache.put("gmaven_master", it)
        } ?: return emptyList()

        return runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
            val children = doc.documentElement.childNodes
            val groups = mutableListOf<String>()
            for (i in 0 until children.length) {
                val n = children.item(i)
                if (n.nodeType == org.w3c.dom.Node.ELEMENT_NODE) {
                    groups.add(n.nodeName)
                }
            }
            groups
        }.getOrElse { emptyList() }
    }

    fun fetchGroupArtifacts(groupId: String): Map<String, List<String>> {
        val url = "$baseUrl/${groupId.replace('.', '/')}/group-index.xml"
        val xml = cache.getIfFresh("gmaven_group:$groupId", indexTtl) ?: http.get(url)?.also {
            cache.put("gmaven_group:$groupId", it)
        } ?: return emptyMap()

        return runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
            val map = linkedMapOf<String, List<String>>()
            val children = doc.documentElement.childNodes
            for (i in 0 until children.length) {
                val n = children.item(i)
                if (n.nodeType == org.w3c.dom.Node.ELEMENT_NODE) {
                    val el = n as org.w3c.dom.Element
                    val versionsRaw = el.getAttribute("versions")
                    val vers = versionsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        .sortedWith(VersionComparator.reversed())
                    if (vers.isNotEmpty()) {
                        map[el.nodeName] = vers
                    }
                }
            }
            map
        }.getOrElse { emptyMap() }
    }

    fun search(query: String, limit: Int = 25): List<ArtifactCoordinate> {
        val terms = query.lowercase().split(':', ' ', '-', '.').filter { it.length >= 2 }
        if (terms.isEmpty()) return emptyList()

        val groups = listGroups()
        val matchingGroups = if (query.contains(':')) {
            val gQuery = query.substringBefore(':').lowercase()
            groups.filter { it.lowercase().contains(gQuery) }.take(8)
        } else {
            groups.filter { g -> terms.any { t -> g.lowercase().contains(t) } }
                .ifEmpty {
                    // Common Google groups when user searches by artifact name like "room" or "compose" or "hilt"
                    groups.filter { it.startsWith("androidx.") || it.startsWith("com.google.") }
                        .filter { g -> terms.any { g.lowercase().contains(it) } }
                }
                .take(12)
        }

        val results = mutableListOf<ArtifactCoordinate>()
        for (group in matchingGroups) {
            val artifacts = fetchGroupArtifacts(group)
            for ((artifact, versions) in artifacts) {
                val coordLower = "$group:$artifact".lowercase()
                if (terms.all { coordLower.contains(it) } ||
                    (query.contains(':') && artifact.lowercase().contains(query.substringAfter(':').lowercase()))
                ) {
                    val kind = when {
                        artifact.endsWith("-bom") -> ArtifactKind.BOM
                        artifact.endsWith(".gradle.plugin") -> ArtifactKind.GRADLE_PLUGIN
                        else -> ArtifactKind.LIBRARY
                    }
                    val pluginId = if (kind == ArtifactKind.GRADLE_PLUGIN) artifact.removeSuffix(".gradle.plugin") else null
                    results.add(
                        ArtifactCoordinate(
                            groupId = group,
                            artifactId = artifact,
                            latestVersion = versions.firstOrNull { !VersionComparator.isPreRelease(it) } ?: versions.first(),
                            versions = versions,
                            repoSource = RepoSource.GOOGLE_MAVEN,
                            kind = kind,
                            pluginId = pluginId
                        )
                    )
                    if (results.size >= limit) return results
                }
            }
        }
        return results
    }

    fun fetchPom(groupId: String, artifactId: String, version: String): ParsedPom? {
        val url = "$baseUrl/${groupId.replace('.', '/')}/$artifactId/$version/$artifactId-$version.pom"
        val xml = cache.getIfFresh("gmaven_pom:$url", 24 * 60 * 60 * 1000L) ?: http.get(url)?.also {
            cache.put("gmaven_pom:$url", it)
        } ?: return null
        return PomParser.parse(xml)
    }

    fun fetchModuleMetadata(groupId: String, artifactId: String, version: String): ModuleMetadataInfo? {
        val url = "$baseUrl/${groupId.replace('.', '/')}/$artifactId/$version/$artifactId-$version.module"
        val json = cache.getIfFresh("gmaven_mod:$url", 24 * 60 * 60 * 1000L) ?: http.get(url)?.also {
            cache.put("gmaven_mod:$url", it)
        } ?: return null
        return ModuleMetadataParser.parse(json)
    }

    /**
     * Checks if a Google Maven library artifact (such as `com.google.gms:google-services`)
     * also publishes a corresponding Gradle plugin marker (`com.google.gms.google-services`).
     */
    fun findCompanionPluginId(groupId: String, artifactId: String): String? {
        val groups = listGroups()
        val dottedCandidate = "$groupId.$artifactId"
        if (dottedCandidate in groups) {
            val artifacts = fetchGroupArtifacts(dottedCandidate)
            if (artifacts.keys.any { it == "$dottedCandidate.gradle.plugin" }) {
                return dottedCandidate
            }
        }
        val sameGroupArtifacts = fetchGroupArtifacts(groupId)
        val sameGroupMarker = "$artifactId.gradle.plugin"
        if (sameGroupArtifacts.containsKey(sameGroupMarker)) {
            return artifactId
        }
        return null
    }
}

class GradlePluginPortalClient(
    private val http: HttpTransport,
    private val cache: DiskCache
) {
    private val pluginLinkRegex = Regex("""href="/plugin/([A-Za-z0-9._-]+)"""")

    fun fetchPluginVersions(pluginId: String): List<String> {
        val path = "${pluginId.replace('.', '/')}/$pluginId.gradle.plugin/maven-metadata.xml"
        val url = "https://plugins.gradle.org/m2/$path"
        val xml = cache.getIfFresh("gpp_meta:$url", 2 * 60 * 60 * 1000L) ?: http.get(url)?.also {
            cache.put("gpp_meta:$url", it)
        } ?: return emptyList()
        return MavenMetadataXmlParser.parseVersions(xml)
    }

    fun fetchPluginPom(pluginId: String, version: String): ParsedPom? {
        val path = "${pluginId.replace('.', '/')}/$pluginId.gradle.plugin/$version/$pluginId.gradle.plugin-$version.pom"
        val url = "https://plugins.gradle.org/m2/$path"
        val xml = cache.getIfFresh("gpp_pom:$url", 24 * 60 * 60 * 1000L) ?: http.get(url)?.also {
            cache.put("gpp_pom:$url", it)
        } ?: return null
        return PomParser.parse(xml)
    }

    fun search(query: String, limit: Int = 10): List<ArtifactCoordinate> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()

        val foundIds = linkedSetOf<String>()
        // Direct plugin ID marker check if query looks like a dotted ID (e.g. app.cash.sqldelight)
        if (trimmed.contains('.') && !trimmed.contains(' ')) {
            val versions = fetchPluginVersions(trimmed)
            if (versions.isNotEmpty()) {
                foundIds.add(trimmed)
            }
        }

        val searchUrl = "https://plugins.gradle.org/search?term=${urlEncode(trimmed)}"
        val html = cache.getIfFresh("gpp_search:$searchUrl", 30 * 60 * 1000L) ?: http.get(searchUrl)?.also {
            cache.put("gpp_search:$searchUrl", it)
        }
        if (html != null) {
            pluginLinkRegex.findAll(html).forEach { m ->
                if (foundIds.size < limit) {
                    foundIds.add(m.groupValues[1])
                }
            }
        }

        return foundIds.take(limit).mapNotNull { pluginId ->
            val versions = fetchPluginVersions(pluginId)
            if (versions.isEmpty()) return@mapNotNull null
            val stable = versions.firstOrNull { !VersionComparator.isPreRelease(it) } ?: versions.first()
            ArtifactCoordinate(
                groupId = pluginId,
                artifactId = "$pluginId.gradle.plugin",
                latestVersion = stable,
                versions = versions,
                repoSource = RepoSource.GRADLE_PLUGIN_PORTAL,
                kind = ArtifactKind.GRADLE_PLUGIN,
                pluginId = pluginId
            )
        }
    }
}

class JitPackClient(
    private val http: HttpTransport,
    private val cache: DiskCache
) {
    fun fetchVersions(groupId: String, artifactId: String): List<String> {
        if (!groupId.startsWith("com.github.") && !groupId.startsWith("io.github.")) return emptyList()
        val url = "https://jitpack.io/${groupId.replace('.', '/')}/$artifactId/maven-metadata.xml"
        val xml = cache.getIfFresh("jp_meta:$url", 2 * 60 * 60 * 1000L) ?: http.get(url)?.also {
            cache.put("jp_meta:$url", it)
        } ?: return emptyList()
        return MavenMetadataXmlParser.parseVersions(xml)
    }

    fun search(query: String, limit: Int = 5): List<ArtifactCoordinate> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()

        if (trimmed.startsWith("com.github.") && trimmed.contains(':')) {
            val g = trimmed.substringBefore(':')
            val a = trimmed.substringAfter(':').substringBefore(':')
            val vers = fetchVersions(g, a)
            if (vers.isNotEmpty()) {
                return listOf(
                    ArtifactCoordinate(
                        groupId = g,
                        artifactId = a,
                        latestVersion = vers.first(),
                        versions = vers,
                        repoSource = RepoSource.JITPACK,
                        kind = ArtifactKind.LIBRARY
                    )
                )
            }
        }

        // Only query GitHub -> JitPack when query explicitly asks for github/jitpack or looks like owner/repo
        if (!trimmed.contains('/') && !trimmed.contains("github", ignoreCase = true) && !trimmed.contains("jitpack", ignoreCase = true)) {
            return emptyList()
        }

        val cleanQ = trimmed.replace("jitpack", "", ignoreCase = true).trim().ifBlank { trimmed }
        val url = "https://api.github.com/search/repositories?q=${urlEncode(cleanQ)}&per_page=$limit"
        val body = cache.getIfFresh("gh_search:$url", 30 * 60 * 1000L) ?: http.get(
            url,
            headers = mapOf("Accept" to "application/vnd.github+json")
        )?.also { cache.put("gh_search:$url", it) } ?: return emptyList()

        return runCatching {
            val root = JsonParser.parseString(body).asJsonObject
            val items = root.getAsJsonArray("items") ?: return emptyList()
            items.mapNotNull { el ->
                val obj = el.asJsonObject
                val fullName = obj.get("full_name")?.asString ?: return@mapNotNull null
                val owner = fullName.substringBefore('/')
                val repo = fullName.substringAfter('/')
                val group = "com.github.$owner"
                val versions = fetchVersions(group, repo)
                if (versions.isEmpty()) return@mapNotNull null
                ArtifactCoordinate(
                    groupId = group,
                    artifactId = repo,
                    latestVersion = versions.first(),
                    versions = versions,
                    repoSource = RepoSource.JITPACK,
                    kind = ArtifactKind.LIBRARY,
                    description = obj.get("description")?.takeIf { !it.isJsonNull }?.asString,
                    homepageUrl = obj.get("html_url")?.takeIf { !it.isJsonNull }?.asString
                )
            }
        }.getOrElse { emptyList() }
    }
}

class CustomMavenClient(
    private val http: HttpTransport,
    private val cache: DiskCache
) {
    fun fetchVersions(repos: List<CustomMavenRepo>, groupId: String, artifactId: String): Pair<RepoSource, List<String>>? {
        // 1. Check custom HTTP Maven repositories from settings.gradle(.kts)
        for (repo in repos) {
            val base = repo.url.trimEnd('/')
            val url = "$base/${groupId.replace('.', '/')}/$artifactId/maven-metadata.xml"
            val xml = cache.getIfFresh("custom_meta:$url", 60 * 60 * 1000L) ?: http.get(url)?.also {
                cache.put("custom_meta:$url", it)
            }
            if (xml != null) {
                val versions = MavenMetadataXmlParser.parseVersions(xml)
                if (versions.isNotEmpty()) {
                    return RepoSource.CUSTOM_MAVEN to versions
                }
            }
        }

        // 2. Check ~/.m2/repository (mavenLocal)
        val m2Dir = File(System.getProperty("user.home"), ".m2/repository/${groupId.replace('.', '/')}/$artifactId")
        if (m2Dir.isDirectory) {
            val localVersions = m2Dir.listFiles()
                ?.filter { it.isDirectory && File(it, "$artifactId-${it.name}.pom").isFile }
                ?.map { it.name }
                ?.sortedWith(VersionComparator.reversed())
                .orEmpty()
            if (localVersions.isNotEmpty()) {
                return RepoSource.MAVEN_LOCAL to localVersions
            }
        }
        return null
    }
}

internal fun urlEncode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)
