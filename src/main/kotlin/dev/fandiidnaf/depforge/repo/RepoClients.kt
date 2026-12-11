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
        return runCatching {
            val builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header("User-Agent", "DepForge-IntelliJ/1.0.0")
                .GET()
            headers.forEach { (k, v) -> builder.header(k, v) }
            val resp = client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
            if (resp.statusCode() in 200..299) resp.body() else null
        }.getOrNull()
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

    fun search(query: String, limit: Int = 25): List<ArtifactCoordinate> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()

        val encodedQ = if (trimmed.contains(':') && !trimmed.contains(' ')) {
            val parts = trimmed.split(':')
            val g = parts[0].trim()
            val a = parts.getOrElse(1) { "" }.trim()
            if (a.isNotEmpty()) {
                urlEncode("g:$g AND a:$a")
            } else {
                urlEncode("g:$g")
            }
        } else {
            urlEncode(trimmed)
        }

        val url = "https://search.maven.org/solrsearch/select?q=$encodedQ&rows=$limit&wt=json"
        val body = cache.getIfFresh("mc_search:$url", 15 * 60 * 1000L) ?: http.get(url)?.also {
            cache.put("mc_search:$url", it)
        } ?: return emptyList()

        return runCatching {
            val root = JsonParser.parseString(body).asJsonObject
            val docs = root.getAsJsonObject("response")?.getAsJsonArray("docs") ?: return emptyList()
            docs.mapNotNull { el ->
                val obj = el.asJsonObject
                val g = obj.get("g")?.asString ?: return@mapNotNull null
                val a = obj.get("a")?.asString ?: return@mapNotNull null
                val v = obj.get("latestVersion")?.asString ?: return@mapNotNull null
                val packaging = obj.get("p")?.asString?.lowercase()
                val kind = when {
                    a.endsWith("-bom") || a == "bom" || (packaging == "pom" && a.contains("bom")) -> ArtifactKind.BOM
                    a.endsWith(".gradle.plugin") -> ArtifactKind.GRADLE_PLUGIN
                    else -> ArtifactKind.LIBRARY
                }
                val pluginId = if (kind == ArtifactKind.GRADLE_PLUGIN) a.removeSuffix(".gradle.plugin") else null
                ArtifactCoordinate(
                    groupId = g,
                    artifactId = a,
                    latestVersion = v,
                    versions = listOf(v),
                    repoSource = RepoSource.MAVEN_CENTRAL,
                    kind = kind,
                    pluginId = pluginId
                )
            }
        }.getOrElse { emptyList() }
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
                    results.add(
                        ArtifactCoordinate(
                            groupId = group,
                            artifactId = artifact,
                            latestVersion = versions.firstOrNull { !VersionComparator.isPreRelease(it) } ?: versions.first(),
                            versions = versions,
                            repoSource = RepoSource.GOOGLE_MAVEN,
                            kind = kind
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
