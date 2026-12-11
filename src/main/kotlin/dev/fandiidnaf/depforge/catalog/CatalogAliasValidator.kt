package dev.fandiidnaf.depforge.catalog

enum class ValidationSeverity {
    OK,
    INFO_REUSE,
    WARNING,
    ERROR
}

data class CatalogValidationFeedback(
    val severity: ValidationSeverity,
    val message: String
) {
    val blocksApply: Boolean get() = severity == ValidationSeverity.ERROR
}

object CatalogAliasValidator {

    private val validIdentifierRegex = Regex("""^[A-Za-z][A-Za-z0-9._-]*$""")
    private val consecutiveSeparatorRegex = Regex("""[._-]{2}""")
    private val trailingSeparatorRegex = Regex("""[._-]$""")
    private val reservedKeywords = setOf("versions", "libraries", "plugins", "bundles")

    fun validateLibraryAlias(
        rawAlias: String,
        groupId: String,
        artifactId: String,
        catalog: VersionCatalogModel
    ): CatalogValidationFeedback {
        val alias = rawAlias.trim()
        syntaxError(alias, "Library alias")?.let { return it }

        val norm = AliasNormalizer.normalize(alias)
        val existingByNorm = catalog.libraries.firstOrNull { AliasNormalizer.normalize(it.alias) == norm }
        if (existingByNorm != null) {
            return if (existingByNorm.groupId.equals(groupId, ignoreCase = true) &&
                existingByNorm.artifactId.equals(artifactId, ignoreCase = true)
            ) {
                CatalogValidationFeedback(
                    ValidationSeverity.INFO_REUSE,
                    "Reuses existing TOML entry '${existingByNorm.alias}'."
                )
            } else {
                CatalogValidationFeedback(
                    ValidationSeverity.ERROR,
                    "Alias '$alias' conflicts with '${existingByNorm.alias}' (${existingByNorm.coordinate})."
                )
            }
        }

        val existingByCoord = catalog.findLibraryByCoordinate(groupId, artifactId)
        if (existingByCoord != null) {
            return CatalogValidationFeedback(
                ValidationSeverity.INFO_REUSE,
                "Already defined as '${existingByCoord.alias}' — will reuse existing entry."
            )
        }

        return CatalogValidationFeedback(
            ValidationSeverity.OK,
            "New [libraries] entry: $alias"
        )
    }

    fun validatePluginAlias(
        rawAlias: String,
        pluginId: String,
        catalog: VersionCatalogModel
    ): CatalogValidationFeedback {
        val alias = rawAlias.trim()
        syntaxError(alias, "Plugin alias")?.let { return it }

        val norm = AliasNormalizer.normalize(alias)
        val existingByNorm = catalog.plugins.firstOrNull { AliasNormalizer.normalize(it.alias) == norm }
        if (existingByNorm != null) {
            return if (existingByNorm.pluginId.equals(pluginId, ignoreCase = true)) {
                CatalogValidationFeedback(
                    ValidationSeverity.INFO_REUSE,
                    "Reuses existing TOML plugin '${existingByNorm.alias}'."
                )
            } else {
                CatalogValidationFeedback(
                    ValidationSeverity.ERROR,
                    "Alias '$alias' conflicts with plugin '${existingByNorm.alias}' (${existingByNorm.pluginId})."
                )
            }
        }

        val existingById = catalog.findPluginById(pluginId)
        if (existingById != null) {
            return CatalogValidationFeedback(
                ValidationSeverity.INFO_REUSE,
                "Already defined as '${existingById.alias}' — will reuse existing plugin."
            )
        }

        return CatalogValidationFeedback(
            ValidationSeverity.OK,
            "New [plugins] entry: $alias"
        )
    }

    fun validateVersionKey(
        rawKey: String,
        selectedVersion: String,
        catalog: VersionCatalogModel
    ): CatalogValidationFeedback {
        val key = rawKey.trim()
        syntaxError(key, "Version key")?.let { return it }

        val norm = AliasNormalizer.normalize(key)
        val existing = catalog.versions.firstOrNull { AliasNormalizer.normalize(it.key) == norm }
        if (existing != null) {
            return if (existing.version == selectedVersion) {
                CatalogValidationFeedback(
                    ValidationSeverity.INFO_REUSE,
                    "Reuses [versions] '${existing.key}' = \"${existing.version}\"."
                )
            } else {
                CatalogValidationFeedback(
                    ValidationSeverity.WARNING,
                    "Reuses '${existing.key}' = \"${existing.version}\" (selected was $selectedVersion)."
                )
            }
        }

        return CatalogValidationFeedback(
            ValidationSeverity.OK,
            "New [versions] key: $key = \"$selectedVersion\""
        )
    }

    private fun syntaxError(value: String, label: String): CatalogValidationFeedback? {
        if (value.isBlank()) {
            return CatalogValidationFeedback(ValidationSeverity.ERROR, "$label cannot be empty.")
        }
        if (value.lowercase() in reservedKeywords) {
            return CatalogValidationFeedback(ValidationSeverity.ERROR, "'$value' is a reserved Gradle catalog name.")
        }
        if (!validIdentifierRegex.matches(value) ||
            consecutiveSeparatorRegex.containsMatchIn(value) ||
            trailingSeparatorRegex.containsMatchIn(value)
        ) {
            return CatalogValidationFeedback(
                ValidationSeverity.ERROR,
                "$label must start with a letter and use letters, digits, '-', '_', or '.' without consecutive or trailing separators."
            )
        }
        return null
    }
}
