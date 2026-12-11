package dev.fandiidnaf.depforge.docs

import dev.fandiidnaf.depforge.model.ArtifactCoordinate
import dev.fandiidnaf.depforge.repo.DiskCache
import dev.fandiidnaf.depforge.repo.HttpTransport
import dev.fandiidnaf.depforge.repo.ModuleMetadataInfo
import dev.fandiidnaf.depforge.repo.ParsedPom
import dev.fandiidnaf.depforge.repo.PomDependency

data class ArtifactDocumentation(
    val title: String,
    val coordinate: String,
    val version: String,
    val repoSourceName: String,
    val description: String,
    val licenses: List<String>,
    val homepageUrl: String?,
    val scmUrl: String?,
    val kmpTargets: List<String>,
    val isBom: Boolean,
    val managedArtifactsCount: Int,
    val directDependencies: List<PomDependency>,
    val readmeSummary: String?
)

class DocsPreviewService(
    private val http: HttpTransport,
    private val cache: DiskCache
) {
    private val githubRegex = Regex("""https?://github\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)""")

    fun buildDocumentation(
        artifact: ArtifactCoordinate,
        version: String,
        pom: ParsedPom?,
        moduleMeta: ModuleMetadataInfo?
    ): ArtifactDocumentation {
        val scm = pom?.scmUrl ?: artifact.scmUrl
        val url = pom?.url ?: artifact.homepageUrl
        val readme = fetchGithubReadmeSummary(scm ?: url)

        return ArtifactDocumentation(
            title = pom?.name ?: artifact.artifactId,
            coordinate = if (artifact.pluginId != null) "plugin: ${artifact.pluginId}" else artifact.coordinate,
            version = version,
            repoSourceName = artifact.repoSource.displayName,
            description = pom?.description ?: artifact.description ?: "No description provided in POM metadata.",
            licenses = pom?.licenses?.ifEmpty { artifact.licenses } ?: artifact.licenses,
            homepageUrl = url,
            scmUrl = scm,
            kmpTargets = moduleMeta?.kmpTargets?.ifEmpty { artifact.kmpTargets } ?: artifact.kmpTargets,
            isBom = pom?.isBom == true,
            managedArtifactsCount = pom?.managedDependencies?.size ?: 0,
            directDependencies = pom?.dependencies?.filter { !it.optional } ?: moduleMeta?.variantDependencies.orEmpty(),
            readmeSummary = readme
        )
    }

    internal fun fetchGithubReadmeSummary(repoUrl: String?): String? {
        if (repoUrl.isNullOrBlank()) return null
        val match = githubRegex.find(repoUrl) ?: return null
        val owner = match.groupValues[1]
        val repo = match.groupValues[2].removeSuffix(".git")

        for (branch in listOf("main", "master")) {
            val rawUrl = "https://raw.githubusercontent.com/$owner/$repo/$branch/README.md"
            val md = cache.getIfFresh("gh_readme:$rawUrl", 24 * 60 * 60 * 1000L) ?: http.get(rawUrl)?.also {
                cache.put("gh_readme:$rawUrl", it)
            }
            if (!md.isNullOrBlank()) {
                return extractCleanExcerpt(md)
            }
        }
        return null
    }

    private fun extractCleanExcerpt(markdown: String): String {
        val cleaned = markdown.lines()
            .filterNot { line ->
                val t = line.trim()
                t.startsWith("[![") || t.startsWith("![") || t.startsWith("<img") || t.startsWith("<p align")
            }
            .joinToString("\n")
            .trim()
        return if (cleaned.length <= 700) cleaned else cleaned.take(700).substringBeforeLast('\n') + "\n..."
    }
}
