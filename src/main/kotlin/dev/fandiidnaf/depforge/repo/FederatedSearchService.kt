package dev.fandiidnaf.depforge.repo

import dev.fandiidnaf.depforge.model.ArtifactCoordinate
import dev.fandiidnaf.depforge.model.ArtifactKind
import dev.fandiidnaf.depforge.model.CustomMavenRepo
import dev.fandiidnaf.depforge.model.RepoSource
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class FederatedSearchService(
    private val http: HttpTransport = DefaultHttpTransport(),
    private val cache: DiskCache = DiskCache()
) {
    val mavenCentral = MavenCentralClient(http, cache)
    val googleMaven = GoogleMavenClient(http, cache)
    val pluginPortal = GradlePluginPortalClient(http, cache)
    val jitPack = JitPackClient(http, cache)
    val customMaven = CustomMavenClient(http, cache)

    private val pool = Executors.newFixedThreadPool(4)

    fun search(
        query: String,
        customRepos: List<CustomMavenRepo> = emptyList(),
        includePreReleases: Boolean = false
    ): List<ArtifactCoordinate> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            return emptyList()
        }

        val mcFuture = pool.submit(Callable { mavenCentral.search(trimmed, limit = 25) })
        val gmFuture = pool.submit(Callable { googleMaven.search(trimmed, limit = 25) })
        val gppFuture = pool.submit(Callable { pluginPortal.search(trimmed, limit = 10) })
        val jpFuture = pool.submit(Callable { jitPack.search(trimmed, limit = 5) })

        val combined = mutableListOf<ArtifactCoordinate>()
        runCatching { combined.addAll(mcFuture.get()) }
        runCatching { combined.addAll(gmFuture.get()) }
        runCatching { combined.addAll(gppFuture.get()) }
        runCatching { combined.addAll(jpFuture.get()) }

        // If query is an exact group:artifact coordinate, also probe custom repos / mavenLocal
        if (trimmed.contains(':') && !trimmed.contains(' ')) {
            val g = trimmed.substringBefore(':')
            val a = trimmed.substringAfter(':').substringBefore(':')
            customMaven.fetchVersions(customRepos, g, a)?.let { (src, vers) ->
                val chosen = pickLatest(vers, includePreReleases)
                if (chosen != null) {
                    combined.add(
                        ArtifactCoordinate(
                            groupId = g,
                            artifactId = a,
                            latestVersion = chosen,
                            versions = vers,
                            repoSource = src,
                            kind = if (a.endsWith("-bom")) ArtifactKind.BOM else ArtifactKind.LIBRARY
                        )
                    )
                }
            }
        }

        // Deduplicate by coordinate + kind, preferring Google Maven for androidx/com.google and Plugin Portal for plugins
        val deduped = linkedMapOf<String, ArtifactCoordinate>()
        val prioritized = combined.sortedWith(
            compareBy<ArtifactCoordinate>(
                { scoreMatch(it, trimmed) },
                { repoPriority(it.repoSource) },
                { it.coordinate.lowercase() }
            )
        )
        for (item in prioritized) {
            val key = if (item.kind == ArtifactKind.GRADLE_PLUGIN && item.pluginId != null) {
                "plugin:${item.pluginId}"
            } else {
                "lib:${item.groupId}:${item.artifactId}"
            }
            deduped.putIfAbsent(key, item)
        }

        return deduped.values.toList()
    }

    fun fetchAllVersions(
        groupId: String,
        artifactId: String,
        preferredSource: RepoSource? = null,
        pluginId: String? = null,
        customRepos: List<CustomMavenRepo> = emptyList()
    ): List<String> {
        if (pluginId != null) {
            val gpp = pluginPortal.fetchPluginVersions(pluginId)
            if (gpp.isNotEmpty()) return gpp
        }
        val order = listOfNotNull(
            preferredSource,
            if (groupId.startsWith("androidx.") || groupId.startsWith("com.google.") || groupId.startsWith("com.android.")) RepoSource.GOOGLE_MAVEN else null,
            RepoSource.MAVEN_CENTRAL,
            RepoSource.GOOGLE_MAVEN,
            RepoSource.JITPACK,
            RepoSource.CUSTOM_MAVEN
        ).distinct()

        for (src in order) {
            val versions = when (src) {
                RepoSource.GOOGLE_MAVEN -> googleMaven.fetchGroupArtifacts(groupId)[artifactId].orEmpty()
                RepoSource.MAVEN_CENTRAL -> mavenCentral.fetchVersions(groupId, artifactId)
                RepoSource.GRADLE_PLUGIN_PORTAL -> pluginPortal.fetchPluginVersions(pluginId ?: groupId)
                RepoSource.JITPACK -> jitPack.fetchVersions(groupId, artifactId)
                RepoSource.CUSTOM_MAVEN, RepoSource.MAVEN_LOCAL -> customMaven.fetchVersions(customRepos, groupId, artifactId)?.second.orEmpty()
            }
            if (versions.isNotEmpty()) return versions
        }
        return emptyList()
    }

    fun fetchPom(
        groupId: String,
        artifactId: String,
        version: String,
        source: RepoSource,
        pluginId: String? = null
    ): ParsedPom? {
        return when (source) {
            RepoSource.GOOGLE_MAVEN -> googleMaven.fetchPom(groupId, artifactId, version)
            RepoSource.GRADLE_PLUGIN_PORTAL -> pluginPortal.fetchPluginPom(pluginId ?: groupId, version)
            else -> mavenCentral.fetchPom(groupId, artifactId, version)
                ?: googleMaven.fetchPom(groupId, artifactId, version)
        }
    }

    fun fetchModuleMetadata(
        groupId: String,
        artifactId: String,
        version: String,
        source: RepoSource
    ): ModuleMetadataInfo? {
        return when (source) {
            RepoSource.GOOGLE_MAVEN -> googleMaven.fetchModuleMetadata(groupId, artifactId, version)
            RepoSource.MAVEN_CENTRAL -> mavenCentral.fetchModuleMetadata(groupId, artifactId, version)
            else -> mavenCentral.fetchModuleMetadata(groupId, artifactId, version)
                ?: googleMaven.fetchModuleMetadata(groupId, artifactId, version)
        }
    }

    fun pickLatest(versions: List<String>, includePreReleases: Boolean): String? {
        if (versions.isEmpty()) return null
        return if (includePreReleases) versions.first()
        else versions.firstOrNull { !VersionComparator.isPreRelease(it) } ?: versions.first()
    }

    fun detectCompanionPluginId(artifact: ArtifactCoordinate): String? {
        if (artifact.kind == ArtifactKind.GRADLE_PLUGIN && artifact.pluginId != null) {
            return artifact.pluginId
        }
        if (artifact.repoSource == RepoSource.GOOGLE_MAVEN) {
            googleMaven.findCompanionPluginId(artifact.groupId, artifact.artifactId)?.let { return it }
        }
        val dotted = "${artifact.groupId}.${artifact.artifactId}"
        if (pluginPortal.fetchPluginVersions(dotted).isNotEmpty()) {
            return dotted
        }
        return null
    }

    private fun scoreMatch(item: ArtifactCoordinate, query: String): Int {
        val q = query.lowercase()
        val coord = item.coordinate.lowercase()
        val g = item.groupId.lowercase()
        val a = item.artifactId.lowercase()
        val p = item.pluginId?.lowercase().orEmpty()
        val officialBonus = if (
            g.startsWith("androidx.") || g.startsWith("com.google.") || g.startsWith("org.jetbrains.") ||
            g.startsWith("app.cash.") || g.startsWith("io.ktor") || g.startsWith("io.insert-koin") ||
            g.startsWith("com.squareup.") || g.startsWith("io.coil-kt")
        ) 0 else 1

        val base = when {
            coord == q || p == q || g == q -> 0
            a == q || p.endsWith(".$q") -> 2
            a.startsWith(q) || g.endsWith(".$q") -> 4
            a.contains(q) || p.contains(q) -> 6
            else -> 8
        }
        return base + officialBonus
    }

    private fun repoPriority(source: RepoSource): Int = when (source) {
        RepoSource.GOOGLE_MAVEN -> 1
        RepoSource.GRADLE_PLUGIN_PORTAL -> 2
        RepoSource.MAVEN_CENTRAL -> 3
        RepoSource.CUSTOM_MAVEN -> 4
        RepoSource.MAVEN_LOCAL -> 5
        RepoSource.JITPACK -> 6
    }
}
