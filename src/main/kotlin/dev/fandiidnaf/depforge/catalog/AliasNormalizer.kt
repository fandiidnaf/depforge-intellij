package dev.fandiidnaf.depforge.catalog

/**
 * Normalizes Gradle Version Catalog aliases according to Gradle's accessor rules:
 * kebab-case, snake_case, camelCase, and dot.notation all resolve to the same accessor path.
 */
object AliasNormalizer {

    fun normalize(alias: String): String {
        if (alias.isBlank()) return ""
        val withDots = alias
            .replace(Regex("([a-z0-9])([A-Z])"), "$1.$2")
            .replace('-', '.')
            .replace('_', '.')
            .lowercase()
        return withDots.split('.').filter { it.isNotBlank() }.joinToString(".")
    }

    fun toKebabAlias(groupId: String, artifactId: String, existingAliases: Set<String> = emptySet()): String {
        val normalizedExisting = existingAliases.map { normalize(it) }.toSet()
        val raw = buildString {
            val cleanArtifact = artifactId
                .removePrefix("kotlinx-")
                .replace('.', '-')
                .replace('_', '-')
                .lowercase()
            val prefix = when {
                groupId.startsWith("androidx.") -> "androidx"
                groupId == "org.jetbrains.kotlinx" -> "kotlinx"
                groupId == "org.jetbrains.kotlin" -> "kotlin"
                groupId.startsWith("io.ktor") -> "ktor"
                groupId.startsWith("app.cash.sqldelight") -> "sqldelight"
                groupId.startsWith("io.insert-koin") -> "koin"
                groupId.startsWith("com.squareup.okhttp3") -> "okhttp"
                groupId.startsWith("com.squareup.retrofit2") -> "retrofit"
                groupId.startsWith("io.coil-kt") -> "coil"
                else -> groupId.substringAfterLast('.').lowercase()
            }
            if (cleanArtifact.startsWith("$prefix-") || cleanArtifact == prefix) {
                append(cleanArtifact)
            } else {
                append(prefix).append('-').append(cleanArtifact)
            }
        }.replace(Regex("[^a-z0-9-]"), "-").replace(Regex("-+"), "-").trim('-')

        var candidate = raw.ifBlank { "library" }
        var counter = 2
        while (normalize(candidate) in normalizedExisting) {
            candidate = "$raw-$counter"
            counter++
        }
        return candidate
    }

    fun toVersionKey(alias: String, existingKeys: Set<String> = emptySet()): String {
        val normalizedExisting = existingKeys.map { normalize(it) }.toSet()
        val base = alias.replace('.', '-').replace('_', '-').lowercase()
        var candidate = base.ifBlank { "version" }
        var counter = 2
        while (normalize(candidate) in normalizedExisting) {
            candidate = "$base-$counter"
            counter++
        }
        return candidate
    }

    fun toGradleAccessor(alias: String): String {
        return alias.split('-', '_', '.')
            .filter { it.isNotBlank() }
            .joinToString(".") { segment ->
                segment.replace(Regex("([A-Z])")) { it.value }
            }
    }
}
