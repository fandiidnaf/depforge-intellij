package dev.fandiidnaf.depforge.bom

import dev.fandiidnaf.depforge.catalog.AliasNormalizer
import dev.fandiidnaf.depforge.repo.ParsedPom

data class BomMember(
    val groupId: String,
    val artifactId: String,
    val managedVersion: String?,
    val suggestedAlias: String,
    val defaultConfiguration: String = "implementation"
) {
    val coordinate: String get() = "$groupId:$artifactId"
}

object BomService {

    fun isBomArtifact(groupId: String, artifactId: String, pom: ParsedPom? = null): Boolean {
        if (pom?.isBom == true) return true
        val a = artifactId.lowercase()
        return a == "bom" || a.endsWith("-bom") || a.endsWith("_bom") ||
            (groupId == "androidx.compose" && a == "compose-bom") ||
            (groupId == "com.google.firebase" && a == "firebase-bom")
    }

    fun extractMembers(pom: ParsedPom?, existingAliases: Set<String> = emptySet()): List<BomMember> {
        if (pom == null) return emptyList()
        val usedAliases = existingAliases.toMutableSet()
        return pom.managedDependencies
            .filterNot { it.artifactId.endsWith("-bom") }
            .distinctBy { it.coordinate }
            .map { dep ->
                val alias = AliasNormalizer.toKebabAlias(dep.groupId, dep.artifactId, usedAliases)
                usedAliases.add(alias)
                val cfg = if (dep.artifactId.contains("tooling") && !dep.artifactId.contains("preview")) {
                    "debugImplementation"
                } else {
                    "implementation"
                }
                BomMember(
                    groupId = dep.groupId,
                    artifactId = dep.artifactId,
                    managedVersion = dep.version,
                    suggestedAlias = alias,
                    defaultConfiguration = cfg
                )
            }
    }
}
